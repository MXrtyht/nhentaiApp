package com.example.nhentai.ui.feature.settings.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.nhentai.R
import com.example.nhentai.domain.model.ApiKeyInfo
import com.example.nhentai.domain.model.NewApiKey
import com.example.nhentai.ui.common.trackUserActivity
import java.text.SimpleDateFormat
import java.util.Date

/**
 * API keys belonging to the account.
 *
 * The full secret is shown exactly once, at creation -- the server only ever
 * returns a prefix afterwards. The dialog that displays it is therefore not
 * dismissible by tapping outside: losing it means revoking the key and making a
 * new one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApiKeysScreen(
    state: ApiKeysUiState,
    onCreate: (name: String) -> Unit,
    onDismissCreated: () -> Unit,
    onRevoke: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showCreateDialog by remember { mutableStateOf(false) }

    Scaffold(
        modifier = modifier,
        // No back arrow: the system back gesture leaves this screen, and it is
        // on the back stack so that gesture returns to Settings.
        topBar = { TopAppBar(title = { Text(stringResource(R.string.api_keys_title)) }) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { showCreateDialog = true },
                text = { Text(stringResource(R.string.api_keys_new_action)) },
                icon = {},
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when {
                state.isLoading && state.keys.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }

                state.keys.isEmpty() && state.error == null -> {
                    Box(
                        Modifier.fillMaxSize().padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            stringResource(R.string.api_keys_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                        items(state.keys, key = { it.id }) { key ->
                            ApiKeyRow(key = key, onRevoke = onRevoke)
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        CreateKeyDialog(
            onDismiss = { showCreateDialog = false },
            onConfirm = { name ->
                showCreateDialog = false
                onCreate(name)
            },
        )
    }

    state.newlyCreated?.let { created ->
        CreatedKeyDialog(created = created, onDismiss = onDismissCreated)
    }
}

@Composable
private fun ApiKeyRow(key: ApiKeyInfo, onRevoke: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(key.name, style = MaterialTheme.typography.titleSmall)
            Text(
                // Only the prefix is available: the server does not keep the rest.
                "${key.keyPrefix}…",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
            Text(
                // Two resource pieces joined here rather than one built inside a
                // `buildString`: the date is a formatted value, and concatenating
                // translated text with punctuation is what breaks in languages
                // that do not use a middle dot.
                text = stringResource(R.string.api_keys_created, formatEpoch(key.createdAt)) +
                    (key.lastUsedAt?.let {
                        stringResource(R.string.api_keys_last_used, formatEpoch(it))
                    } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = { onRevoke(key.id) }) {
            Text(stringResource(R.string.action_revoke))
        }
    }
}

@Composable
private fun CreateKeyDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.trackUserActivity(),
        title = { Text(stringResource(R.string.dialog_new_api_key_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.dialog_new_api_key_desc))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.field_name)) },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name) },
                enabled = name.isNotBlank(),
            ) { Text(stringResource(R.string.action_create)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/**
 * Shows the new secret exactly once.
 *
 * Dismissal is explicit -- tapping outside does nothing -- because closing this
 * dialog destroys the only copy of the key the app will ever have.
 */
@Composable
private fun CreatedKeyDialog(created: NewApiKey, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current

    AlertDialog(
        // Ignored on purpose: dismissing by accident would lose the key.
        onDismissRequest = { },
        modifier = Modifier.trackUserActivity(),
        title = { Text(stringResource(R.string.dialog_key_created_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    stringResource(R.string.dialog_key_created_desc),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    created.key,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(created.key))
                onDismiss()
            }) { Text(stringResource(R.string.action_copy_and_close)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        },
    )
}

@Composable
private fun formatEpoch(epochSeconds: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(epochSeconds, locale) {
        SimpleDateFormat("d MMM yyyy", locale).format(Date(epochSeconds * 1000))
    }
}
