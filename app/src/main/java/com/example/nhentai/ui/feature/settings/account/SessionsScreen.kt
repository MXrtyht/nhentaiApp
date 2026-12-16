package com.example.nhentai.ui.feature.settings.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.nhentai.R
import com.example.nhentai.domain.model.AuthSession
import com.example.nhentai.ui.common.trackUserActivity
import java.text.SimpleDateFormat
import java.util.Date

/**
 * Devices currently signed in on the account.
 *
 * The current device is listed but not revocable: signing *it* out is what the
 * sign-out button on the previous screen does, and doing it from a list entry
 * would be a confusing duplicate that also has to unwind the local state.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionsScreen(
    state: SessionsUiState,
    onRevoke: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // The row awaiting confirmation, or null.
    //
    // Held here rather than in the view model: it is a property of this screen
    // being open, and a rotation that restored the dialog over a list that had
    // since reloaded would be worse than dismissing it. `rememberSaveable` is
    // deliberately not used for the same reason.
    var pendingRevoke by remember { mutableStateOf<AuthSession?>(null) }

    pendingRevoke?.let { session ->
        RevokeSessionDialog(
            session = session,
            onConfirm = {
                // Dismissed first, so the dialog cannot reappear behind the
                // spinner. The row itself is what reports progress from here.
                pendingRevoke = null
                onRevoke(session.id)
            },
            onDismiss = { pendingRevoke = null },
        )
    }

    Scaffold(
        modifier = modifier,
        // No back arrow: the system back gesture leaves this screen, and it is
        // on the back stack so that gesture returns to Settings.
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.settings_signed_in_devices)) })
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when {
                state.isLoading && state.sessions.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }

                state.error != null && state.sessions.isEmpty() -> {
                    Box(
                        Modifier.fillMaxSize().padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            state.error.text(),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }

                else -> {
                    LazyColumn(Modifier.fillMaxSize()) {
                        state.error?.let { error ->
                            item {
                                Text(
                                    error.text(),
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                        }
                        items(state.sessions, key = { it.id }) { session ->
                            SessionRow(
                                session = session,
                                // Only the row being revoked spins. The others stay
                                // interactive on purpose -- one revocation does not
                                // depend on another.
                                isRevoking = state.revoking == session.id,
                                onRevoke = { pendingRevoke = session },
                            )
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionRow(
    session: AuthSession,
    isRevoking: Boolean,
    onRevoke: () -> Unit,
) {
    // Resolved in composition so it follows the selected language.
    val revokingDescription = stringResource(R.string.sessions_signing_out)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    deviceLabel(session.userAgent),
                    style = MaterialTheme.typography.titleSmall,
                )
                if (session.current) {
                    Text(
                        stringResource(R.string.sessions_this_device),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            session.ipAddress?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                stringResource(R.string.sessions_signed_in_at, formatEpoch(session.createdAt)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (!session.current) {
            if (isRevoking) {
                // Replaces the button rather than disabling it. A greyed-out label
                // would be a control that still looks pressable while nothing
                // happens, and its width would shift when the label swapped for a
                // spinner; a fixed box keeps the row from reflowing.
                //
                // `contentDescription` is what makes the wait audible: a spinner
                // draws nothing a screen reader can announce.
                Box(
                    modifier = Modifier.size(REVOKE_BUTTON_SIZE),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .size(20.dp)
                            .semantics {
                                contentDescription = revokingDescription
                            },
                        strokeWidth = 2.dp,
                    )
                }
            } else {
                TextButton(onClick = onRevoke) {
                    Text(stringResource(R.string.action_sign_out))
                }
            }
        }
    }
}

/**
 * Confirms signing another device out.
 *
 * Revoking is not recoverable from this screen -- the session is gone, and only
 * signing in again on that device brings it back -- so it gets a confirmation for
 * the same reason deleting a download does. The device label is named in the body
 * because the list rows look alike, and "sign out this device?" over a list of
 * five would not say *which*.
 */
@Composable
private fun RevokeSessionDialog(
    session: AuthSession,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.trackUserActivity(),
        title = { Text(stringResource(R.string.dialog_sign_out_device_title)) },
        text = {
            Text(
                stringResource(
                    R.string.dialog_sign_out_device_body,
                    deviceLabel(session.userAgent),
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.dialog_sign_out_device_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

/**
 * Short human label for a raw user-agent string.
 *
 * User agents are long and unreadable; the point of this list is to recognise
 * which device is which, so a rough platform guess beats the full string. It is
 * `@Composable` because the guessed label is a translated string.
 */
@Composable
private fun deviceLabel(userAgent: String?): String = when {
    userAgent.isNullOrBlank() -> stringResource(R.string.sessions_unknown_device)
    userAgent.contains("Android", ignoreCase = true) ->
        stringResource(R.string.sessions_device_android)
    userAgent.contains("iPhone", ignoreCase = true) ->
        stringResource(R.string.sessions_device_iphone)
    userAgent.contains("iPad", ignoreCase = true) ->
        stringResource(R.string.sessions_device_ipad)
    userAgent.contains("Windows", ignoreCase = true) ->
        stringResource(R.string.sessions_device_windows)
    userAgent.contains("Macintosh", ignoreCase = true) ->
        stringResource(R.string.sessions_device_mac)
    userAgent.contains("Linux", ignoreCase = true) ->
        stringResource(R.string.sessions_device_linux)
    // An unrecognised agent falls back to the raw string: it is the only thing
    // that might mean something to the user, and there is no translation for it.
    else -> userAgent.take(40)
}

/**
 * Width reserved for the per-row action.
 *
 * Fixed so swapping the button for a spinner does not reflow the row: the label
 * and the progress indicator are different widths, and a row that jumps sideways
 * while the user is waiting reads as the list having changed.
 */
private val REVOKE_BUTTON_SIZE = 48.dp

@Composable
private fun formatEpoch(epochSeconds: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(epochSeconds, locale) {
        // The API reports seconds; Date expects milliseconds.
        SimpleDateFormat("d MMM yyyy", locale).format(Date(epochSeconds * 1000))
    }
}
