package com.example.nhentai.ui.feature.settings

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import com.example.nhentai.R

/**
 * Formats [UpdateMessage] banners using a specific [Resources] snapshot so
 * messages always match the active in-app locale and distinguish every update
 * failure cause clearly.
 */
class UpdateBannerFormatter(
    private val resources: Resources,
) {
    fun format(message: UpdateMessage): String = when (message) {
        UpdateMessage.AlreadyUpToDate ->
            resources.getString(R.string.settings_update_uptodate)

        is UpdateMessage.CheckFailed ->
            resources.getString(
                R.string.settings_update_banner_check_failed,
                message.error.describe(resources),
            )

        is UpdateMessage.DownloadFailed ->
            resources.getString(
                R.string.settings_update_banner_download_failed,
                message.error.describe(resources),
            )

        UpdateMessage.InstallBlocked ->
            resources.getString(R.string.settings_update_need_permission)

        UpdateMessage.InstallerLaunchFailed ->
            resources.getString(R.string.settings_update_err_installer_unavailable)

        UpdateMessage.InstallPermissionDeclined ->
            resources.getString(R.string.settings_update_permission_declined)
    }
}

/** One line explaining an [UpdateError], in the active app language. */
@Composable
fun UpdateError.describe(): String = describe(LocalResources.current)

/** Non-composable overload shared by both row descriptions and banner formatters. */
fun UpdateError.describe(resources: Resources): String = when (this) {
    UpdateError.Timeout -> resources.getString(R.string.settings_update_err_timeout)
    UpdateError.Dns -> resources.getString(R.string.settings_update_err_dns)
    UpdateError.Tls -> resources.getString(R.string.settings_update_err_tls)
    UpdateError.Network -> resources.getString(R.string.settings_update_err_network)

    is UpdateError.RateLimited -> {
        val wait = retryAfterSeconds?.takeIf { it > 0L }?.let { seconds ->
            if (seconds >= 60L) {
                val minutes = (seconds + 59L) / 60L
                resources.getString(R.string.settings_update_wait_minutes, minutes)
            } else {
                resources.getString(R.string.settings_update_wait_seconds, seconds)
            }
        }
        if (wait != null) {
            resources.getString(R.string.settings_update_err_rate_limited_wait, wait)
        } else {
            resources.getString(R.string.settings_update_err_rate_limited)
        }
    }

    UpdateError.NotFound -> resources.getString(R.string.settings_update_err_not_found)
    is UpdateError.AccessDenied -> resources.getString(R.string.settings_update_err_access_denied, code)
    is UpdateError.Server -> resources.getString(R.string.settings_update_err_server, code)
    UpdateError.InvalidResponse -> resources.getString(R.string.settings_update_err_invalid_response)
    UpdateError.Storage -> resources.getString(R.string.settings_update_err_storage)
    UpdateError.InstallerUnavailable -> resources.getString(R.string.settings_update_err_installer_unavailable)
    UpdateError.Generic -> resources.getString(R.string.settings_update_err_generic)
}
