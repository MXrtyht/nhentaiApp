package com.example.nhentai.ui.feature.reader

import android.content.Context
import android.net.ConnectivityManager
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.BlackholeDecoder
import coil3.request.CachePolicy
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.example.nhentai.data.preferences.ReaderPreferences
import com.example.nhentai.data.preferences.ReaderSettings
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Warms the disk cache for the pages just ahead of the reader.
 * Keep full image decoding and memory caching on the visible reader's request.
 */
@OptIn(ExperimentalCoilApi::class)
@Composable
fun PagePrefetcher(
    pages: List<ReaderPage>,
    currentIndex: Int,
    preferences: ReaderPreferences,
) {
    val context = LocalContext.current
    val settings by preferences.settings.collectAsStateWithLifecycle(initialValue = ReaderSettings())
    val powerManager = remember(context) {
        context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    }
    val connectivityManager = remember(context) {
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    }

    // Debounce fast scrolling, then update only the difference between windows.
    // The index reaches the flow through `rememberUpdatedState`, not as the
    // parameter directly. `snapshotFlow` records the snapshot reads made inside
    // its lambda; reading a captured `Int` records nothing, because the parameter
    // is read at the call site (in the parent) rather than here. A flow over that
    // Int emitted its one initial value and then never again, so only the pages
    // ahead of wherever the reader opened were ever warmed. Reading the `State`
    // returned by `rememberUpdatedState` inside the lambda is a real snapshot
    // read, so every change to the index re-emits -- and the effect itself stays
    // keyed without the index, which is what keeps it from restarting.
    val index by rememberUpdatedState(currentIndex)
    val prefetchPageCount = settings.prefetchPageCount
    LaunchedEffect(pages, prefetchPageCount, context, powerManager, connectivityManager) {
        if (pages.isEmpty() || prefetchPageCount <= 0) return@LaunchedEffect

        val imageLoader = SingletonImageLoader.get(context)
        runIncrementalPrefetch(
            pages = pages,
            prefetchPageCount = prefetchPageCount,
            indexFlow = snapshotFlow { index },
            powerManager = powerManager,
            connectivityManager = connectivityManager,
            enqueuePage = { source ->
                imageLoader.enqueue(
                    ImageRequest.Builder(context)
                        .data(source)
                        // Write through to disk, keep nothing in memory.
                        .memoryCachePolicy(CachePolicy.DISABLED)
                        .decoderFactory(BlackholeDecoder.Factory())
                        .build(),
                )
            },
        )
    }
}

/**
 * Incremental lookahead prefetch runner separated from Compose binding so
 * window diffing, cancellation of exited pages, and retention of overlapping
 * in-flight requests can be verified in deterministic JVM unit tests.
 */
@OptIn(FlowPreview::class)
internal suspend fun runIncrementalPrefetch(
    pages: List<ReaderPage>,
    prefetchPageCount: Int,
    indexFlow: kotlinx.coroutines.flow.Flow<Int>,
    powerManager: PowerManager?,
    connectivityManager: ConnectivityManager?,
    enqueuePage: (Any) -> Disposable,
    debounceMs: Long = PREFETCH_DEBOUNCE_MS,
    batchTimeoutMs: Long = PREFETCH_BATCH_TIMEOUT_MS,
) = kotlinx.coroutines.coroutineScope {
    if (pages.isEmpty() || prefetchPageCount <= 0) return@coroutineScope

    val inFlight = mutableMapOf<Any, Disposable>()
    // Remember successes only while they overlap the current window. A later
    // visit can prefetch again even if the disk cache has since been evicted.
    val warmed = mutableSetOf<Any>()

    try {
        indexFlow
            .debounce(debounceMs)
            .collect { settledIndex ->
                val effectivePrefetchCount = resolveEffectivePrefetchCount(
                    configuredCount = prefetchPageCount,
                    powerManager = powerManager,
                    connectivityManager = connectivityManager,
                )
                val range = (settledIndex + 1)..(settledIndex + effectivePrefetchCount)
                val targets = range.mapNotNull { index ->
                    pages.getOrNull(index)?.takeUnless { it.isLocal }?.source
                }.toSet()

                warmed.retainAll(targets)
                for (source in inFlight.keys - targets) {
                    inFlight.remove(source)?.dispose()
                }

                for (source in targets) {
                    if (source in inFlight || source in warmed) continue
                    val disposable = enqueuePage(source)
                    inFlight[source] = disposable
                    launch {
                        try {
                            val result = withTimeoutOrNull(batchTimeoutMs) { disposable.job.await() }
                            if (result is SuccessResult && inFlight[source] === disposable) {
                                warmed.add(source)
                            }
                        } finally {
                            if (inFlight[source] === disposable) {
                                inFlight.remove(source)
                            }
                            disposable.dispose()
                        }
                    }
                }
            }
    } finally {
        val pending = inFlight.values.toList()
        inFlight.clear()
        pending.forEach(Disposable::dispose)
    }
}

private fun resolveEffectivePrefetchCount(
    configuredCount: Int,
    powerManager: PowerManager?,
    connectivityManager: ConnectivityManager?,
): Int {
    if (configuredCount <= 0) return 0
    if (powerManager?.isPowerSaveMode == true) return 0
    if (connectivityManager?.isActiveNetworkMetered == true) {
        return configuredCount.coerceAtMost(1)
    }
    return configuredCount
}

/** Upper bound for a single prefetch batch before stale requests are disposed. */
private const val PREFETCH_BATCH_TIMEOUT_MS = 30_000L

/**
 * How long the reader must stay on one page before the pages ahead are fetched.
 *
 * Short enough that a reader who lands on a page and pauses still gets the next
 * ones warmed before they scroll, long enough that a continuous drag does not
 * start and cancel a batch per page. Below about 100ms a fast scroll still
 * slips through; above about 300ms the prefetch starts arriving later than the
 * scroll it was meant to get ahead of.
 */
private const val PREFETCH_DEBOUNCE_MS = 150L
