package com.example.nhentai.ui.feature.settings.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.HistoryToggleOff
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.nhentai.R
import com.example.nhentai.data.preferences.StorageLimit
import com.example.nhentai.data.storage.ThumbnailPolicy
import com.example.nhentai.ui.common.displayLabel
import com.example.nhentai.ui.common.formatBytes
import com.example.nhentai.ui.common.trackUserActivity
import com.example.nhentai.ui.feature.settings.StorageUiState
import com.example.nhentai.ui.feature.settings.components.SettingsDivider
import com.example.nhentai.ui.feature.settings.components.SettingsRow
import com.example.nhentai.ui.feature.settings.components.SettingsSection

/**
 * Storage: what the app is using and how to get it back.
 *
 * Each row names what it will free. "Clear cache" on its own is the kind of button
 * nobody presses, because nobody knows what it costs -- a size and a count turn it
 * into a decision instead of a gamble.
 */
@Composable
fun StorageSettingsSection(
    state: StorageUiState,
    onLimitChange: (StorageLimit) -> Unit,
    onThumbnailChange: (ThumbnailPolicy) -> Unit,
    onClearThumbnails: () -> Unit,
    onPauseDownloadsOnLowBatteryChange: (Boolean) -> Unit,
    onClearImageCache: () -> Unit,
    onClearReadingProgress: () -> Unit,
    onClearDownloads: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Which clear the user has asked for, if any.
    //
    // One state for all three rather than a boolean each: they are mutually
    // exclusive -- two confirmations cannot be up at once -- and three flags would
    // allow exactly that. It also means all three go through the same dialog, so
    // they ask for confirmation in the same shape, which is the point of having a
    // confirmation at all.
    var confirming by remember { mutableStateOf<StorageClear?>(null) }

    confirming?.let { clear ->
        ConfirmClearDialog(
            clear = clear,
            state = state,
            onConfirm = {
                when (clear) {
                    StorageClear.Downloads -> onClearDownloads()
                    StorageClear.ImageCache -> onClearImageCache()
                    StorageClear.ReadingProgress -> onClearReadingProgress()
                }
                confirming = null
            },
            onDismiss = { confirming = null },
        )
    }

    // 1. Storage Quota: total storage limit and current saved download footprint.
    SettingsSection(title = stringResource(R.string.settings_group_storage_quota)) {
        SettingsRow(
            title = stringResource(R.string.storage_limit_title),
            description = when {
                state.limit.isUnlimited ->
                    stringResource(R.string.storage_limit_desc_unlimited)
                state.isOverLimit ->
                    stringResource(
                        R.string.storage_limit_desc_over,
                        formatBytes(state.totalBytes),
                    )
                else ->
                    stringResource(
                        R.string.storage_limit_desc_using,
                        formatBytes(state.totalBytes),
                        state.limit.displayLabel(),
                    )
            },
            icon = Icons.Outlined.Storage,
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StorageLimit.entries.forEach { option ->
                    FilterChip(
                        selected = state.limit == option,
                        enabled = !state.isBusy,
                        onClick = { onLimitChange(option) },
                        label = {
                            Text(
                                text = option.displayLabel(),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        },
                    )
                }
            }
        }

        SettingsDivider()

        SettingsRow(
            title = stringResource(R.string.storage_downloads_title),
            description = if (state.hasDownloads) {
                pluralStringResource(
                    R.plurals.storage_downloads_desc,
                    state.downloadCount,
                    state.downloadCount,
                    formatBytes(state.downloadsBytes),
                )
            } else {
                stringResource(R.string.storage_downloads_empty)
            },
            icon = Icons.Outlined.Download,
        )
    }

    // 2. Download Behaviour: battery-aware queue throttling.
    SettingsSection(title = stringResource(R.string.settings_group_download_behavior)) {
        SettingsRow(
            title = stringResource(R.string.storage_pause_low_battery_title),
            description = stringResource(R.string.storage_pause_low_battery_desc),
            icon = Icons.Outlined.BatterySaver,
            trailing = {
                Switch(
                    checked = state.pauseDownloadsOnLowBattery,
                    onCheckedChange = onPauseDownloadsOnLowBatteryChange,
                )
            },
        )
    }

    ThumbnailSettings(state, onThumbnailChange, onClearThumbnails)

    // 3. Data Cleanup: recoverable cache -> reading positions -> destructive download removal.
    SettingsSection(title = stringResource(R.string.settings_group_storage_cleanup)) {

        val cacheDescription = buildString {
            if (state.effectiveImageCacheCapBytes > 0L) {
                val capText = formatBytes(state.effectiveImageCacheCapBytes)
                if (state.hasImageCache) {
                    append(
                        stringResource(
                            R.string.storage_image_cache_desc_with_cap,
                            formatBytes(state.imageCacheBytes),
                            capText,
                        ),
                    )
                } else {
                    append(stringResource(R.string.storage_image_cache_empty_with_cap, capText))
                }
                append('\n')
                append(
                    stringResource(
                        R.string.storage_image_cache_constraint,
                        state.imageCacheConstraintSource.displayLabel(),
                    ),
                )
                if (
                    state.activeImageCacheCapBytes > 0L &&
                    state.activeImageCacheCapBytes != state.effectiveImageCacheCapBytes
                ) {
                    append('\n')
                    append(
                        stringResource(
                            R.string.storage_image_cache_pending_restart,
                            formatBytes(state.activeImageCacheCapBytes),
                        ),
                    )
                }
            } else if (state.hasImageCache) {
                append(
                    stringResource(
                        R.string.storage_image_cache_desc,
                        formatBytes(state.imageCacheBytes),
                    ),
                )
            } else {
                append(stringResource(R.string.storage_empty))
            }
        }

        SettingsRow(
            title = stringResource(R.string.storage_image_cache_title),
            description = cacheDescription,
            icon = Icons.Outlined.Image,
            enabled = !state.isBusy,
            // Confirmed like the other two clears. Freeing a cache is cheap to
            // undo -- the images come back as you browse -- but "cheap to undo" is
            // not the same as "fine to do by accident", and it costs mobile data.
            onClick = { confirming = StorageClear.ImageCache },
            trailing = {
                // Wording says what happens, not what the button is called: the
                // list is already full of nouns.
                Text(
                    text = stringResource(R.string.action_clear),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            },
        )

        SettingsDivider()

        SettingsRow(
            title = stringResource(R.string.storage_progress_title),
            description = if (state.hasProgress) {
                pluralStringResource(
                    R.plurals.storage_progress_desc,
                    state.trackedProgressCount,
                    state.trackedProgressCount,
                )
            } else {
                stringResource(R.string.storage_progress_empty)
            },
            icon = Icons.Outlined.HistoryToggleOff,
            enabled = !state.isBusy,
            onClick = { confirming = StorageClear.ReadingProgress },
            trailing = {
                Text(
                    text = stringResource(R.string.action_clear),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            },
        )

        SettingsDivider()

        SettingsRow(
            title = stringResource(R.string.storage_delete_all_title),
            description = stringResource(R.string.storage_delete_all_desc),
            icon = Icons.Outlined.DeleteSweep,
            enabled = state.hasDownloads && !state.isBusy,
            onClick = { confirming = StorageClear.Downloads },
        )
    }
}

/** The three destructive clears the storage section offers. */
private enum class StorageClear {
    Downloads,
    ImageCache,
    ReadingProgress,
}

/**
 * Confirms a destructive clear.
 *
 * One dialog for all three so they ask in the same shape. Each names what is about
 * to go -- a count and a size, not a vague "everything" -- and then says what the
 * consequence is, because the three consequences are genuinely different: deleting
 * downloads costs a re-download, clearing the cache costs some mobile data, and
 * clearing progress costs the page you were on.
 */
@Composable
private fun ConfirmClearDialog(
    clear: StorageClear,
    state: StorageUiState,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title = when (clear) {
        StorageClear.Downloads -> R.string.dialog_delete_downloads_title
        StorageClear.ImageCache -> R.string.dialog_clear_cache_title
        StorageClear.ReadingProgress -> R.string.dialog_clear_progress_title
    }

    val body = when (clear) {
        StorageClear.Downloads -> {
            val countLabel = pluralStringResource(
                R.plurals.dialog_delete_all_count,
                state.downloadCount,
                state.downloadCount,
            )
            // Two forms rather than an optional trailing clause: the size is only
            // known once the folders have been walked, and "and freeing 0 B" is not
            // something to say out loud.
            if (state.downloadsBytes > 0) {
                stringResource(
                    R.string.dialog_delete_downloads_body,
                    countLabel,
                    formatBytes(state.downloadsBytes),
                )
            } else {
                stringResource(R.string.dialog_delete_downloads_body_no_bytes, countLabel)
            }
        }

        StorageClear.ImageCache -> {
            if (state.imageCacheBytes > 0) {
                stringResource(
                    R.string.dialog_clear_cache_body,
                    formatBytes(state.imageCacheBytes),
                )
            } else {
                stringResource(R.string.dialog_clear_cache_body_no_bytes)
            }
        }

        StorageClear.ReadingProgress -> {
            stringResource(R.string.dialog_clear_progress_body)
        }
    }

    val warning = when (clear) {
        StorageClear.Downloads -> R.string.dialog_delete_downloads_body_warning
        StorageClear.ImageCache -> R.string.dialog_clear_cache_body_warning
        StorageClear.ReadingProgress -> R.string.dialog_clear_progress_body_warning
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.trackUserActivity(),
        title = { Text(stringResource(title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(body, style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = stringResource(R.string.action_clear),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
