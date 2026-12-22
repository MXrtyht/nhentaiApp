package com.example.nhentai.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.util.Locale

class DomainModelsBoundaryTest {

    @Test
    fun `heightToWidthRatio falls back when height is non-positive`() {
        val gallery = Gallery(
            id = 1L,
            title = "Sample",
            japaneseTitle = null,
            thumbnailUrl = "",
            thumbnailWidth = 250,
            thumbnailHeight = 0,
            pageCount = 1,
            favoriteCount = 0,
            tagIds = emptyList(),
            isBlacklisted = false,
        )
        val page = GalleryPage(
            number = 1,
            imageUrl = "",
            thumbnailUrl = "",
            width = 1000,
            height = 0,
            thumbnailWidth = 200,
            thumbnailHeight = 0,
        )

        assertEquals(1.4f, gallery.heightToWidthRatio, 0.0001f)
        assertEquals(1.4f, page.heightToWidthRatio, 0.0001f)
    }

    @Test
    fun `download progress fraction clamps to 0f through 1f`() {
        val over = DownloadProgress(galleryId = 1L, title = "A", downloadedPages = 15, pageCount = 10)
        val under = DownloadProgress(galleryId = 1L, title = "A", downloadedPages = -2, pageCount = 10)

        assertEquals(1f, over.fraction, 0.0001f)
        assertEquals(0f, under.fraction, 0.0001f)
    }

    @Test
    fun `semver parse rejects leading negative and handles hyphen pre-release suffix`() {
        assertEquals(Semver.UNKNOWN, Semver.parse("-1.2.3"))
        assertEquals(Semver(1, 0, 0), Semver.parse("1.-2.3"))
        assertEquals(Semver(1, 2, 0), Semver.parse("1.2.-3"))
    }

    @Test
    fun `feed filter skips blank languageValue`() {
        val filter = FeedFilter(languageTagId = 12227L, languageValue = "   ")
        assertEquals("", filter.toSearchQuery())
    }

    @Test
    fun `language flag stays valid under Turkish locale`() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("tr-TR"))
        try {
            val flag = Language.HEBREW.flag
            assertNotNull(flag)
            assertEquals("\uD83C\uDDEE\uD83C\uDDF1", flag)
        } finally {
            Locale.setDefault(previous)
        }
    }
}
