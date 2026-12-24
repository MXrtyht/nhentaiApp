package com.example.nhentai.ui.feature.reader

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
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
import com.example.nhentai.data.preferences.ReaderSettings
import com.example.nhentai.ui.common.LocalReaderRefreshRateScope
import java.io.File
import java.io.IOException
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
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
internal fun ArchiveReader(uri: Uri, preferences: ReaderPreferences) {
    val context = LocalContext.current
    var state by remember(uri) { mutableStateOf(ReaderUiState()) }
    val settings by preferences.settings.collectAsStateWithLifecycle(ReaderSettings())

    // Own the ZipFile inside the IO scope so cancellation during opening also closes it.
    LaunchedEffect(uri) {
        try {
            withContext(Dispatchers.IO) {
                openZip(context, uri).use { zip ->
                    val pages = ComicArchive(zip).pages.mapIndexed { index, page ->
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
                state = state.copy(dimEnabled = settings.dimEnabled),
                onPageChanged = { state = state.copy(currentIndex = it) },
                onToggleImmersive = { state = state.copy(isImmersive = !state.isImmersive) },
                preferences = preferences,
                modifier = Modifier.fillMaxSize(),
            )
            else -> Text(
                stringResource(R.string.archive_read_error),
                modifier = Modifier.padding(24.dp),
                color = Color.White,
            )
        }
    }
}

private const val MAX_STREAM_BYTES = 1024L * 1024 * 1024

private suspend fun openZip(context: Context, uri: Uri): ZipFile {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val descriptor = requireNotNull(context.contentResolver.openFileDescriptor(uri, "r"))
    descriptor.use {
        // ZipFile opens its own handle. Some SAF providers supply a pipe or a
        // descriptor that cannot be reopened under the app's own credentials.
        if (it.statSize >= 0) {
            val path = File("/proc/self/fd/${it.fd}")
            if (path.canRead()) {
                try {
                    return ZipFile(path)
                } catch (invalid: ZipException) {
                    throw invalid
                } catch (_: IOException) {
                    // Fall through to reading the original grant.
                }
            }
        }
        val temp = File.createTempFile("reader-", ".zip", context.cacheDir)
        try {
            val jobContext = currentCoroutineContext()
            runInterruptible {
                val stream = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
                LimitedStream(stream, MAX_STREAM_BYTES).use { input ->
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            jobContext.ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                }
            }
            return ZipFile(temp)
        } finally {
            // Android retains the open file until ZipFile.close().
            temp.delete()
        }
    }
}
