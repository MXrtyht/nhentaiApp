package com.example.nhentai.ui.feature.settings

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.domain.model.UpdateInfo
import com.example.nhentai.domain.repository.InstallProgress
import com.example.nhentai.domain.repository.UpdateRepository
import com.example.nhentai.domain.repository.UpdateStorageException
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.net.ssl.SSLException

/** Which stage of the update flow produced a failure. */
enum class UpdateFailurePhase {
    Check,
    Download,
    Install,
}

/** What the update row is currently doing. */
sealed interface UpdateState {

    /**
     * Nothing has been checked yet.
     *
     * The initial state, and the one that matters for the requirement that
     * nothing happens until the user asks: no request is made from here.
     */
    data object Idle : UpdateState

    /** A check is in flight. */
    data object Checking : UpdateState

    /**
     * A check was asked for, but this app may not install packages yet.
     *
     * The system's "install unknown apps" page is opened for the user to switch it
     * on; this state holds the screen in the meantime so it is clear the check is
     * waiting on them rather than ignoring the tap. It survives the trip to
     * Settings and back -- `onReturnedFromPermissionSettings` is what leaves it.
     */
    data object AwaitingInstallPermission : UpdateState

    /** The running build is current. */
    data object UpToDate : UpdateState

    /** A newer release exists and is being offered. */
    data class Available(val update: UpdateInfo) : UpdateState

    /** The offered release is being downloaded. [fraction] is 0f..1f, or null when unknown. */
    data class Downloading(val update: UpdateInfo, val fraction: Float?) : UpdateState

    /**
     * The installer was launched; this app can no longer tell what happened.
     *
     * Terminal until the user checks again: whether they installed or cancelled
     * is not observable, so claiming either would be a guess.
     */
    data object InstallerLaunched : UpdateState

    /**
     * The download completed but the system refuses to install.
     *
     * The user has to grant "install unknown apps" to this app. The state is kept
     * so the screen can offer the settings shortcut and a retry.
     */
    data class NeedsInstallPermission(val update: UpdateInfo) : UpdateState

    /** The check, download, or installer launch failed. */
    data class Failed(
        val error: UpdateError,
        val phase: UpdateFailurePhase = UpdateFailurePhase.Check,
    ) : UpdateState
}

/** Failures, named rather than phrased. */
sealed interface UpdateError {
    data object Timeout : UpdateError
    data object Dns : UpdateError
    data object Tls : UpdateError
    data object Network : UpdateError
    data class RateLimited(val retryAfterSeconds: Long?) : UpdateError
    data object NotFound : UpdateError
    data class AccessDenied(val code: Int) : UpdateError
    data class Server(val code: Int) : UpdateError
    data object InvalidResponse : UpdateError
    data object Storage : UpdateError
    data object InstallerUnavailable : UpdateError
    data object Generic : UpdateError
}

/** One-shot outcomes reported as a banner. */
sealed interface UpdateMessage {
    data object AlreadyUpToDate : UpdateMessage
    data class CheckFailed(val error: UpdateError) : UpdateMessage
    data class DownloadFailed(val error: UpdateError) : UpdateMessage
    data object InstallBlocked : UpdateMessage
    data object InstallerLaunchFailed : UpdateMessage

    /**
     * The check stopped because installing is not allowed.
     *
     * Announced rather than left silent: the user tapped a row, a system page
     * appeared, and if they backed out of it without granting anything the row is
     * simply idle again. A banner is what makes that a reported outcome instead of
     * a tap that appeared to do nothing.
     */
    data object InstallPermissionDeclined : UpdateMessage
}

/**
 * Backs the update row in the About section.
 *
 * # Why the check is manual
 *
 * Nothing here runs in `init`. The requirement is that a check happens only when
 * the user taps the button, so this view model is inert until [checkForUpdate] is
 * called -- opening Settings costs no network traffic and no GitHub quota.
 */
@HiltViewModel
class UpdateViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val updateRepository: UpdateRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val uiState: StateFlow<UpdateState> = _uiState.asStateFlow()

    private val _effects = Channel<UpdateMessage>(Channel.BUFFERED)
    val effects: Flow<UpdateMessage> = _effects.receiveAsFlow()

    /** The version the comparison runs against, shown next to the button. */
    val currentVersion: String = updateRepository.currentVersionName

    /** The running check or download, cancelled when a new one starts. */
    private var job: Job? = null

    /**
     * Asks GitHub for the latest release -- once the app is allowed to install.
     *
     * # Why the permission comes first
     *
     * Finding a release this app cannot install is not useful, and the previous
     * order made the user discover that at the end: check, download several
     * megabytes, and only then be told to go and flip a system switch. Asking for
     * the permission up front means a granted toggle is the price of the check
     * rather than the price of the install, and the download never starts on a
     * device that would refuse the result.
     *
     * Nothing is sent while waiting. Returning from the system page calls
     * [onReturnedFromPermissionSettings], which is the only thing that resumes
     * this -- so a user who backs out without granting simply gets an idle row.
     *
     * Safe to call repeatedly: a new call cancels whatever was in flight, so
     * tapping the button while a download runs replaces it rather than stacking
     * two downloads.
     */
    fun checkForUpdate() {
        job?.cancel()

        if (!canInstallPackages()) {
            requestInstallPermission()
            return
        }

        startCheck()
    }

    /**
     * Called when the screen resumes after the system install-permission page.
     *
     * Only acts on [UpdateState.AwaitingInstallPermission], so an ordinary return
     * to Settings -- switching tabs, waking the screen -- does not start a check
     * nobody asked for. That guard is the whole difference between "resume" and
     * "resumed from the permission page".
     *
     * A refusal is reported and then dropped: the user declined, and re-asking
     * from an effect would be reopening the page they just closed.
     */
    fun onReturnedFromPermissionSettings() {
        if (_uiState.value !is UpdateState.AwaitingInstallPermission) return

        if (!canInstallPackages()) {
            _uiState.value = UpdateState.Idle
            viewModelScope.launch { _effects.send(UpdateMessage.InstallPermissionDeclined) }
            return
        }

        startCheck()
    }

    /** Opens the per-app "install unknown apps" page and waits there. */
    private fun requestInstallPermission() {
        _uiState.value = UpdateState.AwaitingInstallPermission

        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
            data = "package:${context.packageName}".toUri()
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        // A device without that page (some ROMs hide it) cannot be asked for the
        // permission, so waiting would hang forever. Falling back to idle lets the
        // check be retried, and `downloadAndInstall` still reports the block if it
        // is reached some other way.
        runCatching { context.startActivity(intent) }.onFailure {
            _uiState.value = UpdateState.Idle
        }
    }

    /** True when this app may hand a package to the installer. */
    private fun canInstallPackages(): Boolean =
        context.packageManager.canRequestPackageInstalls()

    /** The network half of a check, once permission is settled. */
    private fun startCheck() {
        job?.cancel()
        _uiState.value = UpdateState.Checking

        job = viewModelScope.launch {
            updateRepository.checkForUpdate().fold(
                onSuccess = { update ->
                    if (update == null) {
                        _uiState.value = UpdateState.UpToDate
                        _effects.send(UpdateMessage.AlreadyUpToDate)
                    } else {
                        _uiState.value = UpdateState.Available(update)
                    }
                },
                onFailure = { error ->
                    val updateError = error.toUpdateError()
                    _uiState.value = UpdateState.Failed(
                        error = updateError,
                        phase = UpdateFailurePhase.Check,
                    )
                    _effects.send(UpdateMessage.CheckFailed(updateError))
                },
            )
        }
    }

    /**
     * Downloads the offered release and starts the installer.
     *
     * The dialog that offers the update is dismissed by the screen before this is
     * called; declining simply does not call it, which is the whole of "don't
     * download if the user says no".
     */
    fun downloadAndInstall() {
        val update = (_uiState.value as? UpdateState.Available)?.update
            ?: (_uiState.value as? UpdateState.NeedsInstallPermission)?.update
            ?: return

        job?.cancel()
        _uiState.value = UpdateState.Downloading(update, fraction = null)

        job = viewModelScope.launch {
            runCatching {
                updateRepository.downloadAndInstall(update).collect { progress ->
                    when (progress) {
                        is InstallProgress.Downloading -> _uiState.value =
                            UpdateState.Downloading(update, progress.fraction)

                        InstallProgress.InstallerLaunched ->
                            _uiState.value = UpdateState.InstallerLaunched

                        InstallProgress.NeedsInstallPermission -> {
                            _uiState.value = UpdateState.NeedsInstallPermission(update)
                            _effects.send(UpdateMessage.InstallBlocked)
                        }

                        InstallProgress.InstallerLaunchFailed -> {
                            _uiState.value = UpdateState.Failed(
                                error = UpdateError.InstallerUnavailable,
                                phase = UpdateFailurePhase.Install,
                            )
                            _effects.send(UpdateMessage.InstallerLaunchFailed)
                        }
                    }
                }
            }.onFailure { error ->
                // Cancellation is not a failure: it means the user backed out, and
                // the repository has already removed the partial file.
                if (error is CancellationException) throw error

                val updateError = error.toUpdateError()
                _uiState.value = UpdateState.Failed(
                    error = updateError,
                    phase = UpdateFailurePhase.Download,
                )
                _effects.send(UpdateMessage.DownloadFailed(updateError))
            }
        }
    }

    /** Abandons a download in progress, leaving the offered update on screen. */
    fun cancelDownload() {
        val update = (_uiState.value as? UpdateState.Downloading)?.update ?: return
        job?.cancel()
        _uiState.value = UpdateState.Available(update)
    }

    /**
     * Opens the per-app "install unknown apps" page.
     *
     * Lives here rather than in the repository because it is a UI action, not a
     * fact about updates: nothing is being fetched or installed, a settings
     * screen is simply being opened.
     *
     * The intent carries this app's package so the page lands on its own toggle
     * rather than on the full list.
     */
    fun openInstallPermissionSettings() {
        // The "granted late" path: the download already finished and the installer
        // refused. Resuming afterwards must not start a fresh *check* -- the offer
        // is still on screen and the file is already on disk -- which is why this
        // deliberately leaves the state alone rather than entering
        // [UpdateState.AwaitingInstallPermission].
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
            data = "package:${context.packageName}".toUri()
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }
}

internal fun Throwable.toUpdateError(): UpdateError = when (val e = this) {
    is ApiException.RateLimited -> UpdateError.RateLimited(e.retryAfterSeconds)
    is ApiException.Network -> classifyNetworkError(e.cause ?: e)
    is ApiException.NotFound -> UpdateError.NotFound
    is ApiException.Unauthorized -> UpdateError.AccessDenied(e.code)
    is ApiException.Server -> UpdateError.Server(e.code)
    is ApiException.Serialization,
    is ApiException.BadRequest,
    -> UpdateError.InvalidResponse

    is UpdateStorageException -> UpdateError.Storage
    else -> UpdateError.Generic
}

private fun classifyNetworkError(error: Throwable): UpdateError {
    var current: Throwable? = error
    val seen = HashSet<Throwable>()
    while (current != null && seen.add(current)) {
        when (current) {
            is SocketTimeoutException -> return UpdateError.Timeout
            is UnknownHostException -> return UpdateError.Dns
            is SSLException -> return UpdateError.Tls
        }
        current = current.cause
    }
    return UpdateError.Network
}
