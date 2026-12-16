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

class SoutubotHeadersInterceptorTest {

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

    @Test
    fun `soutubot requests carry browser headers without cookies and use okhttp gzip`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        val client = OkHttpClient.Builder()
            .addInterceptor(SoutubotHeadersInterceptor)
            .build()
        client.newCall(
            Request.Builder().url(server.url("/api/search/jobs/test")).build(),
        ).execute().use { response ->
            assertEquals(200, response.code)
        }

        val request = server.takeRequest()
        assertEquals("application/json", request.getHeader("Accept"))
        assertEquals("zh-CN", request.getHeader("Accept-Language"))
        assertEquals("u=1, i", request.getHeader("Priority"))
        assertEquals(SoutubotHeadersInterceptor.SEC_CH_UA, request.getHeader("Sec-Ch-Ua"))
        assertEquals("?0", request.getHeader("Sec-Ch-Ua-Mobile"))
        assertEquals("\"Windows\"", request.getHeader("Sec-Ch-Ua-Platform"))
        assertEquals("empty", request.getHeader("Sec-Fetch-Dest"))
        assertEquals("cors", request.getHeader("Sec-Fetch-Mode"))
        assertEquals("same-origin", request.getHeader("Sec-Fetch-Site"))
        assertEquals(SoutubotHeadersInterceptor.USER_AGENT, request.getHeader("User-Agent"))
        assertNull("cf_clearance/cookies must never be baked into the client", request.getHeader("Cookie"))
        assertEquals("gzip", request.getHeader("Accept-Encoding"))
        assertNotNull(request.getHeader("Host"))
    }
}
