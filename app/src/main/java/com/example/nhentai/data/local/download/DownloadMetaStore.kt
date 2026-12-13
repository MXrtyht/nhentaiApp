package com.example.nhentai.data.local.download

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reads and writes `.meta.json`.
 *
 * Writes go through a temporary file and a rename, because the rename is the only
 * step the filesystem guarantees to be atomic. Writing in place would leave a
 * half-serialised file behind if the process died midway -- and a truncated file
 * that still parses is worse than no file, since it would claim a download is
 * complete when its pages are not there.
 */
@Singleton
class DownloadMetaStore @Inject constructor(
    private val paths: DownloadPaths,
    private val json: Json,
) {

    /** Metadata for [galleryId], or null when absent or unreadable. */
    suspend fun read(galleryId: Long): DownloadMeta? = withContext(Dispatchers.IO) {
        val file = paths.metaFile(galleryId)
        if (!file.exists()) return@withContext null

        runCatching { json.decodeFromString<DownloadMeta>(file.readText()) }
            .onFailure { Log.w(TAG, "unreadable meta for $galleryId", it) }
            .getOrNull()
    }

    /**
     * Writes [meta] atomically.
     *
     * The temporary file is written first and then renamed over the target. On the
     * same filesystem this is a single directory-entry change, so a reader either
     * sees the old file or the new one -- never a partial write.
     */
    suspend fun write(meta: DownloadMeta): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = paths.galleryDir(meta.galleryId)
            if (!dir.exists() && !dir.mkdirs()) {
                error("could not create ${dir.absolutePath}")
            }

            val temp = paths.metaTempFile(meta.galleryId)
            temp.writeText(json.encodeToString(meta))

            val target = paths.metaFile(meta.galleryId)
            if (!temp.renameTo(target)) {
                // Some filesystems refuse to rename onto an existing file; remove
                // first so the replace still happens in one step.
                target.delete()
                if (!temp.renameTo(target)) error("could not replace ${target.absolutePath}")
            }
        }.onFailure { Log.w(TAG, "could not write meta for ${meta.galleryId}", it) }
    }

    /**
     * [read] without the coroutine hop, for use inside a [Dispatchers.IO] block.
     *
     * Callers that already walk the folder tree per gallery use this so the reads
     * do not bounce dispatchers once per entry.
     */
    internal fun readBlocking(galleryId: Long): DownloadMeta? {
        val file = paths.metaFile(galleryId)
        if (!file.exists()) return null
        return runCatching { json.decodeFromString<DownloadMeta>(file.readText()) }
            .getOrNull()
    }

    /**
     * Same as [readBlocking] under a name that says "no suspension".
     *
     * Callers inside a `Dispatchers.IO` block use this so the absence of a
     * coroutine hop is visible at the call site rather than implied.
     */
    internal fun readNow(galleryId: Long): DownloadMeta? = readBlocking(galleryId)

    private companion object {
        const val TAG = "DownloadMetaStore"
    }
}

/**
 * Total bytes occupied by downloaded galleries, blocking variant for callers
 * already on a worker/background thread (e.g. [totalDownloadedBytes] or [com.example.nhentai.data.storage.StorageQuota.measure]).
 */
fun DownloadPaths.totalDownloadedBytesBlocking(): Long {
    val root = root
    if (!root.exists()) return 0L

    return root.walkTopDown()
        // Skip half-written files (.tmp metadata / .part page): transient and not
        // part of any gallery's size.
        .filter { it.isFile && !isTransientFile(it) }
        .sumOf { it.length() }
}

/**
 * Total bytes occupied by downloaded galleries.
 *
 * Walks the tree, so it belongs on a background dispatcher. Fifty galleries of two
 * hundred pages each is ten thousand files, and a `length()` per file on the main
 * thread takes hundreds of milliseconds.
 */
suspend fun DownloadPaths.totalDownloadedBytes(): Long = withContext(Dispatchers.IO) {
    totalDownloadedBytesBlocking()
}

/** Deletes one gallery's folder, pages and metadata together. */
suspend fun DownloadPaths.deleteGallery(galleryId: Long): Boolean = withContext(Dispatchers.IO) {
    val dir: File = galleryDir(galleryId)
    if (dir.exists()) dir.deleteRecursively() else true
}
