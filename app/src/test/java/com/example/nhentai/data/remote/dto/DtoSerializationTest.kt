package com.example.nhentai.data.remote.dto

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies the DTOs against payloads shaped exactly like the v2 API docs.
 *
 * These catch the classic failure mode of this kind of JSON: snake_case field
 * names silently dropped because a `@SerialName` was forgotten.
 */
class DtoSerializationTest {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
        isLenient = true
    }

    @Test
    fun `gallery list response maps every documented field`() {
        val raw = """
            {
              "result": [
                {
                  "id": 177013,
                  "media_id": "987654",
                  "english_title": "Sample Title",
                  "japanese_title": "サンプル",
                  "thumbnail": "galleries/987654/cover.jpg",
                  "thumbnail_width": 250,
                  "thumbnail_height": 350,
                  "num_pages": 42,
                  "num_favorites": 1234,
                  "tag_ids": [1, 2, 3],
                  "blacklisted": true
                }
              ],
              "num_pages": 7,
              "per_page": 25,
              "total": 168
            }
        """.trimIndent()

        val parsed = json.decodeFromString<PaginatedResponseDto<GalleryListItemDto>>(raw)

        assertEquals(7, parsed.numPages)
        assertEquals(25, parsed.perPage)
        assertEquals(168, parsed.total)
        assertEquals(1, parsed.result.size)

        val item = parsed.result.single()
        assertEquals(177013L, item.id)
        assertEquals("987654", item.mediaId)
        assertEquals("Sample Title", item.englishTitle)
        assertEquals("サンプル", item.japaneseTitle)
        assertEquals("galleries/987654/cover.jpg", item.thumbnail)
        assertEquals(250, item.thumbnailWidth)
        assertEquals(350, item.thumbnailHeight)
        assertEquals(42, item.numPages)
        assertEquals(1234, item.numFavorites)
        assertEquals(listOf(1L, 2L, 3L), item.tagIds)
        assertTrue(item.blacklisted)
    }

    @Test
    fun `optional fields default instead of failing`() {
        val raw = """
            {
              "id": 1,
              "media_id": "2",
              "english_title": "T",
              "thumbnail": "galleries/2/cover.jpg",
              "thumbnail_width": 10,
              "thumbnail_height": 20
            }
        """.trimIndent()

        val item = json.decodeFromString<GalleryListItemDto>(raw)

        assertNull(item.japaneseTitle)
        assertEquals(0, item.numPages)
        assertEquals(0, item.numFavorites)
        assertTrue(item.tagIds.isEmpty())
        assertEquals(false, item.blacklisted)
    }

    @Test
    fun `gallery detail maps nested page and cover objects`() {
        val raw = """
            {
              "id": 177013,
              "media_id": "987654",
              "title": { "english": "T", "japanese": null, "pretty": "T" },
              "cover": { "path": "galleries/987654/cover.jpg", "width": 350, "height": 500 },
              "thumbnail": { "path": "galleries/987654/thumb.jpg", "width": 250, "height": 350 },
              "scanlator": "Group X",
              "upload_date": 1600000000,
              "tags": [
                {
                  "id": 9,
                  "type": "language",
                  "name": "english",
                  "slug": "english",
                  "url": "/language/english/",
                  "count": 900000
                }
              ],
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
              "is_favorited": true,
              "comment_count": 3
            }
        """.trimIndent()

        val detail = json.decodeFromString<GalleryDetailDto>(raw)

        assertEquals("T", detail.title.pretty)
        assertEquals(350, detail.cover.width)
        assertEquals("galleries/987654/thumb.jpg", detail.thumbnail.path)
        assertEquals("Group X", detail.scanlator)
        assertEquals(1600000000L, detail.uploadDate)
        assertEquals("language", detail.tags.single().type)
        assertEquals(900000, detail.tags.single().count)
        assertEquals(1, detail.pages.size)

        val page = detail.pages.single()
        assertEquals("galleries/987654/1.jpg", page.path)
        assertEquals(1800, page.height)
        assertEquals(200, page.thumbnailWidth)

        assertEquals(true, detail.isFavorited)
        assertEquals(3, detail.commentCount)
        assertNull(detail.comments)
        assertNull(detail.related)
    }

    @Test
    fun `config exposes both CDN host lists`() {
        val raw = """
            {
              "image_servers": ["https://i1.nhentai.net", "https://i2.nhentai.net"],
              "thumb_servers": ["https://t1.nhentai.net"],
              "announcement": {
                "message": "Hello",
                "links": [{ "text": "more", "url": "https://example.com" }]
              }
            }
        """.trimIndent()

        val config = json.decodeFromString<ConfigDto>(raw)

        assertEquals(2, config.imageServers.size)
        assertEquals(listOf("https://t1.nhentai.net"), config.thumbServers)
        assertEquals("Hello", config.announcement?.message)
        assertEquals("more", config.announcement?.links?.single()?.text)
    }

    @Test
    fun `error body keeps its single error field`() {
        val parsed = json.decodeFromString<ErrorResponseDto>("""{"error":"Too many requests"}""")
        assertEquals("Too many requests", parsed.error)
    }

    @Test
    fun `favorite response tolerates a missing count`() {
        val parsed = json.decodeFromString<FavoriteResponseDto>("""{"favorited":true}""")
        assertTrue(parsed.favorited)
        assertNull(parsed.numFavorites)
    }

    @Test
    fun `auth dto toString redacts secrets`() {
        val tokenText = TokenResponseDto(
            accessToken = "super-secret-access",
            refreshToken = "super-secret-refresh",
            user = UserInfoDto(id = 1L, username = "alice"),
        ).toString()
        assertTrue(!tokenText.contains("super-secret-access"))
        assertTrue(!tokenText.contains("super-secret-refresh"))

        val loginText = LoginRequestDto(
            username = "alice",
            password = "my-password",
            powChallenge = "c",
            powNonce = "n",
            captchaResponse = "cap-token",
        ).toString()
        assertTrue(!loginText.contains("my-password"))
        assertTrue(!loginText.contains("cap-token"))
    }
}
