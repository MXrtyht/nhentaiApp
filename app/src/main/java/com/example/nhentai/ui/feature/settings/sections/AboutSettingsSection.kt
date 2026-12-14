package com.example.nhentai.ui.feature.settings.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.nhentai.R
import com.example.nhentai.domain.model.UpdateInfo
import com.example.nhentai.ui.common.trackUserActivity
import com.example.nhentai.ui.feature.settings.UpdateError
import com.example.nhentai.ui.feature.settings.UpdateState
import com.example.nhentai.ui.feature.settings.components.SettingsRow
import com.example.nhentai.ui.feature.settings.components.SettingsSection

/**
 * The About section: which build this is, and whether a newer one exists.
 *
 * Two rows. The first states the running version and nothing else -- a fact, not
 * a control. The second is the update check, and does nothing at all until it is
 * tapped.
 */
@Composable
fun AboutSettingsSection(
    state: UpdateState,
    versionText: String,
    onCheckForUpdate: () -> Unit,
    onDownloadAndInstall: () -> Unit,
    onCancelDownload: () -> Unit,
    onOpenInstallPermission: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Whether the "a newer version exists" dialog is up. Local, because it is
    // transient UI with no meaning beyond this screen: a rotation dismissing it
    // is better than restoring it over a section whose state has moved on.
    var showOffer by remember { mutableStateOf(false) }

    SettingsSection(title = null, modifier = modifier) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = versionText,
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        UpdateRow(
            state = state,
            onCheckForUpdate = {
                // A check from a terminal state starts over; from Idle it is the
                // first check. Both are the same call.
                showOffer = false
                onCheckForUpdate()
            },
            onCancelDownload = onCancelDownload,
            onOpenInstallPermission = onOpenInstallPermission,
        )
    }

    // The offer, shown once a release is found. Declining simply dismisses: no
    // download is started, no request is made, and the row keeps showing the
    // available version.
    val available = state as? UpdateState.Available
    LaunchedEffect(available) {
        // Entering the Available state is what raises the dialog. Driven from a
        // keyed effect rather than the composition body so dismissing it does not
        // immediately reopen it on the next recomposition.
        showOffer = available != null
    }

    if (showOffer && available != null) {
        UpdateOfferDialog(
            update = available.update,
            onAccept = {
                showOffer = false
                onDownloadAndInstall()
            },
            onDecline = {
                showOffer = false
                // The row keeps showing the offered version so it can be taken
                // later; only the modal goes away.
            },
        )
    }
}

/**
 * The update row, switched on the current state.
 *
 * Kept as one row rather than a growing list of rows so the section's height does
 * not change as the check progresses -- a settings list that reflows under the
 * thumb is worse than one that reports a little less.
 */
@Composable
private fun UpdateRow(
    state: UpdateState,
    onCheckForUpdate: () -> Unit,
    onCancelDownload: () -> Unit,
    onOpenInstallPermission: () -> Unit,
) {
    when (state) {
        UpdateState.Idle, UpdateState.UpToDate -> SettingsRow(
            title = stringResource(R.string.settings_update_check),
            icon = Icons.Outlined.Refresh,
            description = when (state) {
                UpdateState.UpToDate -> stringResource(R.string.settings_update_uptodate)
                else -> stringResource(R.string.settings_update_desc)
            },
            onClick = onCheckForUpdate,
        )

        UpdateState.Checking -> SettingsRow(
            title = stringResource(R.string.settings_update_checking),
            icon = Icons.Outlined.Refresh,
            enabled = false,
            trailing = {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                )
            },
        )

        // Waiting on the system page the tap just opened.
        //
        // Shown rather than left at Checking: the request has not started and will
        // not start until the user comes back having granted the toggle, and a row
        // that spun forever would describe a request that is not happening. Tapping
        // it reopens the page, for a user who closed it by accident.
        UpdateState.AwaitingInstallPermission -> SettingsRow(
            title = stringResource(R.string.settings_update_need_permission),
            icon = Icons.Outlined.Refresh,
            description = stringResource(R.string.settings_update_need_permission_first),
            onClick = onOpenInstallPermission,
        )

        is UpdateState.Downloading -> DownloadRow(
            update = state.update,
            fraction = state.fraction,
            onCancel = onCancelDownload,
        )

        is UpdateState.InstallerLaunched -> SettingsRow(
            title = stringResource(R.string.settings_update_installer_opened),
            icon = Icons.Outlined.Refresh,
            description = stringResource(R.string.settings_update_installer_desc),
            onClick = onCheckForUpdate,
        )

        is UpdateState.NeedsInstallPermission -> SettingsRow(
            title = stringResource(R.string.settings_update_need_permission),
            icon = Icons.Outlined.Refresh,
            description = stringResource(R.string.settings_update_need_permission_desc),
            onClick = onOpenInstallPermission,
        )

        is UpdateState.Failed -> SettingsRow(
            title = stringResource(R.string.settings_update_failed),
            icon = Icons.Outlined.Refresh,
            description = state.error.describe(),
            onClick = onCheckForUpdate,
        )

        is UpdateState.Available -> SettingsRow(
            title = stringResource(R.string.settings_update_available, state.update.versionName),
            icon = Icons.Outlined.Refresh,
            description = stringResource(R.string.settings_update_available_desc),
            onClick = onCheckForUpdate,
        )
    }
}

/**
 * The row while a download runs.
 *
 * A progress bar replaces the trailing control rather than sitting under it, so
 * the row's height does not grow the moment a download starts.
 */
@Composable
private fun DownloadRow(
    update: UpdateInfo,
    fraction: Float?,
    onCancel: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Refresh,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )

            Text(
                text = stringResource(R.string.settings_update_downloading, update.versionName),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )

            TextButton(onClick = onCancel) {
                Text(stringResource(R.string.action_cancel))
            }
        }

        // Determinate when the server reported a length, indeterminate otherwise.
        // A bar stuck at zero would read as a stalled download.
        if (fraction != null) {
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
        }
    }
}

/** Asks whether to download and install [update]. */
@Composable
private fun UpdateOfferDialog(
    update: UpdateInfo,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDecline,
        modifier = Modifier.trackUserActivity(),
        title = {
            Text(stringResource(R.string.settings_update_dialog_title, update.versionName))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.settings_update_dialog_body))
                if (update.notes.isNotBlank()) {
                    // The release notes are markdown source and are shown as
                    // plain text on purpose: rendering markdown would mean a
                    // markdown dependency for a dialog nobody reads closely.
                    Text(
                        text = update.notes.take(NOTES_MAX_CHARS),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onAccept) {
                Text(stringResource(R.string.settings_update_dialog_accept))
            }
        },
        dismissButton = {
            TextButton(onClick = onDecline) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

/** One line explaining a failure, in the user's language. */
@Composable
private fun UpdateError.describe(): String = when (this) {
    UpdateError.Network -> stringResource(R.string.err_no_connection)
    is UpdateError.RateLimited -> stringResource(R.string.err_rate_limited_short)
    UpdateError.Server -> stringResource(R.string.err_title_unknown)
    UpdateError.Generic -> stringResource(R.string.err_title_unknown)
}

/**
 * How much of the release notes the dialog shows.
 *
 * A cap rather than a scroll: notes can run to paragraphs, and a dialog tall
 * enough to hold them would push its own buttons off the screen.
 */
private const val NOTES_MAX_CHARS = 400
