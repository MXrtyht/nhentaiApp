package com.example.nhentai.ui.feature.settings.sections

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Brightness4
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.nhentai.R
import com.example.nhentai.data.preferences.AppLanguage
import com.example.nhentai.data.preferences.ReaderSettings
import com.example.nhentai.data.preferences.ThemeMode
import com.example.nhentai.data.preferences.ThemeSettings
import com.example.nhentai.ui.common.RefreshRatePolicy
import com.example.nhentai.ui.common.displayLabel
import com.example.nhentai.ui.common.findActiveDisplay
import com.example.nhentai.ui.common.resolveRefreshRatePolicy
import com.example.nhentai.ui.common.supportedRefreshRatesHz
import com.example.nhentai.ui.feature.settings.components.SettingsDivider
import com.example.nhentai.ui.feature.settings.components.SettingsRow
import com.example.nhentai.ui.feature.settings.components.SettingsSection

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
    onVariableRefreshRateChange: (Int) -> Unit,
    onFixedRefreshRateChange: (Int) -> Unit,
    onLanguageChange: (AppLanguage) -> Unit,
    onPrefetchPageCountChange: (Int) -> Unit,
    onOverviewColumnsChange: (List<Int>) -> Unit,
    onDimEnabledChange: (Boolean) -> Unit,
    onShowSearchFilterChange: (Boolean) -> Unit,
) {
    val supportedRefreshRates = rememberSupportedRefreshRates()
    val refreshPolicy = resolveRefreshRatePolicy(
        supportedRates = supportedRefreshRates,
        preferredHz = theme.preferredRefreshRateHz,
        idleDropEnabled = theme.idleRefreshRateDropEnabled,
    )
    val selectedVariableHz: Int? = when (refreshPolicy) {
        RefreshRatePolicy.SystemDefault -> 0
        is RefreshRatePolicy.Variable -> refreshPolicy.peakHz
        is RefreshRatePolicy.Fixed -> null
    }
    val selectedFixedHz: Int = when (refreshPolicy) {
        RefreshRatePolicy.SystemDefault, is RefreshRatePolicy.Variable -> 0
        is RefreshRatePolicy.Fixed -> refreshPolicy.fixedHz
    }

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

    // 2. Display & Language: variable/fixed hardware frame-rate gears and UI locale.
    SettingsSection(title = stringResource(R.string.settings_group_display_language)) {
        // Single-mode > 60 Hz LTPO panels can still drop to lower refresh rates via
        // preferredDisplayModeId = 0; only single-mode <= 60 Hz panels lack idle drop.
        val isSingleStandardRate = supportedRefreshRates.size <= 1 &&
            (supportedRefreshRates.firstOrNull() ?: 0) <= 60
        SettingsRow(
            title = stringResource(R.string.settings_refresh_rate_variable_title),
            description = if (isSingleStandardRate) {
                stringResource(R.string.settings_refresh_rate_variable_single_rate_desc)
            } else {
                stringResource(R.string.settings_refresh_rate_variable_desc)
            },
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
                selected = selectedVariableHz == 0,
                onClick = {
                    if (selectedVariableHz != 0) onVariableRefreshRateChange(0)
                },
                label = {
                    Text(
                        text = stringResource(R.string.settings_refresh_rate_system),
                        style = MaterialTheme.typography.labelLarge,
                    )
                },
            )
            supportedRefreshRates.forEach { hz ->
                FilterChip(
                    selected = selectedVariableHz == hz,
                    onClick = {
                        if (selectedVariableHz != hz) onVariableRefreshRateChange(hz)
                    },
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
            title = stringResource(R.string.settings_refresh_rate_fixed_title),
            description = if (selectedFixedHz > 0) {
                stringResource(R.string.settings_refresh_rate_fixed_active_desc, selectedFixedHz)
            } else {
                stringResource(R.string.settings_refresh_rate_fixed_desc)
            },
            icon = Icons.Outlined.Lock,
        )

        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = selectedFixedHz == 0,
                onClick = {
                    if (selectedFixedHz != 0) onFixedRefreshRateChange(0)
                },
                label = {
                    Text(
                        text = stringResource(R.string.settings_refresh_rate_fixed_off),
                        style = MaterialTheme.typography.labelLarge,
                    )
                },
            )
            supportedRefreshRates.forEach { hz ->
                FilterChip(
                    selected = selectedFixedHz == hz,
                    onClick = {
                        if (selectedFixedHz != hz) onFixedRefreshRateChange(hz)
                    },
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

        OverviewColumnsSetting(settings.overviewColumns, onOverviewColumnsChange)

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
 * updating dynamically on display/configuration changes and falling back to
 * [DEFAULT_REFRESH_RATES] when enumeration is unavailable.
 */
@Composable
private fun rememberSupportedRefreshRates(): List<Int> {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    var displayChangeTick by remember { mutableIntStateOf(0) }

    DisposableEffect(context) {
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        if (displayManager == null) {
            onDispose { }
        } else {
            val listener = object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) {
                    displayChangeTick++
                }

                override fun onDisplayRemoved(displayId: Int) {
                    displayChangeTick++
                }

                override fun onDisplayChanged(displayId: Int) {
                    displayChangeTick++
                }
            }
            displayManager.registerDisplayListener(
                listener,
                Handler(Looper.getMainLooper()),
            )
            onDispose {
                displayManager.unregisterDisplayListener(listener)
            }
        }
    }

    return remember(context, configuration, displayChangeTick) {
        context.findActiveDisplay()
            ?.supportedRefreshRatesHz()
            ?.ifEmpty { DEFAULT_REFRESH_RATES }
            ?: DEFAULT_REFRESH_RATES
    }
}

/** Page counts offered by the prefetch chips. Zero disables prefetching. */
private val PREFETCH_OPTIONS = listOf(0, 1, 2, 3)

/** Fallback refresh rates if display mode enumeration is unavailable. */
private val DEFAULT_REFRESH_RATES = listOf(60, 90, 120)
