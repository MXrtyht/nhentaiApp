package com.example.nhentai.ui.feature.reader

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PositionedZipTest {
    private val stored = ByteArray(150_000) { (it * 7).toByte() }
    private val deflated = ByteArray(350_000) { (it * 11).toByte() }

    private fun fixture(comment: String = ""): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.setComment(comment)
            zip.putNextEntry(ZipEntry("10.png").apply {
                method = ZipEntry.STORED
                size = stored.size.toLong()
                crc = CRC32().apply { update(stored) }.value
            })
            zip.write(stored)
            zip.closeEntry()
            for (name in listOf("2.jpg", "__MACOSX/thumb.jpg", ".hidden.png", "readme.txt")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(deflated)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun ByteArray.reader(chunk: Int = Int.MAX_VALUE) = PositionedZip(size.toLong()) { dst, pos ->
        val n = minOf(dst.remaining(), chunk, size - pos.toInt())
        dst.put(this, pos.toInt(), n)
        n
    }

    @Test
    fun persistentThumbnailKeysAgreeAcrossReadersAndInvalidateOnReplacement() {
        val data = fixture()
        val direct = ComicArchive(data.reader().entries(), "archiveA").pages.first()
        val file = File.createTempFile("cache", ".cbz")
        try {
            file.writeBytes(data)
            java.util.zip.ZipFile(file).use {
                val reopened = ComicArchive(it, "archiveA").pages.first()
                assertEquals(direct.thumbnailKey, reopened.thumbnailKey)
                assertNotEquals(direct.cacheKey, reopened.cacheKey)
                assertNotEquals(direct.thumbnailKey, ComicArchive(it, "archiveB").pages.first().thumbnailKey)
            }
        } finally {
            file.delete()
        }
        deflated[0] = 42
        val changed = ComicArchive(fixture().reader().entries(), "archiveA").pages.first()
        assertNotEquals(direct.thumbnailKey, changed.thumbnailKey)
    }

    @Test
    fun handlesShortReadsLongCommentsAndIndependentStreams() {
        val archive = ComicArchive(fixture("x".repeat(65535)).reader(37).entries())
        assertEquals(2, archive.pages.size)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val reads = (0 until 12).map { i ->
                pool.submit<ByteArray> { archive.pages[i % 2].open().use { it.readBytes() } }
            }
            reads.forEachIndexed { i, f -> assertArrayEquals(if (i % 2 == 0) deflated else stored, f.get()) }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun channelProbeAndImageReadsPreserveStreamPosition() {
        val file = File.createTempFile("positioned", ".cbz")
        try {
            ArchiveSource { _, _, _, _ -> throw IOException("Pipe") }.use {
                assertNull(it.positionedZip(0))
                assertNull(it.positionedZip(100))
            }
            file.writeBytes(fixture())
            file.inputStream().use { input ->
                input.channel.position(17)
                ArchiveSource { buffer, offset, bytes, pos ->
                    input.channel.read(ByteBuffer.wrap(buffer, offset, bytes), pos)
                }.use { source ->
                    val archive = ComicArchive(requireNotNull(source.positionedZip(file.length())).entries())
                    assertArrayEquals(deflated, archive.pages.first().open().use { it.readBytes() })
                }
                assertEquals(17L, input.channel.position())
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun interruptedThumbnailDoesNotInvalidateOtherStreamsOrLaterPageReads() {
        val data = fixture()
        var interruptNext = false
        val source = ArchiveSource { buffer, offset, bytes, pos ->
            if (interruptNext) {
                interruptNext = false
                throw InterruptedIOException()
            }
            val n = minOf(bytes, 173)
            data.copyInto(buffer, offset, pos.toInt(), pos.toInt() + n)
            n
        }
        val archive = ComicArchive(requireNotNull(source.positionedZip(data.size.toLong())).entries())
        source.use {
            archive.pages.last().open().use { fullPage ->
                archive.pages.first().open().use { thumbnail ->
                    assertEquals(deflated[0].toInt(), thumbnail.read())
                    interruptNext = true
                    assertThrows(InterruptedIOException::class.java) { thumbnail.readBytes() }
                }
                assertArrayEquals(stored, fullPage.readBytes())
            }
            assertArrayEquals(deflated, archive.pages.first().open().use { it.readBytes() })
        }
        assertThrows(IOException::class.java) { archive.pages.first().open() }
    }

    @Test
    fun rejectsCorruptionAndOversizedIndexBeforeReadingPages() {
        val original = fixture()
        val end = original.size - 22
        val directory = ByteBuffer.wrap(original).order(LITTLE_ENDIAN).getInt(end + 16)
        fun rejects(change: (ByteBuffer) -> Unit) {
            val bytes = original.copyOf()
            change(ByteBuffer.wrap(bytes).order(LITTLE_ENDIAN))
            assertThrows(IOException::class.java) { ComicArchive(bytes.reader().entries()) }
        }
        rejects { it.putInt(end + 16, -2) }
        rejects { it.putShort(end + 8, 20001).putShort(end + 10, 20001) }
        rejects { it.putShort(directory + 8, 1) }
        rejects { it.putInt(directory + 42, -1) }
        rejects { it.putShort(directory + 28, 30000) }
        rejects { it.putInt(end, 0) }
        original[0] = 0
        val archive = ComicArchive(original.reader().entries())
        assertThrows(IOException::class.java) { archive.pages.last().open() }
    }

    @Test
    fun cancelsDuringIndexing() {
        var entries = 0
        assertThrows(CancellationException::class.java) {
            ComicArchive(fixture().reader().entries {
                if (++entries == 2) throw CancellationException()
            })
        }
        assertEquals(2, entries)
    }

    @Test
    fun appliesPageLimitsEvenWhenTheDirectoryUnderstatesDeflatedSize() {
        val data = fixture()
        val buf = ByteBuffer.wrap(data).order(LITTLE_ENDIAN)
        val first = buf.getInt(data.size - 6)
        val second = first + 46 + "10.png".length
        assertEquals(0x02014b50, buf.getInt(second))
        buf.putInt(second + 24, 3)
        val short = ComicArchive(data.reader().entries()).pages.first()
        assertThrows(IOException::class.java) { short.open().use { it.readBytes() } }
        buf.putInt(second + 24, 65 * 1024 * 1024)
        val oversized = ComicArchive(data.reader().entries()).pages.first()
        assertThrows(IOException::class.java) { oversized.open() }
    }

    @Test
    fun zip64AndUnsignedOffsetsDoNotReadTheGap() {
        // Expose a small stored entry and a directory after a virtual multi-GB gap.
        for (offset in listOf(2_609_013_875L, 5_000_000_000L)) {
            val wide = offset > 0xffff_ffffL
            val name = "page.png".toByteArray()
            val crc = CRC32().apply { update(stored) }.value.toInt()
            val buf = ByteBuffer.allocate(stored.size + 512).order(LITTLE_ENDIAN)
            buf.putInt(0x04034b50).putShort(45).putLong(0).putInt(crc)
            buf.putInt(stored.size).putInt(stored.size).putShort(name.size.toShort()).putShort(0)
            buf.put(name).put(stored)
            val start = offset + buf.position()
            buf.putInt(0x02014b50).putShort(45).putShort(45).putLong(0).putInt(crc)
            buf.putInt(stored.size).putInt(stored.size).putShort(name.size.toShort())
            buf.putShort(if (wide) 12 else 0).putShort(0).putLong(0)
            buf.putInt(if (wide) -1 else offset.toInt()).put(name)
            if (wide) buf.putShort(1).putShort(8).putLong(offset)
            val end = offset + buf.position()
            if (wide) {
                buf.putInt(0x06064b50).putLong(44).putShort(45).putShort(45).putLong(0)
                buf.putLong(1).putLong(1).putLong(end - start).putLong(start)
                buf.putInt(0x07064b50).putInt(0).putLong(end).putInt(1)
            }
            buf.putInt(0x06054b50).putInt(0).putShort(1).putShort(1)
            buf.putInt((end - start).toInt()).putInt(if (wide) -1 else start.toInt()).putShort(0)
            var read = 0
            val source = PositionedZip(offset + buf.position()) { dst, pos ->
                assertTrue(pos >= offset)
                val n = dst.remaining()
                dst.put(buf.array(), (pos - offset).toInt(), n)
                read += n
                n
            }
            val page = ComicArchive(source.entries()).pages.single()
            assertTrue(read < 70_000)
            assertArrayEquals(stored, page.open().use { it.readBytes() })
        }
    }
}
