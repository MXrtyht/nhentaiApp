package com.example.nhentai.ui.feature.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import coil3.BitmapImage
import coil3.Image
import coil3.SingletonImageLoader
import coil3.asImage
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.size.Scale
import com.example.nhentai.data.storage.ArchiveThumbnailCache
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext

internal const val SMALL_THUMB = 128
internal const val LARGE_THUMB = 320

internal fun thumbnailSize(width: Int) = if (width <= SMALL_THUMB) SMALL_THUMB else LARGE_THUMB

internal data class Thumbnail(val image: Image, val size: Int)

/** Only archive thumbnails go to our private store. Remote URLs retain Coil's HTTP caching. */
internal class ThumbnailLoader(private val context: Context, private val disk: ArchiveThumbnailCache?) {
    private val loader = SingletonImageLoader.get(context)
    private val memory = loader.memoryCache
    private data class Write(val key: String, val image: Bitmap, val ticket: Long)
    private val writes = Channel<Write>(8)

    private fun key(page: ReaderPage, size: Int): String {
        val source = page.source
        val base = if (source is ComicArchive.Page) source.thumbnailKey else page.thumbnailUrl ?: source
        return "overview:$size:$base"
    }

    fun cached(page: ReaderPage, size: Int): Thumbnail? {
        fun lookup(n: Int) = memory?.get(MemoryCache.Key(key(page, n)))?.let { Thumbnail(it.image, n) }
        return lookup(size) ?: lookup(if (size == SMALL_THUMB) LARGE_THUMB else SMALL_THUMB)
    }

    suspend fun load(page: ReaderPage, size: Int, publish: suspend (Thumbnail) -> Unit) {
        val archive = page.source as? ComicArchive.Page
        val id = key(page, size)
        val hit = cached(page, size)
        if (hit != null) {
            publish(hit)
            if (hit.size >= size) return
        }
        if (archive != null && disk != null) {
            disk.initialize()
            if (disk.enabled) {
                suspend fun read(n: Int): Boolean {
                    val name = key(page, n)
                    val bytes = disk.get(name) ?: return false
                    val image = withContext(Dispatchers.Default) {
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImage()
                    } ?: return false
                    memory?.set(MemoryCache.Key(name), MemoryCache.Value(image))
                    publish(Thumbnail(image, n))
                    return true
                }
                if (read(size)) return
                if (size == SMALL_THUMB && read(LARGE_THUMB)) return
                if (size == LARGE_THUMB && hit == null) read(SMALL_THUMB)
            }
        }
        val ticket = disk?.generation
        val request = ImageRequest.Builder(context)
            .data(page.thumbnailUrl ?: page.source)
            .size(size, size * 3 / 2)
            .scale(Scale.FIT)
            .precision(Precision.EXACT)
            .memoryCacheKey(id)
            .apply {
                if (archive != null) {
                    fetcherFactory(archiveFetcher)
                    allowHardware(false)
                }
            }.build()
        val result = loader.execute(request) as? SuccessResult ?: return
        publish(Thumbnail(result.image, size))
        val bitmap = (result.image as? BitmapImage)?.bitmap
        if (archive != null && bitmap != null && ticket != null && disk.enabled) {
            writes.send(Write(id, bitmap, ticket))
        }
    }

    // One background encoder, bounded backlog. Drawing a page never waits for its own disk write.
    suspend fun writePending() {
        val cache = disk ?: return
        withContext(Dispatchers.IO) {
            for (write in writes) {
                if (write.ticket != cache.generation || !cache.enabled || write.image.isRecycled) continue
                val out = ByteArrayOutputStream()
                @Suppress("DEPRECATION")
                if (write.image.compress(Bitmap.CompressFormat.WEBP, 78, out)) {
                    cache.put(write.key, out.toByteArray(), write.ticket)
                }
            }
        }
    }
}
