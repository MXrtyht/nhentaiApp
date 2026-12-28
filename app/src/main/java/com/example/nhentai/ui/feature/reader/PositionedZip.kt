package com.example.nhentai.ui.feature.reader

import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.concurrent.locks.ReentrantReadWriteLock
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipException
import kotlin.concurrent.read
import kotlin.concurrent.write

private const val U32_MAX = 0xffff_ffffL
private const val EOCD_BYTES = 22
private const val CENTRAL_HEADER_BYTES = 46
private const val LOCAL_HEADER_BYTES = 30

private fun valid(condition: Boolean) {
    if (!condition) throw ZipException("Invalid or unsupported ZIP structure")
}

private fun ByteBuffer.u16(at: Int) = getShort(at).toInt() and 0xffff
private fun ByteBuffer.u32(at: Int) = getInt(at).toLong() and U32_MAX

/** Keep the grant alive through in-flight reads and reject late requests after disposal. */
internal class ArchiveSource(
    private val pread: (ByteArray, Int, Int, Long) -> Int,
) : Closeable {
    private val lock = ReentrantReadWriteLock()
    private var closed = false

    private fun readAt(dst: ByteBuffer, position: Long): Int = lock.read {
        if (closed) throw IOException("Archive closed")
        val n = pread(dst.array(), dst.arrayOffset() + dst.position(), dst.remaining(), position)
        if (n > 0) dst.position(dst.position() + n)
        n
    }

    // Leave the stream cursor untouched so a failed probe can fall back to copying.
    fun positionedZip(length: Long): PositionedZip? = try {
        if (length > 0 && readAt(ByteBuffer.allocate(1), length - 1) == 1) {
            PositionedZip(length, ::readAt)
        } else null
    } catch (_: IOException) {
        null
    }

    override fun close() = lock.write { closed = true }
}

/** Read-only Store/Deflate ZIP and ZIP64 reader over the provider's existing grant. */
internal class PositionedZip(
    private val length: Long,
    private val readAt: (ByteBuffer, Long) -> Int,
) {
    private fun block(offset: Long, count: Int): ByteBuffer {
        valid(offset >= 0 && count >= 0 && offset <= length - count)
        val data = ByteBuffer.allocate(count).order(LITTLE_ENDIAN)
        while (data.hasRemaining()) {
            if (readAt(data, offset + data.position()) <= 0) throw EOFException()
        }
        data.rewind()
        return data
    }

    private data class Directory(val start: Long, val bytes: Long, val count: Long)

    private fun directory(): Directory {
        val size = minOf(length, EOCD_BYTES + 65535L).toInt()
        val tail = block(length - size, size)
        val at = (size - EOCD_BYTES downTo 0).firstOrNull {
            tail.getInt(it) == 0x06054b50 && it + EOCD_BYTES + tail.u16(it + 20) == size
        } ?: throw ZipException("Missing ZIP directory")
        valid(tail.getInt(at + 4) == 0 && tail.u16(at + 8) == tail.u16(at + 10))
        val end = length - size + at
        val locator = if (end >= 20) block(end - 20, 20) else null
        val dir = if (locator != null && locator.getInt(0) == 0x07064b50) {
            valid(locator.getInt(4) == 0 && locator.getInt(16) == 1)
            val offset = locator.getLong(8)
            valid(offset >= 0 && offset <= end - 20 - 56)
            val wide = block(offset, 56)
            valid(wide.getInt(0) == 0x06064b50 && wide.getLong(4) == end - 20 - offset - 12)
            valid(wide.getLong(16) == 0L && wide.getLong(24) == wide.getLong(32))
            Directory(wide.getLong(48), wide.getLong(40), wide.getLong(32)).also {
                valid(it.start <= offset && it.bytes <= offset - it.start)
            }
        } else {
            Directory(tail.u32(at + 16), tail.u32(at + 12), tail.u16(at + 10).toLong())
        }
        valid(dir.count in 1L..MAX_ENTRIES.toLong())
        valid(dir.start in 0..end && dir.bytes in dir.count * CENTRAL_HEADER_BYTES..(end - dir.start))
        return dir
    }

    fun entries(checkActive: () -> Unit = {}): Sequence<ArchiveEntry> = sequence {
        val dir = directory()
        // Buffer only a window of the directory, even with long comments or extra fields.
        val input = DataInputStream(range(dir.start, dir.bytes).buffered(64 * 1024))
        val header = ByteArray(CENTRAL_HEADER_BYTES)
        val h = ByteBuffer.wrap(header).order(LITTLE_ENDIAN)
        var nameBytes = 0L
        repeat(dir.count.toInt()) {
            checkActive()
            input.readFully(header)
            valid(h.getInt(0) == 0x02014b50 && h.u16(8) and 1 == 0 && h.u16(34) == 0)
            val method = h.u16(10)
            var compressed = h.u32(20)
            var size = h.u32(24)
            var local = h.u32(42)
            nameBytes += h.u16(28)
            valid(nameBytes <= 16L * 1024 * 1024)
            val name = ByteArray(h.u16(28)).also { input.readFully(it) }.toString(Charsets.UTF_8)
            valid('\u0000' !in name)
            val extraSize = h.u16(30)
            if (size == U32_MAX || compressed == U32_MAX || local == U32_MAX) {
                val extra = ByteBuffer.wrap(ByteArray(extraSize).also { input.readFully(it) }).order(LITTLE_ENDIAN)
                var at = 0
                while (at + 4 <= extraSize && extra.u16(at) != 1) at += 4 + extra.u16(at + 2)
                valid(at + 4 <= extraSize)
                val limit = at + 4 + extra.u16(at + 2)
                valid(limit <= extraSize)
                at += 4
                fun wide(): Long {
                    valid(at + 8 <= limit)
                    val value = extra.getLong(at)
                    at += 8
                    return value
                }
                // ZIP64 values are present only for the saturated fields, in this order.
                if (size == U32_MAX) size = wide()
                if (compressed == U32_MAX) compressed = wide()
                if (local == U32_MAX) local = wide()
            } else input.skipFully(extraSize)
            input.skipFully(h.u16(32))
            valid(local in 0..(dir.start - LOCAL_HEADER_BYTES) && size >= 0 && compressed >= 0)
            valid(compressed <= dir.start - local - LOCAL_HEADER_BYTES)
            if (method == 0 || method == 8) {
                valid(method != 0 || size == compressed)
                yield(ArchiveEntry(name, size, h.u32(16)) { page(local, compressed, method, dir.start) })
            }
        }
    }

    private fun page(local: Long, compressed: Long, method: Int, end: Long): InputStream {
        val h = block(local, LOCAL_HEADER_BYTES)
        valid(h.getInt(0) == 0x04034b50 && h.u16(6) and 1 == 0 && h.u16(8) == method)
        val start = local + LOCAL_HEADER_BYTES + h.u16(26) + h.u16(28)
        valid(start >= local && compressed <= end - start)
        val raw = range(start, compressed)
        if (method == 0) return raw
        val decoder = Inflater(true)
        return object : InflaterInputStream(raw, decoder, 32 * 1024) {
            override fun close() {
                try { super.close() } finally { decoder.end() }
            }
        }
    }

    private fun range(start: Long, bytes: Long) = object : InputStream() {
        private var cursor = start
        private val end = start + bytes
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one) < 0) -1 else one[0].toInt() and 0xff
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (cursor == end) return -1
            val buffer = ByteBuffer.wrap(b, off, minOf(len.toLong(), end - cursor).toInt())
            val count = readAt(buffer, cursor)
            if (count <= 0) throw EOFException()
            cursor += count
            return count
        }
    }
}

private fun InputStream.skipFully(count: Int) {
    var remaining = count.toLong()
    while (remaining > 0) {
        val skipped = skip(remaining)
        if (skipped <= 0) throw EOFException()
        remaining -= skipped
    }
}
