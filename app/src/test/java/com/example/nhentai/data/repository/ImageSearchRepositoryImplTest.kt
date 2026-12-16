package com.example.nhentai.data.repository

import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.data.remote.SoutubotApi
import com.example.nhentai.data.remote.interceptor.SoutubotHeadersInterceptor
import com.example.nhentai.domain.model.Language
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class ImageSearchRepositoryImplTest {

    private lateinit var server: MockWebServer
    private lateinit var repository: ImageSearchRepositoryImpl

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

        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(
                OkHttpClient.Builder()
                    .addInterceptor(SoutubotHeadersInterceptor)
                    .build(),
            )
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(SoutubotApi::class.java)

        repository = ImageSearchRepositoryImpl(soutubotApi = api)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `searchByImage uploads a job, polls, and maps nhentai hits`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(202)
                .setBody(jobStatus(state = "uploading")),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "job_id": "ignored-by-app",
                      "state": "completed",
                      "result_id": "inline-result",
                      "result": $RESULT_PAYLOAD
                    }
                    """.trimIndent(),
                ),
        )

        val matches = repository.searchByImage(
            imageBytes = "image-bytes".toByteArray(),
            fileName = "search.jpg",
            mimeType = "image/jpeg",
        ).getOrThrow()

        assertEquals(listOf(485679L, 705842L, 777L), matches.map { it.gallery.id })
        assertEquals(79.4f, matches[0].similarity, 0.001f)
        assertEquals("79.4%", matches[0].similarityText)
        assertEquals(
            "[Inamoto Ineko] Gikon Kyuujitsu Gentei, Otona no Koi Hajimemasu 1 [Chinese] [AI Translated]",
            matches[0].gallery.title,
        )
        assertEquals(
            "[稲本いねこ] 偽婚 休日限定、オトナの恋はじめます（分冊版）1",
            matches[0].gallery.japaneseTitle,
        )
        assertEquals("https://img.example.invalid/nh/485679/page-4.webp", matches[0].gallery.thumbnailUrl)
        assertEquals(26, matches[0].gallery.pageCount)
        assertEquals(Language.CHINESE, matches[0].gallery.language)
        assertEquals(0, matches[0].gallery.favoriteCount)
        assertTrue(matches[0].gallery.tagIds.isEmpty())
        assertFalse(matches[0].gallery.isBlacklisted)

        // Hit with no primary title falls back to the alias; missing facts stay at defaults.
        assertEquals("Alias title only", matches[1].gallery.title)
        assertNull(matches[1].gallery.japaneseTitle)
        assertEquals(Language.JAPANESE, matches[1].gallery.language)
        assertEquals(0, matches[1].gallery.pageCount)

        // Source/id fallback through metadata.source, and no title at all.
        assertEquals("nhentai #777", matches[2].gallery.title)
        assertNull(matches[2].gallery.language)
        assertEquals(0, matches[2].gallery.pageCount)

        val post = server.takeRequest()
        assertEquals("POST", post.method)
        assertTrue(Regex("/api/search/jobs/[0-9a-fA-F-]{36}").matches(post.path.orEmpty()))
        assertEquals("application/json", post.getHeader("Accept"))
        assertEquals("zh-CN", post.getHeader("Accept-Language"))

        val body = post.body.readUtf8()
        assertTrue(body.contains("name=\"file\""))
        assertTrue(body.contains("filename=\"search.jpg\""))
        assertTrue(body.contains("image-bytes"))
        assertEquals("true", multipartValue(body, "image_processing_enabled"))
        assertEquals("1.2", multipartValue(body, "factor"))
        assertEquals("display", multipartValue(body, "metadata_mode"))
        assertEquals("50", multipartValue(body, "top_k"))
        assertFalse(body.contains("api_key"))

        val poll = server.takeRequest()
        assertEquals("GET", poll.method)
        assertEquals(post.path, poll.path)
        assertEquals("application/json", poll.getHeader("Accept"))
        assertEquals("zh-CN", poll.getHeader("Accept-Language"))
    }

    @Test
    fun `completed job without inline result fetches the results endpoint`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(202)
                .setBody(jobStatus(state = "uploading")),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "job_id": "ignored-by-app",
                      "state": "completed",
                      "result_id": "20261216100754_result",
                      "result": null
                    }
                    """.trimIndent(),
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "result_id": "20261216100754_result",
                      "status": "ok",
                      "results": [
                        {
                          "score": 44.4,
                          "path_segments": [
                            {
                              "source_key": "nhentai",
                              "external_id": "123456",
                              "thumbnail_url": "https://img.example.invalid/123456.webp",
                              "metadata": {
                                "title": { "primary": "Second result" },
                                "facts": { "language": "english", "page_count": 12 }
                              }
                            }
                          ]
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val matches = repository.searchByImage(byteArrayOf(1, 2, 3)).getOrThrow()

        assertEquals(1, matches.size)
        assertEquals(123456L, matches[0].gallery.id)
        assertEquals("44.4%", matches[0].similarityText)
        assertEquals("Second result", matches[0].gallery.title)
        assertEquals(Language.ENGLISH, matches[0].gallery.language)
        assertEquals(12, matches[0].gallery.pageCount)

        val post = server.takeRequest()
        val poll = server.takeRequest()
        val result = server.takeRequest()
        assertEquals(post.path, poll.path)
        assertEquals("/api/results/20261216100754_result", result.path)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `failed job surfaces the server error detail and does not poll`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "job_id": "failed-object",
                      "state": "failed",
                      "error": { "detail": "Invalid image" }
                    }
                    """.trimIndent(),
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "job_id": "failed-string",
                      "state": "failed",
                      "error": "Upstream unavailable"
                    }
                    """.trimIndent(),
                ),
        )

        val objectError = repository.searchByImage(byteArrayOf(1)).exceptionOrNull()
        assertTrue(objectError is ApiException.Server)
        assertEquals(502, (objectError as ApiException.Server).code)
        assertEquals("Invalid image", objectError.message)
        assertEquals(1, server.requestCount)

        val stringError = repository.searchByImage(byteArrayOf(1)).exceptionOrNull()
        assertTrue(stringError is ApiException.Server)
        assertEquals("Upstream unavailable", stringError?.message)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `polling gives up after MAX_POLL_ATTEMPTS`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(202)
                .setBody(jobStatus(state = "uploading")),
        )
        repeat(ImageSearchRepositoryImpl.MAX_POLL_ATTEMPTS) {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(jobStatus(state = "running")),
            )
        }

        val error = repository.searchByImage(byteArrayOf(1)).exceptionOrNull()

        assertTrue(error is ApiException.Server)
        assertEquals(504, (error as ApiException.Server).code)
        assertEquals(
            1 + ImageSearchRepositoryImpl.MAX_POLL_ATTEMPTS,
            server.requestCount,
        )
    }

    @Test
    fun `unknown job state fails without polling`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(jobStatus(state = "mystery")),
        )

        val error = repository.searchByImage(byteArrayOf(1)).exceptionOrNull()

        assertTrue(error is ApiException.Serialization)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `empty image bytes fail before any network request`() = runTest {
        val error = repository.searchByImage(ByteArray(0)).exceptionOrNull()

        assertTrue(error is ApiException.BadRequest)
        assertEquals(0, server.requestCount)
    }

    private fun jobStatus(state: String): String =
        """
        {
          "job_id": "ignored-by-app",
          "state": "$state",
          "queue_position": 0,
          "active_count": 1,
          "active_limit": 50,
          "result_id": null
        }
        """.trimIndent()

    private fun multipartValue(body: String, name: String): String? {
        val marker = "name=\"$name\""
        val markerIndex = body.indexOf(marker)
        if (markerIndex < 0) return null
        val valueStart = body.indexOf("\r\n\r\n", markerIndex)
            .takeIf { it >= 0 }
            ?.plus(4)
            ?: return null
        val valueEnd = body.indexOf("\r\n", valueStart).takeIf { it >= 0 } ?: return null
        return body.substring(valueStart, valueEnd)
    }

    private companion object {
        val RESULT_PAYLOAD = """
            {
              "result_id": "inline-result",
              "status": "ok",
              "partial": false,
              "results": [
                {
                  "score": 79.4,
                  "path_segments": [
                    {
                      "source_key": "nhentai",
                      "external_id": "485679",
                      "page_no": 4,
                      "thumbnail_url": "https://img.example.invalid/nh/485679/page-4.webp",
                      "metadata_status": "found",
                      "metadata": {
                        "source": {
                          "id": "485679",
                          "key": "nhentai",
                          "name": "nhentai",
                          "url": "https://nhentai.net/g/485679"
                        },
                        "title": {
                          "primary": "[Inamoto Ineko] Gikon Kyuujitsu Gentei, Otona no Koi Hajimemasu 1 [Chinese] [AI Translated]",
                          "japanese_or_alias": "[稲本いねこ] 偽婚 休日限定、オトナの恋はじめます（分冊版）1"
                        },
                        "facts": {
                          "category": "manga",
                          "language": "chinese",
                          "page_count": 26
                        }
                      }
                    }
                  ]
                },
                {
                  "score": 62.0,
                  "path_segments": [
                    {
                      "source_key": "nhentai",
                      "external_id": "485679",
                      "thumbnail_url": "https://img.example.invalid/nh/485679/page-99.webp",
                      "metadata": {
                        "title": { "primary": "Duplicate lower score" }
                      }
                    }
                  ]
                },
                {
                  "score": 55.5,
                  "path_segments": [
                    {
                      "source_key": "pixiv",
                      "external_id": "999",
                      "thumbnail_url": "https://img.example.invalid/pixiv/999.webp",
                      "metadata": {
                        "source": { "key": "pixiv", "id": "999" }
                      }
                    }
                  ]
                },
                {
                  "score": 35.0,
                  "path_segments": [
                    {
                      "source_key": "nhentai",
                      "external_id": "705842",
                      "thumbnail_url": "https://img.example.invalid/nh/705842/page-4.webp",
                      "metadata": {
                        "title": { "japanese_or_alias": "Alias title only" },
                        "facts": { "language": "japanese" }
                      }
                    }
                  ]
                },
                {
                  "score": 30.0,
                  "path_segments": [
                    {
                      "metadata": {
                        "source": { "key": "nhentai", "id": "777" }
                      }
                    },
                    {
                      "source_key": "ehentai",
                      "external_id": "888"
                    }
                  ]
                },
                {
                  "score": 20.0,
                  "path_segments": [
                    {
                      "source_key": "nhentai",
                      "external_id": "999999"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
    }
}
