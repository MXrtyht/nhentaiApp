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
            try {
                temp.writeText(json.encodeToString(meta))
                val target = paths.metaFile(meta.galleryId)
                replaceFileWithBackup(temp, target)
            } finally {
                if (temp.exists()) runCatching { temp.delete() }
            }
        }.onFailure { Log.w(TAG, "could not write meta for ${meta.galleryId}", it) }
    }

    /**
     * [read] without the coroutine hop, for use inside a [Dispatchers.IO] block.
     *
     * Callers that already walk the folder tree per gallery use this so the reads
     * do not bounce dispatchers once per entry.
     */
    internal fun readNow(galleryId: Long): DownloadMeta? {
        val file = paths.metaFile(galleryId)
        if (!file.exists()) return null
        return runCatching { json.decodeFromString<DownloadMeta>(file.readText()) }
            .getOrNull()
    }

    private companion object {
        const val TAG = "DownloadMetaStore"
    }
}

/**
 * Replaces [target] with [temp]. Tries a direct rename first; on filesystems
 * that refuse renaming over an existing file, moves [target] to a sibling
 * `.bak` file and restores it if moving [temp] into place fails.
 */
internal fun replaceFileWithBackup(
    temp: File,
    target: File,
    rename: (from: File, to: File) -> Boolean = { from, to -> from.renameTo(to) },
) {
    if (target.isDirectory) {
        error("cannot replace directory ${target.absolutePath}")
    }
    if (rename(temp, target)) return

    val backup = if (target.exists()) {
        File(target.parentFile, "${temp.name}.bak").also { bak ->
            if (bak.exists()) bak.delete()
            if (!rename(target, bak)) {
                error("could not move existing ${target.absolutePath} aside")
            }
        }
    } else {
        null
    }

    if (rename(temp, target)) {
        backup?.delete()
    } else {
        if (backup != null && !rename(backup, target)) {
            Log.w(
                "DownloadMetaStore",
                "could not restore backup ${backup.absolutePath} to ${target.absolutePath}",
            )
        }
        error("could not replace ${target.absolutePath}")
    }
}

/**
 * Computes total downloaded bytes and valid gallery count in a single pass.
 *
 * When [metaStore] is supplied, completed galleries (`completedAtEpochSeconds > 0`
 * and `totalBytes > 0`) trust their persisted `.meta.json` `totalBytes` plus the
 * metadata file's own length, skipping directory listing and per-page `stat()` calls.
 * Incomplete, orphaned, or non-gallery directories fall back to scanning their entries.
 */
fun DownloadPaths.diskUsageSummaryBlocking(metaStore: DownloadMetaStore? = null): Pair<Long, Int> {
    val root = root
    if (!root.exists()) return 0L to 0

    var bytes = 0L
    var galleryCount = 0

    root.listFiles().orEmpty().forEach { entry ->
        if (entry.isDirectory) {
            val galleryId = entry.name.toLongOrNull()
            if (galleryId != null && metaStore != null) {
                val meta = metaStore.readNow(galleryId)
                if (meta != null && meta.completedAtEpochSeconds > 0L && meta.totalBytes > 0L) {
                    val metaLen = metaFile(galleryId).takeIf { it.isFile }?.length() ?: 0L
                    bytes += meta.totalBytes + metaLen
                    if (meta.downloadedPages > 0) {
                        galleryCount++
                    }
                    return@forEach
                }
            }

            var hasNonEmptyPage = false
            entry.listFiles().orEmpty().forEach { file ->
                if (file.isFile && !isTransientFile(file)) {
                    val length = file.length()
                    bytes += length
                    if (galleryId != null &&
                        length > 0L &&
                        !file.name.startsWith(".") &&
                        file.nameWithoutExtension.toIntOrNull() != null
                    ) {
                        hasNonEmptyPage = true
                    }
                } else if (file.isDirectory) {
                    bytes += file.walkTopDown()
                        .filter { it.isFile && !isTransientFile(it) }
                        .sumOf { it.length() }
                }
            }
            if (hasNonEmptyPage) {
                galleryCount++
            }
        } else if (entry.isFile && !isTransientFile(entry)) {
            bytes += entry.length()
        }
    }

    return bytes to galleryCount
}

/**
 * Total bytes occupied by downloaded galleries, blocking variant for callers
 * already on a worker/background thread (e.g. [totalDownloadedBytes] or [com.example.nhentai.data.storage.StorageQuota.measure]).
 */
fun DownloadPaths.totalDownloadedBytesBlocking(metaStore: DownloadMetaStore? = null): Long =
    diskUsageSummaryBlocking(metaStore).first

/**
 * Total bytes occupied by downloaded galleries.
 *
 * Walks the tree on a background dispatcher, reusing `.meta.json` byte totals
 * for completed galleries when [metaStore] is provided.
 */
suspend fun DownloadPaths.totalDownloadedBytes(metaStore: DownloadMetaStore? = null): Long =
    withContext(Dispatchers.IO) {
        totalDownloadedBytesBlocking(metaStore)
    }

/** Deletes one gallery's folder, pages and metadata together. */
suspend fun DownloadPaths.deleteGallery(galleryId: Long): Boolean = withContext(Dispatchers.IO) {
    val dir: File = galleryDir(galleryId)
    if (dir.exists()) dir.deleteRecursively() else true
}
