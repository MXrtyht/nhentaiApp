package com.example.nhentai.ui.feature.reader

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import com.example.nhentai.R
import com.example.nhentai.data.preferences.ReaderPreferences
import com.example.nhentai.data.storage.ArchiveThumbnailCache
import com.example.nhentai.data.preferences.ReaderSettings
import com.example.nhentai.ui.common.LocalReaderRefreshRateScope
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.encodeUtf8
import okio.buffer
import okio.source

internal val archiveFetcher = Fetcher.Factory<ComicArchive.Page> { page, options, _ ->
    Fetcher {
        SourceFetchResult(
            source = ImageSource(page.open().source().buffer(), options.fileSystem),
            mimeType = null,
            dataSource = DataSource.DISK,
        )
    }
}

@Composable
internal fun ArchiveReader(uri: Uri, preferences: ReaderPreferences, thumbnails: ArchiveThumbnailCache) {
    val context = LocalContext.current
    var state by remember(uri) { mutableStateOf(ReaderUiState()) }
    var errorMessage by remember(uri) { mutableStateOf(R.string.archive_read_error) }
    val settings by preferences.settings.collectAsStateWithLifecycle(ReaderSettings())

    // Keep the backing file alive for asynchronous page requests until the reader exits.
    LaunchedEffect(uri) {
        try {
            withContext(Dispatchers.IO) {
                withArchive(context, uri) { archive ->
                    val pages = archive.pages.mapIndexed { index, page ->
                        ReaderPage(index + 1, page, width = 0, height = 0)
                    }
                    withContext(Dispatchers.Main) {
                        state = ReaderUiState(isLoading = false, pages = pages)
                    }
                    awaitCancellation()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ArchiveCacheFull) {
            errorMessage = R.string.archive_cache_full
            state = ReaderUiState(isLoading = false)
        } catch (_: Exception) {
            state = ReaderUiState(isLoading = false)
        }
    }

    SystemBarsVisibility(state.isImmersive)
    LocalReaderRefreshRateScope.current.ActiveWhileComposed()
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        when {
            state.isLoading -> CircularProgressIndicator()
            state.hasPages -> ReaderContent(
                state = state.copy(
                    dimEnabled = settings.dimEnabled,
                    overviewColumns = settings.overviewColumns,
                ),
                onPageChanged = { state = state.copy(currentIndex = it) },
                onToggleImmersive = { state = state.copy(isImmersive = !state.isImmersive) },
                preferences = preferences,
                thumbnailCache = thumbnails,
                modifier = Modifier.fillMaxSize(),
            )
            else -> Text(
                stringResource(errorMessage),
                modifier = Modifier.padding(24.dp),
                color = Color.White,
            )
        }
    }
}

private suspend fun withArchive(
    context: Context,
    uri: Uri,
    show: suspend (ComicArchive) -> Unit,
) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val descriptor = requireNotNull(context.contentResolver.openFileDescriptor(uri, "r"))
    // Keep identifiers opaque. Entry size and CRC distinguish a replacement at the same URI.
    val identity = uri.toString().encodeUtf8().sha256().hex()
    descriptor.use {
        // Reopening through procfs may fail even though positional reads on the
        // original grant work. Never reopen a pipe: opening a FIFO can block.
        val length = descriptor.statSize
        if (length > 0) {
            val path = File("/proc/self/fd/${descriptor.fd}")
            val zip = try {
                if (path.canRead()) ZipFile(path) else null
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
            if (zip != null) {
                zip.use {
                    descriptor.close()
                    return show(ComicArchive(zip, identity))
                }
            }
        }
        val job = currentCoroutineContext()
        // Coil may interrupt a decoder when a thumbnail leaves the grid. An interrupt
        // on a shared FileChannel can close it for every page. Use positional reads on
        // the original grant instead, with the reader as its sole owner.
        val fd = descriptor.fileDescriptor
        ArchiveSource { bytes, offset, count, position ->
            try {
                Os.pread(fd, bytes, offset, count, position)
            } catch (e: ErrnoException) {
                throw IOException(e)
            }
        }.use { source ->
            val positioned = source.positionedZip(length)
            if (positioned != null) {
                val archive = ComicArchive(positioned.entries { job.ensureActive() }, identity)
                return show(archive)
            }
        }
        job.ensureActive()
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            // Only copy when the provider cannot supply a usable random-access file.
            val temp = File.createTempFile("reader-", ".zip", context.cacheDir)
            val zip = try {
                runInterruptible {
                    temp.outputStream().use { output ->
                        copyArchive(input, output, { temp.usableSpace }) { job.ensureActive() }
                    }
                }
                input.close()
                ZipFile(temp)
            } finally {
                // Android retains the open file until ZipFile.close().
                temp.delete()
            }
            zip.use { show(ComicArchive(zip, identity)) }
        }
    }
}
