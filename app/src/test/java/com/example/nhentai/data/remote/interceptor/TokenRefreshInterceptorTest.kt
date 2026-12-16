package com.example.nhentai.data.remote.interceptor

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * The refresh-and-replay path.
 *
 * # What this pins
 *
 * An access token that has expired must be renewed silently, and a refresh that
 * *fails* must not turn one request into two. The interceptor used to close the
 * original 401 and then call `proceed()` again with the same dead credential,
 * which arrived at the same 401 by the more expensive route: the replay re-enters
 * `RateLimitInterceptor` and spends a second slot from the same per-route budget.
 * A session that had simply ended therefore halved the screen's request allowance
 * and made the app wait out its own throttle.
 *
 * The assertion is a request count, which is the only thing that distinguishes the
 * two implementations -- both return a 401.
 */
class TokenRefreshInterceptorTest {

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
        hasUserToken: Boolean = true,
        refresh: (String?) -> String? = { null },
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(
            TokenRefreshInterceptor(
                hasUserToken = { hasUserToken },
                refresh = refresh,
            ),
        )
        .build()

    private fun request(path: String = "/api/v2/favorites") =
        Request.Builder().url(server.url(path)).build()

    @Test
    fun `a successful response is passed through untouched`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        var refreshes = 0

        client(refresh = { _ -> refreshes++; "new" }).newCall(request()).execute().use {
            assertEquals(200, it.code)
        }

        assertEquals(0, refreshes)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a 401 with a working refresh is replayed once with the new token`() {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        client(refresh = { _ -> "fresh-token" }).newCall(request()).execute().use {
            assertEquals(200, it.code)
        }

        assertEquals(2, server.requestCount)

        server.takeRequest()
        val replay = server.takeRequest()
        assertEquals("User fresh-token", replay.getHeader("Authorization"))
        // The marker that stops a second refresh from being attempted.
        assertEquals("1", replay.getHeader("X-Token-Retried"))
    }

    @Test
    fun `a failed refresh returns the original 401 without replaying`() {
        // The regression this test exists for. A null refresh means the refresh
        // token itself was rejected -- the ordinary way a session ends.
        server.enqueue(MockResponse().setResponseCode(401))

        client(refresh = { _ -> null }).newCall(request()).execute().use {
            assertEquals(401, it.code)
        }

        assertEquals(
            "the request was replayed against a dead credential",
            1,
            server.requestCount,
        )
    }

    @Test
    fun `a refresh that throws returns the 401 without replaying`() {
        server.enqueue(MockResponse().setResponseCode(401))
        var attempts = 0

        client(refresh = { _ ->
            attempts++
            throw IOException("proxy went away mid-refresh")
        }).newCall(request()).execute().use {
            assertEquals(401, it.code)
        }

        assertEquals(1, attempts)
        assertEquals(
            "a network failure during refresh must not double the request",
            1,
            server.requestCount,
        )
    }

    @Test
    fun `a request without a user token is not refreshed`() {
        server.enqueue(MockResponse().setResponseCode(401))
        val refreshCalls = AtomicInteger()

        client(hasUserToken = false, refresh = { _ -> refreshCalls.incrementAndGet(); "x" })
            .newCall(request()).execute().use {
                assertEquals(401, it.code)
            }

        assertEquals(0, refreshCalls.get())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a 401 passes the rejected access token to the refresh callback`() {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        var rejectedToken: String? = null

        val request = Request.Builder()
            .url(server.url("/api/v2/favorites"))
            .header("Authorization", "User expired-token")
            .build()

        client(refresh = { failed ->
            rejectedToken = failed
            "fresh-token"
        }).newCall(request).execute().use {
            assertEquals(200, it.code)
        }

        assertEquals("expired-token", rejectedToken)
    }

    @Test
    fun `the refresh endpoint itself is never refreshed`() {
        // Refreshing a refresh is how an infinite chain starts.
        server.enqueue(MockResponse().setResponseCode(401))
        var refreshes = 0

        client(refresh = { _ -> refreshes++; "x" })
            .newCall(request("/api/v2/auth/refresh")).execute().use {
                assertEquals(401, it.code)
            }

        assertEquals(0, refreshes)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `login is never refreshed`() {
        // A 401 from login means the password was wrong, not that a token expired.
        server.enqueue(MockResponse().setResponseCode(401))
        var refreshes = 0

        client(refresh = { _ -> refreshes++; "x" })
            .newCall(request("/api/v2/auth/login")).execute().use {
                assertEquals(401, it.code)
            }

        assertEquals(0, refreshes)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a replayed request that is still 401 gives up instead of looping`() {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(401))
        val refreshes = AtomicInteger()

        client(refresh = { _ -> refreshes.incrementAndGet(); "still-bad" })
            .newCall(request()).execute().use {
                assertEquals(401, it.code)
            }

        // Refreshed once, replayed once, then handed back. Not a third attempt.
        assertEquals(1, refreshes.get())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `other error codes are not treated as an expired token`() {
        server.enqueue(MockResponse().setResponseCode(500))
        var refreshes = 0

        client(refresh = { _ -> refreshes++; "x" }).newCall(request()).execute().use {
            assertEquals(500, it.code)
        }

        assertEquals(0, refreshes)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `the original response body survives a failed refresh`() {
        // The response returned to the caller must still be readable. An earlier
        // implementation closed it before deciding whether to replay, so the
        // failure paths returned a closed body.
        server.enqueue(
            MockResponse().setResponseCode(401).setBody("""{"error":"token expired"}"""),
        )

        client(refresh = { _ -> null }).newCall(request()).execute().use { response ->
            val body = response.body.string()
            assertNotNull(body)
            assertEquals("""{"error":"token expired"}""", body)
        }
    }

    @Test
    fun `no authorization header is added when the refresh returns null`() {
        server.enqueue(MockResponse().setResponseCode(401))

        client(refresh = { _ -> null }).newCall(request()).execute().use { assertEquals(401, it.code) }

        val sent = server.takeRequest()
        assertNull(sent.getHeader("Authorization"))
    }
}
