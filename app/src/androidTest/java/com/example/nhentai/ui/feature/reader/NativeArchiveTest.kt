package com.example.nhentai.ui.feature.reader

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeArchiveTest {
    @Test
    fun storedAndDeflatedPagesSurviveConcurrentSeeksAndClose() = runBlocking {
        withFile { file ->
            val names = listOf(
                "目录10/1.jpg", "目录2/10.JPG", "目录2/2.webp",
                "__MACOSX/cover.png", "目录2/.thumb.jpg", "notes.txt", "目录2/001.png",
            )
            file.writeBytes(zip(names))
            lateinit var old: ComicArchive.Page
            open(file) { archive ->
                val pages = archive.index()
                assertEquals(4, pages.size)
                old = pages.first()
                val order = listOf(3, 0, 1, 2, 1)
                val contents = order.map { async(Dispatchers.IO) { pages[it].read().readUtf8() } }.awaitAll()
                assertEquals(listOf(0, 6, 2, 1, 2).map { names[it] }, contents)
            }
            assertTrue(runCatching { old.read() }.exceptionOrNull() is IOException)
            open(file) { assertNotEquals(old.cacheKey, it.index().first().cacheKey) }
        }
    }

    @Test
    fun distinguishesMissingImagesFromInvalidInput() = runBlocking {
        withFile { file ->
            file.writeBytes(zip(listOf("notes.txt", "__MACOSX/._1.png")))
            val failure = runCatching { open(file) { it.index() } }.exceptionOrNull()
            assertEquals(ArchiveFailure.EMPTY, (failure as ArchiveReadException).reason)
        }
    }

    @Test
    fun readsPageBeyondSignedIntOffsetWithoutCopyingTheArchive() = runBlocking {
        withFile { file ->
            // A sparse prefix puts the local header and central directory above 2 GiB.
            // Append a ZIP64 end record even though these offsets still fit unsigned ZIP32.
            val offset = 2_606_000_000L
            val data = zip(listOf("01.png"))
            val bytes = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val end = data.size - 22
            val directory = bytes.getInt(end + 16)
            bytes.putInt(directory + 42, offset.toInt())
            bytes.putInt(end + 16, (offset + directory).toInt())
            val footer = ByteBuffer.allocate(76).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x06064b50).putLong(44).putShort(45).putShort(45)
                .putInt(0).putInt(0).putLong(1).putLong(1)
                .putLong((end - directory).toLong()).putLong(offset + directory)
                .putInt(0x07064b50).putInt(0).putLong(offset + end).putInt(1)
            RandomAccessFile(file, "rw").use {
                it.seek(offset)
                it.write(data, 0, end)
                it.write(footer.array())
                it.write(data, end, 22)
            }
            open(file) { assertEquals("01.png", it.index().single().read().readUtf8()) }
        }
    }

    private suspend fun open(file: File, block: suspend (ComicArchive) -> Unit) {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use {
            withSeekableArchive(it, block)
        }
    }

    private suspend fun withFile(block: suspend (File) -> Unit) {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val file = File.createTempFile("archive-test", ".cbz", cache)
        try {
            block(file)
        } finally {
            file.delete()
        }
    }

    private fun zip(names: List<String>): ByteArray {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { output ->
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
        return buffer.toByteArray()
    }
}
