package com.example.nhentai.ui.feature.reader

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ComicArchiveTest {
    @Test
    fun readsStoredAndDeflatedPagesInNaturalPathOrder() {
        withZip(
            "chapter10/1.jpg", "chapter2/10.JPG", "chapter2/2.webp",
            "__MACOSX/cover.png", "chapter2/.thumb.jpg", "notes.txt", "chapter2/001.png",
        ) { zip ->
            val pages = ComicArchive(zip).pages
            assertEquals(4, pages.size)
            fun read(index: Int) = pages[index].open().bufferedReader().use { it.readText() }
            assertEquals("chapter10/1.jpg", read(3))
            assertEquals("chapter2/001.png", read(0))
            assertEquals("chapter2/2.webp", read(1))
            assertEquals("chapter2/10.JPG", read(2))
            assertEquals("chapter2/2.webp", read(1))
            assertNotEquals(pages[0].cacheKey, ComicArchive(zip).pages[0].cacheKey)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsArchivesWithoutImages() {
        withZip("readme.txt", "__MACOSX/._1.jpg") { ComicArchive(it) }
    }

    @Test(expected = IOException::class)
    fun enforcesActualStreamLimit() {
        LimitedStream(ByteArrayInputStream(ByteArray(9)), 8).use { it.readBytes() }
    }

    @Test
    fun acceptsExactLimit() {
        LimitedStream(ByteArrayInputStream(ByteArray(8)), 8).use {
            assertEquals(0, it.read())
            assertEquals(7, it.readBytes().size)
        }
    }

    private fun withZip(vararg names: String, test: (ZipFile) -> Unit) {
        val file = File.createTempFile("archive-test", ".cbz")
        try {
            ZipOutputStream(file.outputStream()).use { output ->
                names.forEachIndexed { index, name ->
                    val bytes = name.toByteArray()
                    val entry = ZipEntry(name)
                    if (index % 2 == 0) {
                        entry.method = ZipEntry.STORED
                        entry.size = bytes.size.toLong()
                        entry.crc = CRC32().apply { update(bytes) }.value
                    }
                    output.putNextEntry(entry)
                    output.write(bytes)
                    output.closeEntry()
                }
            }
            ZipFile(file).use(test)
        } finally {
            file.delete()
        }
    }
}
