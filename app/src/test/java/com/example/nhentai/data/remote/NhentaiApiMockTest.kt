package com.example.nhentai.data.remote

import com.example.nhentai.data.remote.dto.AutocompleteRequestDto
import com.example.nhentai.data.remote.interceptor.AuthInterceptor
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Exercises the real Retrofit stack against a [MockWebServer].
 *
 * This is the closest thing to an integration test that can run without a
 * device: it verifies the request the API produces (path, query, headers) and
 * the deserialization of a realistic response body.
 */
class NhentaiApiMockTest {

    private lateinit var server: MockWebServer
    private lateinit var api: NhentaiApi

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
        isLenient = true
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = buildApi(accessToken = "test-access-token")
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun buildApi(accessToken: String?): NhentaiApi {
        val client = OkHttpClient.Builder()
            .addInterceptor(
                AuthInterceptor(
                    userAgent = "NhentaiClient/0.1.0 (test)",
                    accessToken = { accessToken },
                ),
            )
            .build()

        return Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(NhentaiApi::class.java)
    }

    @Test
    fun `getAllGalleries sends auth, user-agent and paging params`() = runTest {
        server.enqueue(jsonResponse(GALLERY_LIST_BODY))

        val response = api.getAllGalleries(page = 2, perPage = 25)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v2/galleries?page=2&per_page=25", request.path)
        assertEquals("User test-access-token", request.getHeader("Authorization"))
        assertEquals("NhentaiClient/0.1.0 (test)", request.getHeader("User-Agent"))

        assertEquals(2, response.numPages)
        assertEquals(1, response.result.size)

        val gallery = response.result.single()
        assertEquals(177013L, gallery.id)
        assertEquals("987654", gallery.mediaId)
        assertEquals("galleries/987654/cover.jpg", gallery.thumbnail)
        assertEquals(listOf(1L, 2L), gallery.tagIds)
    }

    @Test
    fun `getGallery forwards the include parameter`() = runTest {
        server.enqueue(jsonResponse(GALLERY_DETAIL_BODY))

        val detail = api.getGallery(galleryId = 177013L, include = "comments,related,favorite")

        val request = server.takeRequest()
        assertTrue(request.path!!.startsWith("/api/v2/galleries/177013?include="))
        assertTrue(request.path!!.contains("favorite"))
        assertEquals("Sample Title", detail.title.english)
        assertEquals(1, detail.pages.size)
        assertNotNull(detail.isFavorited)
    }

    @Test
    fun `signed out sends no Authorization header`() = runTest {
        val anonymousApi = buildApi(accessToken = null)
        server.enqueue(jsonResponse(CONFIG_BODY))

        anonymousApi.getConfig()

        val request = server.takeRequest()
        assertNull(request.getHeader("Authorization"))
        assertEquals("NhentaiClient/0.1.0 (test)", request.getHeader("User-Agent"))
    }

    @Test
    fun `listing sessions authenticates by refresh token and omits the user token`() = runTest {
        server.enqueue(jsonResponse("[]"))

        api.getSessions(refreshToken = "test-refresh-token")

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("test-refresh-token", request.getHeader("x-refresh-token"))
        // Both credentials on one request would be ambiguous, and the endpoint
        // documents that it reads the refresh token.
        assertNull(request.getHeader("Authorization"))
    }

    @Test
    fun `revoking a session still carries the user token`() = runTest {
        server.enqueue(jsonResponse("{}"))

        api.revokeSession("session-1")

        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v2/auth/sessions/session-1", request.path)
        // This is the regression. The interceptor used to skip Authorization for
        // any path containing `/auth/sessions`, which caught this DELETE as well;
        // the request then carried neither header and could only answer 401.
        assertEquals("User test-access-token", request.getHeader("Authorization"))
    }

    @Test
    fun `signed in sends the token with the User prefix`() = runTest {
        server.enqueue(jsonResponse(CONFIG_BODY))

        api.getConfig()

        // nhentai's own scheme, not Bearer: the tests pin the prefix because a
        // wrong one fails with an uninformative 401.
        assertEquals("User test-access-token", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `429 is translated into a retryable RateLimited error with Retry-After`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .setHeader("Content-Type", "application/json")
                .setHeader("Retry-After", "12")
                .setBody("""{"error":"Too many requests"}"""),
        )

        val result = apiCall { api.getAllGalleries() }

        val error = result.exceptionOrNull()
        assertTrue("expected RateLimited, got $error", error is ApiException.RateLimited)
        error as ApiException.RateLimited
        assertEquals(12L, error.retryAfterSeconds)
        assertTrue(error.isRetryable)
    }

    @Test
    fun `403 becomes a non-retryable Unauthorized error`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"error":"Feature is currently disabled"}"""),
        )

        val result = apiCall { api.getGallery(1L) }

        val error = result.exceptionOrNull()
        assertTrue("expected Unauthorized, got $error", error is ApiException.Unauthorized)
        error as ApiException.Unauthorized
        assertEquals(403, error.code)
        assertEquals("Feature is currently disabled", error.message)
        assertTrue(!error.isRetryable)
    }

    @Test
    fun `searchTags posts the prefix, the type and the limit as JSON`() = runTest {
        server.enqueue(jsonResponse(TAG_LIST_BODY))

        val tags = api.searchTags(
            AutocompleteRequestDto(query = "foo", type = "artist", limit = 6),
        )

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v2/tags/search", request.path)
        assertTrue(request.getHeader("Content-Type")!!.startsWith("application/json"))

        // The body is what decides which kind is offered, so it is asserted field by
        // field rather than by substring.
        val body = json.parseToJsonElement(request.body.readUtf8()) as JsonObject
        assertEquals("foo", body["query"]!!.jsonPrimitive.content)
        assertEquals("artist", body["type"]!!.jsonPrimitive.content)
        assertEquals("6", body["limit"]!!.jsonPrimitive.content)

        assertEquals(2, tags.size)
        assertEquals("english", tags.first().name)
    }

    @Test
    fun `searchTags omits a null type rather than sending one`() = runTest {
        server.enqueue(jsonResponse("[]"))

        api.searchTags(AutocompleteRequestDto(query = "foo"))

        // `explicitNulls = false` on the shared Json instance is what makes this hold;
        // an explicit `"type": null` is accepted by the server but says something the
        // caller did not mean.
        assertTrue(!server.takeRequest().body.readUtf8().contains("type"))
    }

    @Test
    fun `404 becomes NotFound`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"error":"Not found"}"""),
        )

        val result = apiCall { api.getGallery(42L) }

        assertTrue(result.exceptionOrNull() is ApiException.NotFound)
    }

    private fun jsonResponse(body: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private companion object {
        val GALLERY_LIST_BODY = """
            {
              "result": [
                {
                  "id": 177013,
                  "media_id": "987654",
                  "english_title": "Sample Title",
                  "japanese_title": null,
                  "thumbnail": "galleries/987654/cover.jpg",
                  "thumbnail_width": 250,
                  "thumbnail_height": 350,
                  "num_pages": 42,
                  "num_favorites": 1234,
                  "tag_ids": [1, 2],
                  "blacklisted": false
                }
              ],
              "num_pages": 2,
              "per_page": 25,
              "total": null
            }
        """.trimIndent()

        val GALLERY_DETAIL_BODY = """
            {
              "id": 177013,
              "media_id": "987654",
              "title": { "english": "Sample Title", "japanese": null, "pretty": "Sample Title" },
              "cover": { "path": "galleries/987654/cover.jpg", "width": 350, "height": 500 },
              "thumbnail": { "path": "galleries/987654/thumb.jpg", "width": 250, "height": 350 },
              "scanlator": "",
              "upload_date": 1600000000,
              "tags": [],
              "num_pages": 1,
              "num_favorites": 5,
              "pages": [
                {
                  "number": 1,
                  "path": "galleries/987654/1.jpg",
                  "width": 1280,
                  "height": 1800,
                  "thumbnail": "galleries/987654/1t.jpg",
                  "thumbnail_width": 200,
                  "thumbnail_height": 281
                }
              ],
              "is_favorited": false
            }
        """.trimIndent()

        val TAG_LIST_BODY = """
            [
              { "id": 1, "type": "language", "name": "english", "slug": "english", "url": "/language/english/", "count": 900000 },
              { "id": 2, "type": "tag", "name": "sole female", "slug": "sole-female", "url": "/tag/sole-female/", "count": 500000 }
            ]
        """.trimIndent()

        val CONFIG_BODY = """
            {
              "image_servers": ["https://i1.nhentai.net"],
              "thumb_servers": ["https://t1.nhentai.net"]
            }
        """.trimIndent()
    }
}
