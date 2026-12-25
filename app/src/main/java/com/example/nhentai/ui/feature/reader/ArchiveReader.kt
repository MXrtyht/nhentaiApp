package com.example.nhentai.ui.feature.reader

import android.net.Uri
import android.system.ErrnoException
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
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import me.zhanghai.android.libarchive.ArchiveException

internal val archiveFetcher = Fetcher.Factory<ComicArchive.Page> { page, options, _ ->
    Fetcher {
        SourceFetchResult(
            source = ImageSource(page.read(), options.fileSystem),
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

    var failure by remember(uri) { mutableStateOf(ArchiveFailure.INVALID) }
    LaunchedEffect(uri) {
        try {
            withContext(Dispatchers.IO) {
                withArchive(context, uri) { archive ->
                    val pages = archive.index().mapIndexed { index, page ->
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
        } catch (error: Exception) {
            failure = when (error) {
                is ArchiveReadException -> error.reason
                is ArchiveException -> ArchiveFailure.INVALID
                is SecurityException, is IllegalArgumentException, is IOException, is ErrnoException -> ArchiveFailure.ACCESS
                else -> throw error
            }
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
                stringResource(
                    when (failure) {
                        ArchiveFailure.ACCESS -> R.string.archive_access_error
                        ArchiveFailure.INVALID -> R.string.archive_read_error
                        ArchiveFailure.ENCRYPTED -> R.string.archive_encrypted
                        ArchiveFailure.EMPTY -> R.string.archive_no_images
                        ArchiveFailure.TOO_MANY -> R.string.archive_too_many
                        ArchiveFailure.STREAM_LIMIT -> R.string.archive_stream_limit
                        ArchiveFailure.CACHE -> R.string.archive_cache_error
                    },
                ),
                modifier = Modifier.padding(24.dp),
                color = Color.White,
            )
        }
    }
}
