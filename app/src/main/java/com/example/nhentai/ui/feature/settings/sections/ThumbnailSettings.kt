package com.example.nhentai.ui.feature.settings.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.nhentai.R
import com.example.nhentai.data.storage.ThumbnailPolicy
import com.example.nhentai.ui.common.formatBytes
import com.example.nhentai.ui.common.trackUserActivity
import com.example.nhentai.ui.feature.settings.StorageUiState
import com.example.nhentai.ui.feature.settings.components.SettingsDivider
import com.example.nhentai.ui.feature.settings.components.SettingsRow
import com.example.nhentai.ui.feature.settings.components.SettingsSection

@Composable
internal fun ThumbnailSettings(
    state: StorageUiState,
    change: (ThumbnailPolicy) -> Unit,
    clear: () -> Unit,
) {
    val policy = state.thumbnailPolicy
    var editing by rememberSaveable { mutableStateOf(false) }
    var clearing by rememberSaveable { mutableStateOf(false) }
    val unlimited = stringResource(R.string.storage_limit_unlimited)
    SettingsSection(title = stringResource(R.string.thumbs_group)) {
        SettingsRow(
            title = stringResource(R.string.thumbs_enable),
            description = stringResource(R.string.thumbs_description),
            icon = Icons.Outlined.Image,
            trailing = {
                Switch(
                    checked = policy.enabled, enabled = !state.isBusy,
                    onCheckedChange = { change(policy.copy(enabled = it)) },
                )
            },
        )
        SettingsDivider()
        SettingsRow(
            title = stringResource(R.string.thumbs_limit),
            description = stringResource(R.string.thumbs_effective, formatBytes(state.thumbnailCap)),
            value = if (policy.megabytes == 0) unlimited else "${policy.megabytes} MB",
            enabled = policy.enabled && !state.isBusy,
            onClick = { editing = true },
        )
        SettingsDivider()
        SettingsRow(
            title = stringResource(R.string.thumbs_clear),
            value = formatBytes(state.thumbnailBytes),
            enabled = state.thumbnailBytes > 0 && !state.isBusy,
            onClick = { clearing = true },
        )
    }
    if (clearing) AlertDialog(
        modifier = Modifier.trackUserActivity(),
        onDismissRequest = { clearing = false },
        title = { Text(stringResource(R.string.thumbs_clear)) },
        text = { Text(stringResource(R.string.thumbs_confirm, formatBytes(state.thumbnailBytes))) },
        confirmButton = {
            TextButton(onClick = { clearing = false; clear() }) { Text(stringResource(R.string.action_clear)) }
        },
        dismissButton = {
            TextButton(onClick = { clearing = false }) { Text(stringResource(R.string.action_cancel)) }
        },
    )
    if (!editing) return
    var value by rememberSaveable { mutableStateOf(policy.megabytes.takeIf { it > 0 }?.toString().orEmpty()) }
    var uncapped by rememberSaveable { mutableStateOf(policy.megabytes == 0) }
    val limit = if (uncapped) 0 else value.toIntOrNull()?.takeIf { it > 0 }
    AlertDialog(
        modifier = Modifier.trackUserActivity(),
        onDismissRequest = { editing = false },
        title = { Text(stringResource(R.string.thumbs_limit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = if (uncapped) "" else value,
                    onValueChange = { input ->
                        if (input.all { it in '0'..'9' }) {
                            value = input
                            uncapped = false
                        }
                    },
                    label = { Text(stringResource(R.string.thumbs_custom)) },
                    suffix = { Text("MB") },
                    isError = limit == null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (preset in listOf(64, 128, 256, 512, 1024, 0)) {
                        FilterChip(
                            selected = limit == preset,
                            onClick = {
                                uncapped = preset == 0
                                if (!uncapped) value = preset.toString()
                            },
                            label = { Text(if (preset == 0) unlimited else "$preset MB") },
                        )
                    }
                }
                Text(stringResource(R.string.thumbs_hint))
            }
        },
        confirmButton = {
            TextButton(
                enabled = limit != null && !state.isBusy,
                onClick = {
                    limit?.let { change(policy.copy(megabytes = it)) }
                    editing = false
                },
            ) { Text(stringResource(R.string.action_done)) }
        },
        dismissButton = {
            TextButton(onClick = { editing = false }) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
