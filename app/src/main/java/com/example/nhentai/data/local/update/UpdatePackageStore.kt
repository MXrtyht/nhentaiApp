package com.example.nhentai.data.local.update

import android.content.Context
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where a downloaded update APK lives, and how it is handed to the installer.
 *
 * # Why a dedicated directory
 *
 * The FileProvider declared for this app exposes exactly one path -- below -- so
 * what the installer can read is a single folder of short-lived files, not the
 * app's whole storage. Downloads and the image cache are siblings of it and are
 * not reachable through the same URI authority.
 *
 * # Why `getFilesDir` rather than the download tree
 *
 * The gallery downloads live in `getExternalFilesDir("manga")`, which runs to
 * gigabytes and is managed by the downloads feature. An installer package is the
 * opposite: a few megabytes, present for seconds, and never something the user
 * browses. Keeping it internal also means no storage permission is involved in
 * writing it.
 */
@Singleton
class UpdatePackageStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    /** Directory the provider exposes; see `res/xml/update_file_paths.xml`. */
    private val directory: File
        get() = File(context.filesDir, DIRECTORY_NAME)

    /**
     * File an update is downloaded to.
     *
     * The name carries the version so a half-downloaded file from an earlier
     * check cannot be mistaken for the current one, and so a stale package is
     * obvious if one is ever left behind.
     */
    fun packageFile(versionName: String): File =
        File(directory, "update-${sanitizeVersion(versionName)}.apk")

    /** The temporary file a download writes before being renamed into place. */
    fun partialFile(versionName: String): File =
        File(directory, "update-${sanitizeVersion(versionName)}.apk.part")

    private fun sanitizeVersion(versionName: String): String =
        versionName.trim().replace(UNSAFE_VERSION_CHARS, "_").ifBlank { "unknown" }

    /** Ensures [directory] exists and is a directory, returning it. */
    fun ensureDirectory(): File {
        val dir = directory
        if (dir.exists()) {
            if (!dir.isDirectory) {
                throw java.io.IOException("Update path is not a directory: ${dir.absolutePath}")
            }
            return dir
        }
        if (!dir.mkdirs() && !dir.isDirectory) {
            throw java.io.IOException("Could not create update directory: ${dir.absolutePath}")
        }
        return dir
    }

    /**
     * A content URI the system installer can read.
     *
     * The authority must match the provider in `AndroidManifest.xml`; the two are
     * built from the same [context] package name so a debug and a release build
     * cannot disagree.
     */
    fun contentUriFor(file: File) =
        FileProvider.getUriForFile(context, "${context.packageName}.updateprovider", file)

    /**
     * Removes every leftover package and partial file.
     *
     * Called once per launch. Covers both terminal cases of the installer: an
     * install that succeeded (which replaced this package and killed the process
     * before anything could clean up) and one the user cancelled.
     */
    suspend fun clear() = withContext(Dispatchers.IO) {
        val dir = directory
        if (!dir.exists()) return@withContext
        dir.listFiles()
            ?.filter { it.isFile && (it.name.endsWith(".apk") || it.name.endsWith(".part")) }
            ?.forEach { runCatching { it.delete() } }
        Unit
    }

    private companion object {
        const val DIRECTORY_NAME = "updates"
        val UNSAFE_VERSION_CHARS = Regex("[^A-Za-z0-9._+-]")
    }
}
