package com.example.nhentai.ui.feature.reader

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipFile

private const val MAX_PAGE_BYTES = 64L * 1024 * 1024
internal const val MAX_ENTRIES = 20_000
private val imageExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "avif", "heic", "heif")

internal class ArchiveEntry(val name: String, val size: Long, val crc: Long, val open: () -> InputStream)

/** Both sources share page filtering, ordering, cache keys and decompression limits. */
internal class ComicArchive(entries: Sequence<ArchiveEntry>, identity: String? = null) {
    constructor(zip: ZipFile, identity: String? = null) : this(
        zip.also { require(it.size() <= MAX_ENTRIES) }.entries().asSequence().map { entry ->
            ArchiveEntry(entry.name, entry.size, entry.crc) { zip.getInputStream(entry) }
        }, identity,
    )

    private val session = UUID.randomUUID()
    val pages: List<Page> = entries
        .filter { entry ->
            entry.size > 0 &&
                entry.name.substringAfterLast('.', "").lowercase() in imageExtensions &&
                entry.name.split('/').none { it.startsWith('.') || it == "__MACOSX" }
        }
        .sortedWith { a, b -> comparePaths(a.name, b.name) }
        .mapIndexed { index, entry ->
            val thumbnail = "zip:${identity ?: session}:$index:${entry.crc}:${entry.size}"
            Page(entry, "archive:$session:$index", thumbnail)
        }
        .toList()
        .also { require(it.isNotEmpty()) }

    class Page(private val entry: ArchiveEntry, val cacheKey: String, val thumbnailKey: String) {
        fun open(): InputStream {
            if (entry.size > MAX_PAGE_BYTES) throw IOException("Page exceeds size limit")
            return LimitedStream(entry.open(), entry.size)
        }
    }
}

// Compare decimal runs by length then value, including numbers too large for Long.
private fun comparePaths(a: String, b: String): Int {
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

// A forged central directory can understate the actual decompressed length.
internal class LimitedStream(input: InputStream, private var remaining: Long) : FilterInputStream(input) {
    private fun count(bytes: Int): Int {
        if (bytes > 0) remaining -= bytes
        if (remaining < 0) throw IOException("Archive size limit exceeded")
        return bytes
    }

    override fun read(): Int = super.read().also { if (it >= 0) count(1) }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        count(super.read(buffer, offset, minOf(length.toLong(), remaining + 1).toInt()))
}
