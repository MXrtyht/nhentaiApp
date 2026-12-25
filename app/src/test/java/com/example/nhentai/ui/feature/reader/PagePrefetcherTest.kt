package com.example.nhentai.ui.feature.reader

import android.net.ConnectivityManager
import android.os.PowerManager
import coil3.request.Disposable
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.example.nhentai.testutil.testPage
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class PagePrefetcherTest {

    private class FakeDisposable : Disposable {
        private val deferred = CompletableDeferred<ImageResult>()
        override val job: Deferred<ImageResult> get() = deferred
        override var isDisposed: Boolean = false
            private set

        var disposeCount: Int = 0
            private set

        fun complete(result: ImageResult = mockk<SuccessResult>()) {
            deferred.complete(result)
        }

        override fun dispose() {
            if (!isDisposed) {
                isDisposed = true
                disposeCount++
                deferred.cancel()
            }
        }
    }

    private fun remotePages(count: Int): List<ReaderPage> =
        (1..count).map { num ->
            val page = testPage(number = num)
            ReaderPage(
                number = num,
                source = page.imageUrl,
                width = page.width,
                height = page.height,
            )
        }

    @Test
    fun `twelve settled pages submit eleven successful requests at depth three`() = runTest {
        val pages = remotePages(12)
        val indices = MutableSharedFlow<Int>(replay = 1)
        val requests = mutableListOf<Any>()
        val success = mockk<SuccessResult>()
        val runner = launch {
            runIncrementalPrefetch(pages, 3, indices, null, null, enqueuePage = { source ->
                requests += source
                FakeDisposable().apply { complete(success) }
            })
        }

        for (index in pages.indices) {
            indices.emit(index)
            advanceTimeBy(240L)
        }
        assertEquals(pages.drop(1).map { it.source }, requests)

        // Once the window has moved away, the disk entry may have been evicted.
        indices.emit(0)
        advanceTimeBy(240L)
        assertEquals(pages.slice(1..3).map { it.source }, requests.drop(11))
        runner.cancel()
    }

    @Test
    fun `errors and timed out requests remain eligible in overlapping windows`() = runTest {
        val pages = remotePages(5)
        val indices = MutableSharedFlow<Int>(replay = 1)
        val requests = mutableListOf<Any>()
        val stalled = FakeDisposable()
        val runner = launch {
            runIncrementalPrefetch(
                pages, 3, indices, null, null,
                enqueuePage = { source ->
                    requests += source
                    when (requests.size) {
                        2 -> FakeDisposable().apply { complete(mockk<ErrorResult>()) }
                        3 -> stalled
                        else -> FakeDisposable().apply { complete() }
                    }
                },
                batchTimeoutMs = 50L,
            )
        }

        indices.emit(0)
        advanceTimeBy(240L)
        assertTrue(stalled.isDisposed)
        indices.emit(1)
        advanceTimeBy(240L)
        assertEquals(listOf(1, 2, 3, 2, 3, 4).map { pages[it].source }, requests)
        runner.cancel()
    }

    @Test
    fun `turning one page keeps overlapping lookahead requests alive and cancels only exited pages`() =
        runTest {
            val pages = remotePages(10)
            val indexFlow = MutableSharedFlow<Int>(replay = 1)
            val enqueued = mutableListOf<Any>()
            val disposables = mutableMapOf<Any, FakeDisposable>()

            val runnerJob = launch {
                runIncrementalPrefetch(
                    pages = pages,
                    prefetchPageCount = 3,
                    indexFlow = indexFlow,
                    powerManager = null,
                    connectivityManager = null,
                    enqueuePage = { source ->
                        enqueued += source
                        FakeDisposable().also { disposables[source] = it }
                    },
                    debounceMs = 150L,
                    batchTimeoutMs = 30_000L,
                )
            }

            // Settle at index 0 -> prefetches pages[1], pages[2], pages[3]
            indexFlow.emit(0)
            advanceTimeBy(150L)
            runCurrent()

            assertEquals(
                listOf(pages[1].source, pages[2].source, pages[3].source),
                enqueued,
            )
            assertFalse(disposables.getValue(pages[1].source).isDisposed)
            assertFalse(disposables.getValue(pages[2].source).isDisposed)
            assertFalse(disposables.getValue(pages[3].source).isDisposed)

            // Advance to index 1 -> new window is pages[2], pages[3], pages[4].
            // pages[1] exited the window and must be disposed; pages[2] & pages[3] stay alive
            // and must NOT be re-enqueued; only pages[4] is newly enqueued.
            indexFlow.emit(1)
            advanceTimeBy(150L)
            runCurrent()

            assertEquals(
                listOf(pages[1].source, pages[2].source, pages[3].source, pages[4].source),
                enqueued,
            )
            assertTrue("exited page 1 must be disposed", disposables.getValue(pages[1].source).isDisposed)
            assertFalse("overlapping page 2 must stay active", disposables.getValue(pages[2].source).isDisposed)
            assertFalse("overlapping page 3 must stay active", disposables.getValue(pages[3].source).isDisposed)
            assertFalse("new page 4 must be active", disposables.getValue(pages[4].source).isDisposed)

            // Cancelling the reader disposes all remaining in-flight requests
            runnerJob.cancel()
            runCurrent()

            assertTrue(disposables.getValue(pages[2].source).isDisposed)
            assertTrue(disposables.getValue(pages[3].source).isDisposed)
            assertTrue(disposables.getValue(pages[4].source).isDisposed)
        }

    @Test
    fun `skips local pages and caps lookahead to 1 on metered networks`() = runTest {
        val pages = listOf(
            ReaderPage(number = 1, source = "https://example.invalid/1.webp", width = 100, height = 100),
            ReaderPage(number = 2, source = File("/tmp/002.webp"), width = 100, height = 100),
            ReaderPage(number = 3, source = "https://example.invalid/3.webp", width = 100, height = 100),
        )
        val connectivity = mockk<ConnectivityManager> {
            every { isActiveNetworkMetered } returns true
        }
        val power = mockk<PowerManager> {
            every { isPowerSaveMode } returns false
        }
        val indexFlow = MutableSharedFlow<Int>(replay = 1)
        val enqueued = mutableListOf<Any>()

        val runnerJob = launch {
            runIncrementalPrefetch(
                pages = pages,
                prefetchPageCount = 4,
                indexFlow = indexFlow,
                powerManager = power,
                connectivityManager = connectivity,
                enqueuePage = { source ->
                    enqueued += source
                    FakeDisposable().apply { complete() }
                },
                debounceMs = 100L,
            )
        }

        // Metered network clamps window to 1 page ahead: index 0 -> only pages[1] (which is local -> skipped)
        indexFlow.emit(0)
        advanceTimeBy(100L)
        runCurrent()
        assertTrue(enqueued.isEmpty())

        // Index 1 -> looks ahead 1 page to pages[2] (remote -> enqueued)
        indexFlow.emit(1)
        advanceTimeBy(100L)
        runCurrent()
        assertEquals(listOf(pages[2].source), enqueued)

        runnerJob.cancel()
        runCurrent()
    }
}
