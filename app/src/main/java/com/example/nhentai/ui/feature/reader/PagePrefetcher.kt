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
import com.example.nhentai.data.preferences.ReaderPreferences
import com.example.nhentai.data.preferences.ReaderSettings
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.collectLatest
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

    // Prefetch only once scrolling has settled.
    //
    // `currentIndex` changes on every page the user crosses, and a fast drag
    // crosses many. Restarting the batch on each of them would cancel the batch
    // it just started -- and since the pages are only useful *before* the user
    // reaches them, a batch that is cancelled on the next page is a batch that
    // never helps. On a quick scroll the prefetch would be torn down faster than
    // it can run, which is both wasted traffic and no benefit.
    //
    // So the index is debounced: the batch restarts only after the reader has
    // stayed on one page for [PREFETCH_DEBOUNCE_MS]. `collectLatest` then cancels
    // whatever the previous stop had queued before starting the new batch, which
    // is what keeps the queue from growing during a long drag.
    //
    // This used to be a `produceState` keyed on `currentIndex`, which looked like
    // debouncing but was not: keying on the value meant it restarted on every
    // change and copied the new index straight through, so the effect below ran
    // once per page crossed.
    //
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

    val effectScope = this
    val inFlight = mutableMapOf<Any, Disposable>()

    try {
        indexFlow
            .debounce(debounceMs)
            .collectLatest { settledIndex ->
                val effectivePrefetchCount = resolveEffectivePrefetchCount(
                    configuredCount = prefetchPageCount,
                    powerManager = powerManager,
                    connectivityManager = connectivityManager,
                )
                if (effectivePrefetchCount <= 0) {
                    inFlight.values.forEach(Disposable::dispose)
                    inFlight.clear()
                    return@collectLatest
                }

                // Only forward. Scrolling up is rarer, and prefetching both
                // directions doubles the wasted traffic when the user closes the
                // reader right away.
                val range = (settledIndex + 1)..(settledIndex + effectivePrefetchCount)
                val targetPages = range.mapNotNull { pageIndex ->
                    pages.getOrNull(pageIndex)?.takeUnless { it.isLocal }
                }
                val targetSources = targetPages.map { it.source }.toSet()

                // Cancel only requests that fell outside the new lookahead window,
                // keeping overlapping in-flight downloads alive across page turns.
                val iterator = inFlight.entries.iterator()
                while (iterator.hasNext()) {
                    val (source, disposable) = iterator.next()
                    if (source !in targetSources || disposable.isDisposed) {
                        disposable.dispose()
                        iterator.remove()
                    }
                }

                android.util.Log.d(
                    "PagePrefetcher",
                    "prefetching ${range.first}..${range.last} (of ${pages.size})",
                )

                targetPages.forEach { page ->
                    if (page.source in inFlight) return@forEach

                    val source = page.source
                    val disposable = enqueuePage(source)
                    inFlight[source] = disposable
                    // Launch on the outer scope rather than collectLatest's
                    // scope so subsequent index emissions do not cancel cleanup coroutines
                    // for overlapping requests that remain inside the lookahead window.
                    effectScope.launch {
                        try {
                            withTimeoutOrNull(batchTimeoutMs) {
                                disposable.job.join()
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
        inFlight.values.forEach(Disposable::dispose)
        inFlight.clear()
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
