package com.example.nhentai.data.remote

import com.example.nhentai.domain.model.CdnConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageUrlBuilderTest {

    private val config = CdnConfig(
        imageServers = listOf("https://i1.nhentai.net", "https://i2.nhentai.net"),
        thumbServers = listOf("https://t1.nhentai.net", "https://t2.nhentai.net"),
    )

    private val builder = ImageUrlBuilder(config)

    @Test
    fun `thumbnail is joined with a thumb host`() {
        val url = builder.thumbnailUrl("987654", "galleries/987654/cover.jpg")

        assertTrue(url.endsWith("/galleries/987654/cover.jpg"))
        assertTrue(url.startsWith("https://t"))
    }

    @Test
    fun `page image is joined with an image host`() {
        val url = builder.pageImageUrl("987654", "galleries/987654/1.jpg")

        assertTrue(url.endsWith("/galleries/987654/1.jpg"))
        assertTrue(url.startsWith("https://i"))
    }

    @Test
    fun `same gallery always resolves to the same host`() {
        val first = builder.pageImageUrl("987654", "galleries/987654/1.jpg")
        val second = builder.pageImageUrl("987654", "galleries/987654/2.jpg")

        assertEquals(first.substringBefore("/galleries"), second.substringBefore("/galleries"))
    }

    @Test
    fun `absolute urls are passed through untouched`() {
        val absolute = "https://example.com/a.jpg"
        assertEquals(absolute, builder.thumbnailUrl("1", absolute))
        assertEquals(absolute, builder.pageImageUrl("1", absolute))
    }

    @Test
    fun `leading slashes never produce a double slash`() {
        val url = builder.pageImageUrl("1", "/galleries/1/1.jpg")
        assertTrue(!url.contains("//galleries"))
    }

    @Test
    fun `cover path with a doubled extension is normalised`() {
        // The API currently returns `galleries/123/cover.webp.webp` for cover.path.
        val url = builder.coverUrl("123", "galleries/123/cover.webp.webp")

        assertTrue(
            "expected the duplicate extension to be collapsed, got $url",
            url.endsWith("/galleries/123/cover.webp"),
        )
    }

    @Test
    fun `dotted filenames are left untouched`() {
        val url = builder.coverUrl("123", "galleries/123/page.001.jpg")

        assertTrue(url.endsWith("/galleries/123/page.001.jpg"))
    }

    @Test
    fun `empty host list falls back instead of emitting a broken url`() {
        val fallbackBuilder = ImageUrlBuilder(CdnConfig(emptyList(), emptyList()))
        val url = fallbackBuilder.thumbnailUrl("1", "galleries/1/cover.jpg")

        assertTrue(url.startsWith("https://t1.nhentai.net/"))
    }

    @Test
    fun `normalises host trailing slashes, blank hosts, uppercase schemes, and query strings`() {
        val messyBuilder = ImageUrlBuilder(
            CdnConfig(
                imageServers = listOf("  ", "https://i9.nhentai.net/"),
                thumbServers = listOf("", "https://t9.nhentai.net///"),
            ),
        )

        assertEquals(
            "HTTPS://example.com/a.jpg",
            messyBuilder.thumbnailUrl("1", "  HTTPS://example.com/a.jpg  "),
        )
        assertEquals("", messyBuilder.thumbnailUrl("1", "   "))
        assertEquals(
            "https://t9.nhentai.net/galleries/123/cover.webp?v=2#frag",
            messyBuilder.coverUrl("123", "galleries/123/cover.webp.webp?v=2#frag"),
        )
        assertEquals(
            "https://i9.nhentai.net/galleries/123/1.webp",
            messyBuilder.pageImageUrl("123", "/galleries/123/1.webp"),
        )
    }
}
