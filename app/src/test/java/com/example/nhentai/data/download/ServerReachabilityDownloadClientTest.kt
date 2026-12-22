package com.example.nhentai.data.download

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class ServerReachabilityDownloadClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `downloadClient attaches User-Agent and does not stack extra HTTP retries on 503`() {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        val baseClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        val reachability = ServerReachability(
            baseClient = baseClient,
            baseUrl = server.url("/").toString(),
        )

        val request = Request.Builder()
            .url(server.url("/galleries/1/1.webp"))
            .build()
        reachability.downloadClient().newCall(request).execute().use { response ->
            assertEquals(503, response.code)
        }

        // Only 1 network attempt should occur at the OkHttp layer because
        // MangaDownloadWorker.fetchWithRetry owns the retry budget.
        assertEquals(1, server.requestCount)
        val recorded = server.takeRequest()
        assertEquals(com.example.nhentai.BuildConfig.USER_AGENT, recorded.getHeader("User-Agent"))
    }

    @Test
    fun `isReachable caches probe result briefly across back-to-back calls`() {
        server.enqueue(MockResponse().setResponseCode(200))

        val baseClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        val reachability = ServerReachability(
            baseClient = baseClient,
            baseUrl = server.url("/").toString(),
        )

        assertEquals(true, reachability.isReachable())
        assertEquals(true, reachability.isReachable())
        assertEquals(1, server.requestCount)
    }
}
