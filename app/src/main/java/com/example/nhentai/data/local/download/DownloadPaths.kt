package com.example.nhentai.data.local.download

import android.content.Context
import com.example.nhentai.domain.model.GalleryPage
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where downloaded pages live on disk.
 *
 * # Why external private storage
 *
 * `getExternalFilesDir` rather than `filesDir`: a downloaded gallery runs to
 * hundreds of megabytes, which would fill internal storage quickly, while the
 * external private directory is visible to a file manager and is still removed
 * when the app is uninstalled. Neither needs a permission.
 *
 * # Why the gallery id is the directory name
 *
 * Titles change (the uploader edits them, a translation supersedes the original)
 * and contain characters a path cannot hold. The id is stable and unique.
 *
 * Layout:
 * ```
 * files/manga/{galleryId}/
 *   ├── 001.webp
 *   ├── 002.webp
 *   └── .meta.json
 * ```
 */
@Singleton
class DownloadPaths @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    /** Root of every downloaded gallery. */
    val root: File
        get() = File(context.getExternalFilesDir(null) ?: context.filesDir, ROOT_DIR_NAME)

    /** Directory holding one gallery's pages. */
    fun galleryDir(galleryId: Long): File = File(root, galleryId.toString())

    /** Where one page is written. */
    fun pageFile(galleryId: Long, page: GalleryPage): File =
        File(galleryDir(galleryId), pageFileName(page))

    /** Where the gallery's metadata lives. */
    fun metaFile(galleryId: Long): File = File(galleryDir(galleryId), META_FILE_NAME)

    /** The temporary file `metaFile` is written through; see [DownloadMetaStore.write]. */
    fun metaTempFile(galleryId: Long): File =
        File(galleryDir(galleryId), "$META_FILE_NAME$TEMP_SUFFIX")

    /**
     * True when [file] is an in-flight temporary or backup file (`.tmp`, `.bak`,
     * or `.part`) that must not be counted in disk totals.
     */
    fun isTransientFile(file: File): Boolean =
        file.name.endsWith(TEMP_SUFFIX) ||
            file.name.endsWith(PART_SUFFIX) ||
            file.name.endsWith(BACKUP_SUFFIX)

    /**
     * Name for one page: `001.webp`.
     *
     * Padded to three digits so lexicographic order matches page order -- `10` would
     * otherwise sort before `2`. Three digits covers every gallery the site serves.
     *
     * The extension comes from the URL rather than being fixed at `webp`: the CDN
     * also serves `jpg` and `png`, and a hard-coded extension would write files
     * whose contents Coil then refuses to decode from disk.
     */
    fun pageFileName(page: GalleryPage): String =
        String.format(Locale.ROOT, "%03d.%s", page.number, extensionOf(page))

    /**
     * Every page file present for [galleryId], keyed by page number.
     *
     * Read from the filesystem rather than from a database: the files are the
     * truth, and a database row surviving a deleted file is worse than no row.
     */
    fun existingPages(galleryId: Long): Map<Int, File> {
        val files = galleryDir(galleryId).listFiles() ?: return emptyMap()
        return files
            .asSequence()
            .filter { it.isFile && !it.name.startsWith(".") && !isTransientFile(it) }
            .mapNotNull { file ->
                val number = file.nameWithoutExtension.toIntOrNull() ?: return@mapNotNull null
                number to file
            }
            .toMap()
    }

    /**
     * The first page on disk, used as the gallery's cover.
     *
     * Preferred over the CDN cover because it is the only image guaranteed to be
     * there: a downloaded gallery has to be readable with no connection at all, and
     * a cover fetched from the network would leave a blank card offline. The lowest
     * page number is used rather than page file 001, since the first page may itself
     * have failed and still be missing.
     */
    fun coverFile(galleryId: Long): File? =
        existingPages(galleryId)
            .filterValues { it.length() > 0 }
            .minByOrNull { it.key }
            ?.value

    private fun extensionOf(page: GalleryPage): String {
        // Strip any query string before taking the extension: some CDN URLs carry
        // one, and `150.webp?token=x` would otherwise yield `webp?token=x`.
        val path = page.imageUrl.substringBefore('?').substringBefore('#')
        val fileName = path.substringAfterLast('/')
        val extension = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return extension.takeIf { it.isNotEmpty() && it.length <= MAX_EXTENSION_LENGTH && it.all { ch -> ch in 'a'..'z' || ch in '0'..'9' } }
            ?: MISSING_EXTENSION
    }

    private companion object {
        const val ROOT_DIR_NAME = "manga"
        const val META_FILE_NAME = ".meta.json"
        const val TEMP_SUFFIX = ".tmp"
        const val PART_SUFFIX = ".part"
        const val BACKUP_SUFFIX = ".bak"
        const val MISSING_EXTENSION = "webp"

        /** Guards against a URL ending in something that is not really an extension. */
        const val MAX_EXTENSION_LENGTH = 5
    }
}
