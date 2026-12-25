package com.example.nhentai.ui.feature.reader

import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import okio.Buffer

private const val MAX_PAGE_BYTES = 64L * 1024 * 1024
private const val MAX_ENTRIES = 20_000
private val imageExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "avif", "heic", "heif")

internal enum class ArchiveFailure { ACCESS, INVALID, ENCRYPTED, EMPTY, TOO_MANY, STREAM_LIMIT, CACHE }
internal class ArchiveReadException(val reason: ArchiveFailure) : IOException(reason.name)

private data class ArchivePageInfo(val ordinal: Int, val name: String, val size: Long)

internal fun isImagePath(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in imageExtensions &&
        name.split('/', '\\').none { it == "__MACOSX" || (it.startsWith('.') && it != ".") }

/**
 * One cursor per reading session. Coil may request pages concurrently or out of order.
 * Only the encoded page leaves the lock, never a pointer into the mapping. Closing waits
 * for a running native call before its owner can unmap or close the descriptor.
 */
internal class ComicArchive(private val open: (Long) -> Unit) : Closeable {
    private var handle = 0L
    private var nextOrdinal = 0
    private var closed = false
    private val scratch = ByteBuffer.allocateDirect(64 * 1024)
    private val session = UUID.randomUUID()

    private fun reset() {
        if (handle != 0L) {
            val old = handle
            handle = 0
            Archive.readFree(old)
        }
        nextOrdinal = 0
    }

    private fun start() {
        if (closed) throw IOException("Archive closed")
        handle = Archive.readNew()
        Archive.setCharset(handle, "UTF-8".encodeToByteArray())
        Archive.readSupportFormatZipSeekable(handle)
        // Ignore Finder sidecars rather than inflating them when indexing.
        Archive.readSetFormatOption(handle, "zip".encodeToByteArray(), "mac-ext".encodeToByteArray(), null)
        open(handle)
    }

    suspend fun index(): List<Page> {
        val context = currentCoroutineContext()
        val entries = synchronized(this) {
            try {
                reset()
                start()
                scan(context)
            } finally {
                reset()
            }
        }
        return entries.sortedWith { a, b -> comparePaths(a.name, b.name) }.map { Page(it.ordinal, it.size) }
    }

    private fun scan(context: CoroutineContext): List<ArchivePageInfo> {
        val entries = mutableListOf<ArchivePageInfo>()
        var ordinal = 0
        var encrypted = false
        while (true) {
            context.ensureActive()
            val entry = Archive.readNextHeader(handle)
            if (entry == 0L) break
            val index = ordinal++
            if (ordinal > MAX_ENTRIES) throw ArchiveReadException(ArchiveFailure.TOO_MANY)
            if (ArchiveEntry.filetype(entry) != ArchiveEntry.AE_IFREG) continue
            val name = ArchiveEntry.pathname(entry)?.decodeToString() ?: continue
            if (!isImagePath(name)) continue
            if (ArchiveEntry.isEncrypted(entry)) {
                encrypted = true
                continue
            }
            val size = ArchiveEntry.size(entry)
            if (size > 0) entries += ArchivePageInfo(index, name, size)
        }
        if (entries.isEmpty()) {
            throw ArchiveReadException(if (encrypted) ArchiveFailure.ENCRYPTED else ArchiveFailure.EMPTY)
        }
        return entries
    }

    inner class Page(private val ordinal: Int, private val size: Long) {
        val cacheKey = "archive:$session:$ordinal"

        suspend fun read(): Buffer {
            val context = currentCoroutineContext()
            return readPage(ordinal, size, context)
        }
    }

    @Synchronized
    private fun readPage(ordinal: Int, size: Long, context: CoroutineContext): Buffer {
        context.ensureActive()
        if (size > MAX_PAGE_BYTES) throw IOException("Page exceeds size limit")
        try {
            // Reuse the cursor for forward reading. Skip other entries without inflating them.
            if (nextOrdinal > ordinal) reset()
            if (handle == 0L) start()
            while (nextOrdinal <= ordinal) {
                context.ensureActive()
                if (Archive.readNextHeader(handle) == 0L) throw IOException("Missing page")
                nextOrdinal++
            }
            val page = Buffer()
            while (true) {
                context.ensureActive()
                scratch.clear()
                Archive.readData(handle, scratch)
                if (scratch.position() == 0) break
                if (page.size + scratch.position() > size) throw IOException("Page exceeds declared size")
                scratch.flip()
                page.write(scratch)
            }
            if (page.size != size) throw IOException("Truncated page")
            return page
        } catch (failure: Exception) {
            reset()
            throw failure
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        reset()
    }
}

// Compare decimal runs by length then value, including numbers too large for Long.
internal fun comparePaths(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        if (a[i] in '0'..'9' && b[j] in '0'..'9') {
            val startA = i
            val startB = j
            while (i < a.length && a[i] in '0'..'9') i++
            while (j < b.length && b[j] in '0'..'9') j++
            val left = a.substring(startA, i).trimStart('0')
            val right = b.substring(startB, j).trimStart('0')
            if (left.length != right.length) return left.length.compareTo(right.length)
            if (left != right) return left.compareTo(right)
        } else {
            val order = a[i++].lowercaseChar().compareTo(b[j++].lowercaseChar())
            if (order != 0) return order
        }
    }
    return (a.length - i).compareTo(b.length - j).takeIf { it != 0 } ?: a.compareTo(b)
}
