package com.example.nhentai.data.remote.interceptor

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Verifies the retry policy: which failures are retried, how many times, and
 * that `Retry-After` is obeyed rather than overridden by the backoff curve.
 */
class RetryBackoffInterceptorTest {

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

    private fun client(
        maxAttempts: Int = 3,
        baseDelayMs: Long = 10,
        onRetry: (Int) -> Unit = {},
    ): OkHttpClient {
        val interceptor = RetryBackoffInterceptor(
            maxAttempts = maxAttempts,
            baseDelayMillis = baseDelayMs,
            maxDelayMillis = 1_000,
            onRetry = { _, attempt, _, _ -> onRetry(attempt) },
        )
        return OkHttpClient.Builder()
            .eventListenerFactory(interceptor.eventListenerFactory)
            .addInterceptor(interceptor)
            .build()
    }

    private fun request(path: String, method: String = "GET") = Request.Builder()
        .url(server.url(path))
        .method(method, if (method == "GET") null else "".toRequestBody())
        .build()

    @Test
    fun `successful response is returned without retrying`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
        var retries = 0
        val response = client(onRetry = { retries++ })
            .newCall(request("/api/v2/search")).execute()

        assertEquals(200, response.code)
        response.close()
        assertEquals(0, retries)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `429 is retried after honouring Retry-After`() {
        server.enqueue(
            MockResponse().setResponseCode(429).setHeader("Retry-After", "1"),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        var retries = 0
        val start = System.nanoTime()
        val response = client(onRetry = { retries++ })
            .newCall(request("/api/v2/search")).execute()
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

        assertEquals(200, response.code)
        response.close()
        assertEquals(1, retries)
        assertEquals(2, server.requestCount)
        // Retry-After said 1 second; the interceptor must have actually waited.
        assertTrue(
            "should have waited for Retry-After, elapsed ${elapsedMs}ms",
            elapsedMs >= 900,
        )
    }

    @Test
    fun `429 without Retry-After still backs off`() {
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        var retries = 0
        val response = client(maxAttempts = 3, onRetry = { retries++ })
            .newCall(request("/api/v2/search")).execute()

        assertEquals(200, response.code)
        response.close()
        assertEquals(1, retries)
    }

    @Test
    fun `5xx is retried up to maxAttempts then surfaces the failure`() {
        repeat(5) { server.enqueue(MockResponse().setResponseCode(503)) }

        var retries = 0
        val response = client(maxAttempts = 3, onRetry = { retries++ })
            .newCall(request("/api/v2/galleries")).execute()

        // Three attempts total: the initial call plus two retries.
        assertEquals(503, response.code)
        response.close()
        assertEquals(2, retries)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `recovers from a transient 500`() {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        val response = client().newCall(request("/api/v2/galleries")).execute()
        assertEquals(200, response.code)
        response.close()
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `POST is not retried on 5xx`() {
        // Replaying a mutation could create a duplicate comment or favorite, so
        // the policy must leave it alone.
        repeat(4) { server.enqueue(MockResponse().setResponseCode(503)) }

        var retries = 0
        val response = client(
            maxAttempts = 3,
            onRetry = { retries++ },
        ).newCall(
            request("/api/v2/galleries/1/comments", method = "POST"),
        ).execute()

        assertEquals(503, response.code)
        response.close()
        assertEquals("POST must not be retried", 0, retries)
        assertEquals("only the original request should be sent", 1, server.requestCount)
    }

    @Test
    fun `4xx other than 429 is not retried`() {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(200))

        var retries = 0
        val response = client(onRetry = { retries++ })
            .newCall(request("/api/v2/galleries/1")).execute()

        assertEquals(404, response.code)
        response.close()
        assertEquals(0, retries)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `connection failure is retried for idempotent calls`() {
        // No responses enqueued and the server is shut down mid-test would be
        // flaky; instead point at a closed port so every attempt throws.
        val deadServer = MockWebServer()
        deadServer.start()
        val port = deadServer.port
        deadServer.shutdown()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                RetryBackoffInterceptor(
                    maxAttempts = 2,
                    baseDelayMillis = 10,
                    maxDelayMillis = 100,
                ),
            )
            .connectTimeout(200, TimeUnit.MILLISECONDS)
            .readTimeout(200, TimeUnit.MILLISECONDS)
            .build()

        val start = System.nanoTime()
        var thrown: Throwable? = null
        try {
            client.newCall(
                Request.Builder().url("http://127.0.0.1:$port/api/v2/search").build(),
            ).execute()
        } catch (e: IOException) {
            thrown = e
        }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

        assertTrue("expected an IOException after retries", thrown != null)
        // Two attempts with ~10ms backoff; must not hang.
        assertTrue("should fail fast, took ${elapsedMs}ms", elapsedMs < 5_000)
    }

    @Test
    fun `Retry-After longer than the cap is not waited out`() {
        // A server asking for ten minutes should surface the 429 rather than
        // block a background thread for that long.
        server.enqueue(
            MockResponse().setResponseCode(429).setHeader("Retry-After", "600"),
        )

        val start = System.nanoTime()
        val response = client().newCall(request("/api/v2/search")).execute()
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

        assertEquals(429, response.code)
        response.close()
        assertTrue(
            "must return the 429 instead of waiting minutes, took ${elapsedMs}ms",
            elapsedMs < 3_000,
        )
    }

    @Test
    fun `parseRetryAfterMillis caps overflowing delta-seconds and normalizes edge values`() {
        assertNull(parseRetryAfterMillis(null))
        assertNull(parseRetryAfterMillis("   "))
        assertNull(parseRetryAfterMillis("abc"))
        assertNull(parseRetryAfterMillis("Wed, 21 Oct 2026 07:28:00 GMT"))
        assertEquals(0L, parseRetryAfterMillis("0"))
        assertEquals(0L, parseRetryAfterMillis("-10"))
        assertEquals(42_000L, parseRetryAfterMillis(" 42 "))

        val maxExactSeconds = Long.MAX_VALUE / 1_000L
        assertEquals(maxExactSeconds * 1_000L, parseRetryAfterMillis(maxExactSeconds.toString()))
        assertEquals(Long.MAX_VALUE, parseRetryAfterMillis((maxExactSeconds + 1L).toString()))
        assertEquals(Long.MAX_VALUE, parseRetryAfterMillis(Long.MAX_VALUE.toString()))
    }

    @Test
    fun `overflowing Retry-After header returns 429 without retrying`() {
        server.enqueue(
            MockResponse().setResponseCode(429).setHeader("Retry-After", Long.MAX_VALUE.toString()),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        var retries = 0
        val response = client(maxAttempts = 3, onRetry = { retries++ })
            .newCall(request("/api/v2/search")).execute()

        assertEquals(429, response.code)
        response.close()
        assertEquals("overflowing Retry-After must not wrap to 0 and retry", 0, retries)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `just-over-max Retry-After header returns 429 without retrying`() {
        val overflowingSeconds = (Long.MAX_VALUE / 1_000L) + 1L
        server.enqueue(
            MockResponse().setResponseCode(429).setHeader("Retry-After", overflowingSeconds.toString()),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        var retries = 0
        val response = client(maxAttempts = 3, onRetry = { retries++ })
            .newCall(request("/api/v2/search")).execute()

        assertEquals(429, response.code)
        response.close()
        assertEquals("just-over-max Retry-After must not wrap negative and retry", 0, retries)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `cancelled call is not retried or logged`() {
        server.enqueue(MockResponse().setResponseCode(200).setBodyDelay(5, TimeUnit.SECONDS))

        var retries = 0
        val call = client(maxAttempts = 3, onRetry = { retries++ })
            .newCall(request("/api/v2/galleries"))
        call.cancel()

        var thrown: Throwable? = null
        try {
            call.execute()
        } catch (e: IOException) {
            thrown = e
        }

        assertTrue("expected an IOException for cancelled call", thrown != null)
        assertEquals("cancelled call must not invoke onRetry", 0, retries)
    }

    @Test
    fun `cancelling call mid-backoff aborts sleep immediately`() {
        // Server demands a 30-second Retry-After; cancelling mid-backoff must wake
        // the waiting latch immediately rather than sleeping out the 30s delay.
        server.enqueue(
            MockResponse().setResponseCode(429).setHeader("Retry-After", "30"),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        val enteredBackoff = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val thrown = AtomicReference<Throwable?>()

        val call = client(
            maxAttempts = 3,
            onRetry = { enteredBackoff.countDown() },
        ).newCall(request("/api/v2/galleries"))

        thread(name = "backoff-cancel-test") {
            try {
                call.execute().close()
            } catch (t: Throwable) {
                thrown.set(t)
            } finally {
                finished.countDown()
            }
        }

        assertTrue("call should enter backoff", enteredBackoff.await(2, TimeUnit.SECONDS))
        // Let the worker thread park on the CountDownLatch before cancelling.
        Thread.sleep(25)

        val cancelStart = System.nanoTime()
        call.cancel()
        assertTrue("cancelled call should return promptly", finished.await(2, TimeUnit.SECONDS))
        val cancelToExitMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelStart)

        assertTrue("expected an IOException when cancelled mid-backoff", thrown.get() is IOException)
        assertEquals("cancelled call must not send a retry request", 1, server.requestCount)
        assertTrue(
            "expected immediate wake-up on cancel, took ${cancelToExitMs}ms",
            cancelToExitMs < 1_000,
        )
    }

    @Test
    fun `cancelling one call mid-backoff does not wake another concurrent call`() {
        val callBAttempts = AtomicInteger(0)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse =
                when (request.path) {
                    "/api/v2/call-a" -> MockResponse().setResponseCode(429).setHeader("Retry-After", "30")
                    "/api/v2/call-b" -> if (callBAttempts.incrementAndGet() == 1) {
                        MockResponse().setResponseCode(429).setHeader("Retry-After", "1")
                    } else {
                        MockResponse().setResponseCode(200).setBody("ok")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
        }

        val bothInBackoff = CountDownLatch(2)
        val callAFinished = CountDownLatch(1)
        val callAThrown = AtomicReference<Throwable?>()
        val callBCode = AtomicReference<Int?>()

        val sharedClient = client(
            maxAttempts = 3,
            onRetry = { bothInBackoff.countDown() },
        )

        val callA = sharedClient.newCall(request("/api/v2/call-a"))
        val callB = sharedClient.newCall(request("/api/v2/call-b"))

        val threadA = thread(name = "backoff-call-a") {
            try {
                callA.execute().close()
            } catch (t: Throwable) {
                callAThrown.set(t)
            } finally {
                callAFinished.countDown()
            }
        }

        val startB = System.nanoTime()
        var elapsedBMs = 0L
        val threadB = thread(name = "backoff-call-b") {
            callB.execute().use { resp ->
                callBCode.set(resp.code)
            }
            elapsedBMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startB)
        }

        assertTrue("both calls should enter backoff", bothInBackoff.await(2, TimeUnit.SECONDS))
        Thread.sleep(25)

        callA.cancel()
        assertTrue("call A should abort immediately", callAFinished.await(1, TimeUnit.SECONDS))
        assertTrue("call A should throw IOException", callAThrown.get() is IOException)

        threadA.join(1_000)
        threadB.join(3_000)

        assertEquals("call B should still complete after its own backoff", 200, callBCode.get())
        assertTrue(
            "call B must honour its 1s Retry-After even after call A was cancelled, elapsed ${elapsedBMs}ms",
            elapsedBMs >= 850,
        )
    }
}
