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
import java.util.concurrent.TimeUnit

/**
 * When this interceptor waits, and when it declines to.
 *
 * # The rule
 *
 * A request is held back only if its slot comes free within the ceiling. A wait
 * the interceptor cannot see through is not started: the request goes out at once
 * and the server's answer -- `429` or otherwise -- reaches the caller sooner.
 *
 * That is a deliberate trade for how this app reaches the API. Traffic goes
 * through a proxy, and a proxy that drops mid-session is the ordinary failure
 * here. Waiting eight seconds to buy a slightly slower burst is a bad bargain
 * when the more likely outcome is that the connection fails anyway: the user
 * waits *and* gets an error.
 *
 * # Why a full window is never paced
 *
 * The window reports, when exhausted, the time until its oldest entry ages out --
 * close to a whole window, not one request interval. So exceeding a one-minute
 * budget means a wait measured in tens of seconds, which is past the ceiling and
 * therefore released. The tests below assert that, rather than the smoother
 * pacing the class name suggests.
 */
class RateLimitPacingTest {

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

    private fun client(onThrottled: (String, Long) -> Unit = { _, _ -> }): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(
                RateLimitInterceptor(
                    isAuthenticated = { false },
                    onThrottled = onThrottled,
                ),
            )
            .build()

    private fun request(path: String) = Request.Builder().url(server.url(path)).build()

    @Test
    fun `calls within the budget are not delayed`() {
        // Eight calls against the 10-per-minute search route: all pass untouched.
        repeat(8) { server.enqueue(MockResponse().setResponseCode(200)) }
        val client = client()

        val start = System.nanoTime()
        repeat(8) { client.newCall(request("/api/v2/search")).execute().close() }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

        assertTrue("calls under budget must not be throttled, took ${elapsedMs}ms", elapsedMs < 2_000)
        assertEquals(8, server.requestCount)
    }

    @Test
    fun `the first call on any route is never delayed`() {
        server.enqueue(MockResponse().setResponseCode(200))

        val start = System.nanoTime()
        client().newCall(request("/api/v2/search")).execute().close()
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

        assertTrue(
            "a single call must not pay an artificial delay, took ${elapsedMs}ms",
            elapsedMs < 500,
        )
    }

    @Test
    fun `an exhausted one-minute budget is released rather than waited out`() {
        // The eleventh call against the 10/min search route. The slot is most of
        // a window away, which is past the ceiling, so the request goes out
        // immediately and the server gets to answer.
        repeat(12) { server.enqueue(MockResponse().setResponseCode(200)) }
        val throttles = mutableListOf<Long>()
        val client = client { _, waited -> synchronized(throttles) { throttles += waited } }

        repeat(10) { client.newCall(request("/api/v2/search")).execute().close() }

        val start = System.nanoTime()
        client.newCall(request("/api/v2/search")).execute().close()
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

        assertTrue(
            "a wait past the ceiling must not be partly served, took ${elapsedMs}ms",
            elapsedMs < 1_000,
        )
        assertEquals(
            "no throttle may be announced for a wait that was never started",
            0,
            synchronized(throttles) { throttles.size },
        )
        assertEquals(11, server.requestCount)
    }

    @Test
    fun `an hour-long budget is released immediately`() {
        // /auth/register: 3 per hour. Same outcome, much larger margin.
        repeat(4) { server.enqueue(MockResponse().setResponseCode(200)) }
        val client = client()

        val start = System.nanoTime()
        repeat(4) { client.newCall(request("/api/v2/auth/register")).execute().close() }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

        assertTrue(
            "an hour-windowed route must not be held back, took ${elapsedMs}ms",
            elapsedMs < 2_000,
        )
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `every route the app browses with reports a wait past the ceiling when full`() {
        // This is what makes the behaviour uniform: an exhausted budget on any of
        // these routes produces a wait far longer than eight seconds, so none of
        // them is ever partially paced. Asserted through the rule table rather
        // than by timing each one.
        val browsed = listOf(
            "/api/v2/search",
            "/api/v2/galleries",
            "/api/v2/galleries/123456",
            "/api/v2/favorites",
            "/api/v2/tags/search",
        )

        browsed.forEach { path ->
            val rule = RateLimitRegistry.ruleFor(path, authenticated = false)
            assertTrue(
                "$path has a window of ${rule.windowMillis}ms, which a full refill " +
                    "would exceed the 8s ceiling",
                rule.windowMillis > 8_000L,
            )
        }
    }

    @Test
    fun `the path used by the tests is the path the registry keys on`() {
        // `normalize` strips the query string; MockWebServer's url() must produce
        // exactly the path the rule table expects, or these tests would be
        // exercising the default rule without saying so.
        val path = RateLimitRegistry.normalize(server.url("/api/v2/search").encodedPath)

        assertEquals("/api/v2/search", path)
        assertEquals(10, RateLimitRegistry.ruleFor(path, authenticated = false).permits)
    }
}
