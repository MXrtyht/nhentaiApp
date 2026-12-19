package com.example.nhentai.data.local.download

import android.content.Context
import com.example.nhentai.domain.model.GalleryPage
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale

class DownloadPathsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `root falls back to filesDir when external storage is unavailable`() {
        val internalFiles = tmp.newFolder("internal_files")
        val context = mockk<Context>(relaxed = true) {
            every { getExternalFilesDir(null) } returns null
            every { filesDir } returns internalFiles
        }

        val paths = DownloadPaths(context)
        assertEquals(File(internalFiles, "manga"), paths.root)
    }

    @Test
    fun `pageFileName uses ASCII digits even under Arabic default locale`() {
        val context = mockk<Context>(relaxed = true)
        val paths = DownloadPaths(context)
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            val page = testPage(number = 7, imageUrl = "https://cdn.example/1/7.JPG")
            assertEquals("007.jpg", paths.pageFileName(page))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun `pageFileName strips query and fragment and rejects host dots or non-alphanumeric extensions`() {
        val context = mockk<Context>(relaxed = true)
        val paths = DownloadPaths(context)

        assertEquals(
            "001.png",
            paths.pageFileName(testPage(1, "https://cdn.example/galleries/1/1.PNG?token=abc#frag")),
        )
        assertEquals(
            "002.webp",
            paths.pageFileName(testPage(2, "https://cdn.example/galleries/1/2")),
        )
        assertEquals(
            "003.webp",
            paths.pageFileName(testPage(3, "https://cdn.example/galleries/1/3.j_p")),
        )
        assertEquals(
            "004.webp",
            paths.pageFileName(testPage(4, "https://cdn.example/galleries/1/4.toolongext")),
        )
    }

    @Test
    fun `isTransientFile matches tmp, part, and bak suffixes only`() {
        val context = mockk<Context>(relaxed = true)
        val paths = DownloadPaths(context)

        assertTrue(paths.isTransientFile(File(".meta.json.tmp")))
        assertTrue(paths.isTransientFile(File(".meta.json.tmp.bak")))
        assertTrue(paths.isTransientFile(File("001.webp.part")))
        assertFalse(paths.isTransientFile(File(".meta.json")))
        assertFalse(paths.isTransientFile(File("001.webp")))
    }

    private fun testPage(number: Int, imageUrl: String): GalleryPage = GalleryPage(
        number = number,
        imageUrl = imageUrl,
        thumbnailUrl = imageUrl,
        width = 0,
        height = 0,
        thumbnailWidth = 0,
        thumbnailHeight = 0,
    )
}
