package com.example.nhentai.ui.feature.settings.sections

import android.content.Context
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Brightness4
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.nhentai.R
import com.example.nhentai.data.preferences.AppLanguage
import com.example.nhentai.data.preferences.ReaderSettings
import com.example.nhentai.data.preferences.ThemeMode
import com.example.nhentai.data.preferences.ThemeSettings
import com.example.nhentai.ui.common.displayLabel
import com.example.nhentai.ui.feature.settings.components.SettingsDivider
import com.example.nhentai.ui.feature.settings.components.SettingsRow
import com.example.nhentai.ui.feature.settings.components.SettingsSection
import kotlin.math.roundToInt

/**
 * Preferences that change how the app looks and behaves.
 *
 * Grouped into Appearance & Theme, Display & Language, and Reading & Browsing so
 * related controls sit together instead of mixing visual styling with reader and
 * search behaviour.
 */
@Composable
fun PersonalizationSettingsSection(
    settings: ReaderSettings,
    theme: ThemeSettings,
    language: AppLanguage,
    onAccentChange: (Color) -> Unit,
    onThemeModeChange: (ThemeMode) -> Unit,
    onNeutralSurfacesChange: (Boolean) -> Unit,
    onRefreshRateChange: (Int) -> Unit,
    onLanguageChange: (AppLanguage) -> Unit,
    onPrefetchPageCountChange: (Int) -> Unit,
    onDimEnabledChange: (Boolean) -> Unit,
    onShowSearchFilterChange: (Boolean) -> Unit,
) {
    val supportedRefreshRates = rememberSupportedRefreshRates(theme.preferredRefreshRateHz)

    // 1. Appearance & Theme: macro light/dark mode -> accent palette -> surface tinting.
    SettingsSection(title = stringResource(R.string.settings_group_appearance)) {
        SettingsRow(
            title = stringResource(R.string.settings_appearance_title),
            description = stringResource(R.string.settings_appearance_desc),
            icon = Icons.Outlined.Brightness4,
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemeMode.entries.forEach { mode ->
                FilterChip(
                    selected = theme.mode == mode,
                    onClick = { onThemeModeChange(mode) },
                    label = {
                        Text(mode.displayLabel(), style = MaterialTheme.typography.labelLarge)
                    },
                )
            }
        }

        SettingsDivider()

        SettingsRow(
            title = stringResource(R.string.settings_accent_title),
            description = stringResource(R.string.settings_accent_desc),
            icon = Icons.Outlined.Palette,
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PresetAccents.forEach { color ->
                ColorSwatch(
                    color = color,
                    selected = color.toArgb() == theme.accent.toArgb(),
                    onClick = { onAccentChange(color) },
                )
            }
        }

        SettingsDivider()

        SettingsRow(
            title = stringResource(R.string.settings_neutral_title),
            description = stringResource(R.string.settings_neutral_desc),
            trailing = {
                Switch(
                    checked = theme.neutralSurfaces,
                    onCheckedChange = onNeutralSurfacesChange,
                )
            },
        )
    }

    // 2. Display & Language: hardware frame-rate preference and UI locale.
    SettingsSection(title = stringResource(R.string.settings_group_display_language)) {
        SettingsRow(
            title = stringResource(R.string.settings_refresh_rate_title),
            description = stringResource(R.string.settings_refresh_rate_desc),
            icon = Icons.Outlined.Speed,
        )

        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = theme.preferredRefreshRateHz == 0,
                onClick = { onRefreshRateChange(0) },
                label = {
                    Text(
                        text = stringResource(R.string.settings_refresh_rate_system),
                        style = MaterialTheme.typography.labelLarge,
                    )
                },
            )
            supportedRefreshRates.forEach { hz ->
                FilterChip(
                    selected = theme.preferredRefreshRateHz == hz,
                    onClick = { onRefreshRateChange(hz) },
                    label = {
                        Text(
                            text = stringResource(R.string.settings_refresh_rate_hz, hz),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    },
                )
            }
        }

        SettingsDivider()

        SettingsRow(
            title = stringResource(R.string.settings_language_title),
            description = stringResource(R.string.settings_language_desc),
            icon = Icons.Outlined.Translate,
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AppLanguage.entries.forEach { option ->
                FilterChip(
                    selected = language == option,
                    onClick = { onLanguageChange(option) },
                    label = {
                        Text(option.displayLabel(), style = MaterialTheme.typography.labelLarge)
                    },
                )
            }
        }
    }

    // 3. Reading & Browsing: reader comfort, page prefetching, and search filtering.
    SettingsSection(title = stringResource(R.string.settings_group_reading_browsing)) {
        SettingsRow(
            title = stringResource(R.string.settings_dim_title),
            description = stringResource(R.string.settings_dim_desc),
            icon = Icons.Outlined.DarkMode,
            trailing = {
                Switch(
                    checked = settings.dimEnabled,
                    onCheckedChange = onDimEnabledChange,
                )
            },
        )

        SettingsDivider()

        SettingsRow(
            title = stringResource(R.string.settings_prefetch_count_title),
            description = if (settings.prefetchPageCount == 0) {
                stringResource(R.string.settings_prefetch_count_off_desc)
            } else {
                stringResource(R.string.settings_prefetch_count_desc)
            },
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PREFETCH_OPTIONS.forEach { count ->
                FilterChip(
                    selected = settings.prefetchPageCount == count,
                    onClick = { onPrefetchPageCountChange(count) },
                    label = {
                        Text(
                            text = if (count == 0) {
                                stringResource(R.string.settings_prefetch_off)
                            } else {
                                count.toString()
                            },
                            style = MaterialTheme.typography.labelLarge,
                        )
                    },
                )
            }
        }

        SettingsDivider()

        SettingsRow(
            title = stringResource(R.string.settings_search_filter_title),
            description = stringResource(R.string.settings_search_filter_desc),
            icon = Icons.Outlined.FilterAlt,
            trailing = {
                Switch(
                    checked = settings.showSearchFilter,
                    onCheckedChange = onShowSearchFilterChange,
                )
            },
        )
    }
}

/**
 * Resolves sorted integer refresh rates (in Hz) supported by the active display
 * at its current physical resolution (`physicalWidth` x `physicalHeight`),
 * falling back to [DEFAULT_REFRESH_RATES] when enumeration is unavailable and
 * retaining [selectedHz] if it is not already present.
 */
@Composable
private fun rememberSupportedRefreshRates(selectedHz: Int): List<Int> {
    val context = LocalContext.current
    return remember(context, selectedHz) {
        val activeDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.display
        } else {
            @Suppress("DEPRECATION")
            (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay
        }
        val detected = if (activeDisplay != null) {
            val activeMode = activeDisplay.mode
            val sameResModes = activeDisplay.supportedModes.filter { mode ->
                mode.physicalWidth == activeMode.physicalWidth &&
                    mode.physicalHeight == activeMode.physicalHeight
            }
            val modes = sameResModes.ifEmpty { activeDisplay.supportedModes.toList() }
            modes.map { it.refreshRate.roundToInt() }
                .filter { it > 0 }
                .distinct()
                .sorted()
        } else {
            emptyList()
        }
        val base = detected.ifEmpty { DEFAULT_REFRESH_RATES }
        if (selectedHz > 0 && selectedHz !in base) {
            (base + selectedHz).sorted()
        } else {
            base
        }
    }
}

/** Page counts offered by the prefetch chips. Zero disables prefetching. */
private val PREFETCH_OPTIONS = listOf(0, 1, 2, 3)

/** Fallback refresh rates if display mode enumeration is unavailable. */
private val DEFAULT_REFRESH_RATES = listOf(60, 90, 120)
