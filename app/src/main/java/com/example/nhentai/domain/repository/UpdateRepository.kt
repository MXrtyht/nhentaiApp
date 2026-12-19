package com.example.nhentai.domain.repository

import com.example.nhentai.domain.model.UpdateInfo
import kotlinx.coroutines.flow.Flow
import java.io.IOException

/**
 * Checks for a published release and installs it.
 *
 * Nothing here runs on its own: the check is only performed when the user asks,
 * and the download only after they accept the offered version.
 */
interface UpdateRepository {

    /**
     * The newest published release, or null when the running build is current.
     *
     * Null rather than an empty [UpdateInfo] because "there is nothing to
     * install" and "there is something, and here it is" are the two outcomes the
     * screen branches on.
     *
     * Requires the network. A release with no `.apk` asset attached is treated as
     * no update: there would be nothing to download.
     */
    suspend fun checkForUpdate(): Result<UpdateInfo?>

    /** Version of the running build, as the comparison sees it. */
    val currentVersionName: String

    /**
     * Downloads [update]'s APK and hands it to the system installer.
     *
     * Emits progress from 0f to 1f, then a terminal event. The file is left on
     * disk afterwards -- the installer reads it after or while this returns -- and
     * removed on a later launch by [clearDownloadedInstaller].
     *
     * Cancelling the collection aborts the download and deletes the partial file.
     */
    fun downloadAndInstall(update: UpdateInfo): Flow<InstallProgress>

    /**
     * Deletes any APK left from a previous run.
     *
     * Called at startup. An installed update replaces the package and kills this
     * process, so the file cannot be cleaned up at the moment the installer
     * finishes; and whether the user *cancelled* the installer cannot be observed
     * reliably, since most ROMs return `RESULT_CANCELED` regardless. Cleaning on
     * the next launch covers both cases.
     */
    suspend fun clearDownloadedInstaller()
}

/** Progress of a download-and-install sequence. */
sealed interface InstallProgress {

    /** Fraction downloaded, 0f..1f. */
    data class Downloading(val fraction: Float) : InstallProgress

    /**
     * The file is on disk and the system installer has been launched.
     *
     * The app cannot tell whether the user then installed or cancelled -- see
     * [UpdateRepository.clearDownloadedInstaller].
     */
    data object InstallerLaunched : InstallProgress

    /**
     * The download finished, but this app does not have the "install unknown
     * apps" permission yet. The screen turns this into a prompt that opens the
     * relevant settings page.
     */
    data object NeedsInstallPermission : InstallProgress

    /**
     * The download finished and the app has install permission, but launching the
     * system installer failed (for example, no installer is available or the URI
     * was rejected).
     */
    data object InstallerLaunchFailed : InstallProgress
}

/**
 * Thrown when writing or moving the downloaded APK file fails on local storage
 * (for example, insufficient free space), as opposed to a network or HTTP error.
 */
class UpdateStorageException(cause: Throwable) :
    IOException(cause.message ?: "Failed to save update package", cause)
