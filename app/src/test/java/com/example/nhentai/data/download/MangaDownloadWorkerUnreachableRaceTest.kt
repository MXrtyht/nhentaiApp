package com.example.nhentai.data.download

import com.example.nhentai.testutil.testPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class MangaDownloadWorkerUnreachableRaceTest {

    @Test
    fun `unreachable stays true when in-flight page succeeds and resets streak after abort`() = runBlocking {
        val pages = (1..6).map { testPage(it) }
        val slowPageStarted = CompletableDeferred<Unit>()
        val releaseSlowPage = CompletableDeferred<Unit>()
        val slowPageSawCancellation = AtomicBoolean(false)

        val outcome = withTimeout(5_000) {
            runDownloadAll(
                pages = pages,
                initialPresentPages = 2,
                initialPageBytes = 100L,
                unreachableThreshold = 5,
                maxConcurrentPages = 2,
                isStopped = { false },
                acquireRate = {},
                withPermit = { block -> block() },
                fetchPage = { page ->
                    if (page.number == 1) {
                        slowPageStarted.complete(Unit)
                        try {
                            releaseSlowPage.await()
                        } catch (_: CancellationException) {
                            // Simulates a blocking OkHttp page call finishing right after
                            // another worker tripped ServerUnreachable and cancelled the scope.
                            slowPageSawCancellation.set(true)
                        }
                        1_234L
                    } else {
                        slowPageStarted.await()
                        -1L
                    }
                },
            )
        }

        assertTrue(
            "expected slow in-flight page to observe scope cancellation from ServerUnreachable",
            slowPageSawCancellation.get(),
        )
        assertTrue(
            "outcome must remain unreachable even after late success reset consecutiveFailures",
            outcome.unreachable,
        )
        assertEquals(listOf(2, 3, 4, 5, 6), outcome.failedPages.sorted())
        assertEquals(3, outcome.completedPages)
        assertEquals(1_334L, outcome.totalPageBytes)
    }

    @Test
    fun `stops fetching remaining pages once consecutive failure threshold is reached`() = runBlocking {
        val pages = (1..8).map { testPage(it) }
        val attempts = AtomicInteger(0)

        val outcome = withTimeout(5_000) {
            runDownloadAll(
                pages = pages,
                initialPresentPages = 0,
                initialPageBytes = 0L,
                unreachableThreshold = 5,
                maxConcurrentPages = 1,
                isStopped = { false },
                acquireRate = {},
                withPermit = { block -> block() },
                fetchPage = {
                    attempts.incrementAndGet()
                    -1L
                },
            )
        }

        assertTrue(outcome.unreachable)
        assertEquals(5, attempts.get())
        assertEquals(listOf(1, 2, 3, 4, 5), outcome.failedPages)
    }

    @Test
    fun `intermediate success resets failure streak and prevents false unreachable abort`() = runBlocking {
        val pages = (1..9).map { testPage(it) }

        val outcome = withTimeout(5_000) {
            runDownloadAll(
                pages = pages,
                initialPresentPages = 0,
                initialPageBytes = 0L,
                unreachableThreshold = 5,
                maxConcurrentPages = 1,
                isStopped = { false },
                acquireRate = {},
                withPermit = { block -> block() },
                fetchPage = { page -> if (page.number == 5) 500L else -1L },
            )
        }

        assertFalse(outcome.unreachable)
        assertEquals(listOf(1, 2, 3, 4, 6, 7, 8, 9), outcome.failedPages)
        assertEquals(1, outcome.completedPages)
        assertEquals(500L, outcome.totalPageBytes)
    }
}
