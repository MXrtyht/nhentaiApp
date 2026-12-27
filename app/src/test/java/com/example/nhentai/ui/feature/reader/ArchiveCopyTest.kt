package com.example.nhentai.ui.feature.reader

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ArchiveCopyTest {
    @Test
    fun acceptsLargeUnknownLengthStream() {
        val length = 2609192633L
        var remaining = length
        var written = 0L
        val input = object : InputStream() {
            override fun read(): Int = error("Expected buffered read")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining == 0L) return -1
                val count = minOf(len.toLong(), remaining).toInt()
                remaining -= count
                return count
            }
        }
        val output = object : OutputStream() {
            override fun write(b: Int) = error("Expected buffered write")
            override fun write(b: ByteArray, off: Int, len: Int) {
                written += len
            }
        }
        copyArchive(input, output, { 4L * 1024 * 1024 * 1024 - written }) {}
        assertEquals(length, written)
    }

    @Test
    fun cancellationStopsCopyingBeforeTheNextBuffer() {
        val output = ByteArrayOutputStream()
        assertThrows(CancellationException::class.java) {
            copyArchive(ByteArrayInputStream(ByteArray(128 * 1024)), output, { Long.MAX_VALUE }) {
                if (output.size() > 0) throw CancellationException()
            }
        }
        assertEquals(64 * 1024, output.size())
    }

    @Test(expected = ArchiveCacheFull::class)
    fun avoidsFillingDevice() {
        copyArchive(ByteArrayInputStream(byteArrayOf(1)), ByteArrayOutputStream(), { 0L }) {}
    }
}
