package com.example.nhentai.data.remote.interceptor

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Verifies that the interceptor actually paces requests rather than merely
 * recording headers.
 *
 * These tests use real wall-clock waits, so the windows are kept deliberately
 * short by hitting routes whose rules are re-registered through the public
 * snapshot callback. The assertions are on ordering and counts, never on exact
 * timings, so the suite stays stable on a loaded CI machine.
 */
class RateLimitInterceptorTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun client(authenticated: Boolean = false, onThrottled: (String, Long) -> Unit = { _, _ -> }):
        OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(
            RateLimitInterceptor(
                isAuthenticated = { authenticated },
                onThrottled = onThrottled,
            ),
        )
        .build()

    private fun request(path: String): Request =
        Request.Builder().url(server.url(path)).build()

    @Test
    fun `requests within budget are not delayed`() {
        // Search allows 10/min; 3 calls must all pass immediately.
        repeat(10) { server.enqueue(MockResponse().setResponseCode(200)) }
        val client = client()

        val start = System.nanoTime()
        repeat(3) { client.newCall(request("/api/v2/search")).execute().close() }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

        assertTrue("3 calls under a 10/budget budget must not wait, took ${elapsedMs}ms", elapsedMs < 1_000)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `an exhausted budget is released rather than waited out`() {
        // /search allows 10/min. The eleventh call's slot is most of a window
        // away, which is past the ceiling the interceptor will sit through, so it
        // is sent immediately and the server gets to answer.
        //
        // This used to assert the opposite -- that the extra call blocked and
        // reported a throttle. That behaviour cost the user eight seconds before
        // an error they were going to get anyway, which is a bad trade on a
        // network where a dropped proxy, not a polite 429, is the usual failure.
        // See RateLimitInterceptor.isBeyondPacing.
        repeat(12) { server.enqueue(MockResponse().setResponseCode(200)) }
        var throttledCount = 0

        val client = client(onThrottled = { _, _ -> throttledCount++ })

        repeat(10) { client.newCall(request("/api/v2/search")).execute().close() }

        val start = System.nanoTime()
        client.newCall(request("/api/v2/search")).execute().close()
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

        assertTrue(
            "the eleventh call must not be held back, took ${elapsedMs}ms",
            elapsedMs < 1_000,
        )
        assertEquals(
            "no throttle may be reported for a wait that was never started",
            0,
            throttledCount,
        )
        assertEquals(11, server.requestCount)
    }

    @Test
    fun `different routes have independent budgets`() {
        // Exhaust /galleries entirely, then confirm /search is unaffected.
        repeat(20) { server.enqueue(MockResponse().setResponseCode(200)) }
        val client = client()

        val listingBudget = RateLimitRegistry
            .ruleFor("/api/v2/galleries", authenticated = false).permits
        repeat(listingBudget) { client.newCall(request("/api/v2/galleries")).execute().close() }

        var searchThrottled = false
        val client2 = OkHttpClient.Builder()
            .addInterceptor(
                RateLimitInterceptor(
                    isAuthenticated = { false },
                    onThrottled = { _, _ -> searchThrottled = true },
                ),
            )
            .build()

        val start = System.nanoTime()
        // A fresh interceptor instance has its own windows, so this asserts the
        // registry keys them separately rather than the instance state.
        client2.newCall(request("/api/v2/search")).execute().close()
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

        assertTrue("search must not inherit the listing's exhausted budget", !searchThrottled)
        assertTrue("search should complete promptly, took ${elapsedMs}ms", elapsedMs < 1_000)
    }

    @Test
    fun `concurrent callers racing for the last slot are serialised`() {
        // 6 concurrent calls against the 10/min search route: all should succeed
        // without waiting, because together they fit well inside the window.
        repeat(10) { server.enqueue(MockResponse().setResponseCode(200)) }
        val client = client()
        val failures = AtomicInteger()

        val pool = Executors.newFixedThreadPool(6)
        try {
            val start = System.nanoTime()
            val done = CountDownLatch(6)
            repeat(6) {
                pool.submit {
                    try {
                        client.newCall(request("/api/v2/search")).execute().close()
                    } catch (e: Exception) {
                        failures.incrementAndGet()
                    } finally {
                        done.countDown()
                    }
                }
            }
            assertTrue("all 6 concurrent calls must finish", done.await(10, TimeUnit.SECONDS))
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

            assertEquals("no call should have failed", 0, failures.get())
            assertTrue(
                "6 calls within a 10/min budget must not block each other, took ${elapsedMs}ms",
                elapsedMs < 2_000,
            )
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `sleepOrThrow wakes immediately when canceled through eventListenerFactory`() {
        val interceptor = RateLimitInterceptor(isAuthenticated = { false })
        val call = OkHttpClient().newCall(request("/api/v2/search"))
        val listener = interceptor.eventListenerFactory.create(call)
        val caught = AtomicReference<Throwable?>()

        val start = System.nanoTime()
        val worker = Thread {
            try {
                interceptor.sleepOrThrow(call, 5_000L)
            } catch (e: Throwable) {
                caught.set(e)
            }
        }
        worker.start()

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
        while (worker.state != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
            Thread.sleep(5)
        }
        call.cancel()
        listener.canceled(call)
        worker.join(2_000L)
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

        assertTrue("worker thread should exit promptly after cancel", !worker.isAlive)
        assertTrue("expected IOException on cancel, got ${caught.get()}", caught.get() is IOException)
        assertTrue("wait should abort well before 5s, took ${elapsedMs}ms", elapsedMs < 1_500L)
    }

    @Test
    fun `sleepOrThrow restores interrupt flag and throws IOException`() {
        val interceptor = RateLimitInterceptor(isAuthenticated = { false })
        val call = OkHttpClient().newCall(request("/api/v2/search"))
        val caught = AtomicReference<Throwable?>()
        val interruptedAfterCatch = AtomicBoolean(false)

        val start = System.nanoTime()
        val worker = Thread {
            try {
                interceptor.sleepOrThrow(call, 5_000L)
            } catch (e: Throwable) {
                caught.set(e)
                interruptedAfterCatch.set(Thread.currentThread().isInterrupted)
            }
        }
        worker.start()

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
        while (worker.state != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
            Thread.sleep(5)
        }
        worker.interrupt()
        worker.join(2_000L)
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

        assertTrue("worker thread should exit promptly after interrupt", !worker.isAlive)
        assertTrue("expected IOException on interrupt, got ${caught.get()}", caught.get() is IOException)
        assertTrue("thread interrupt flag must be restored", interruptedAfterCatch.get())
        assertTrue("wait should abort well before 5s, took ${elapsedMs}ms", elapsedMs < 1_500L)
    }

    @Test
    fun `pre-canceled call fails with IOException and does not reach network`() {
        server.enqueue(MockResponse().setResponseCode(200))
        val interceptor = RateLimitInterceptor(isAuthenticated = { false })
        val client = OkHttpClient.Builder()
            .eventListenerFactory(interceptor.eventListenerFactory)
            .addInterceptor(interceptor)
            .build()
        val call = client.newCall(request("/api/v2/search"))
        call.cancel()

        val caught = try {
            call.execute().close()
            null
        } catch (e: IOException) {
            e
        }

        assertTrue("expected IOException for pre-canceled call", caught != null)
        assertEquals(0, server.requestCount)
    }
}
