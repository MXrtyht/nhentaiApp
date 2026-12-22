package com.example.nhentai.data.preferences

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.nhentai.ui.theme.DefaultAccent
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** One DataStore instance per process, as the delegate requires. */
private val Context.themeDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "theme_preferences",
)

/** How the app chooses light or dark. */
enum class ThemeMode {
    /** Follow the device setting. */
    System,
    Light,
    Dark,
    ;

    val label: String
        get() = when (this) {
            System -> "System"
            Light -> "Light"
            Dark -> "Dark"
        }

    companion object {
        fun fromName(name: String?): ThemeMode =
            entries.firstOrNull { it.name == name } ?: System
    }
}

/** Everything the theme needs to build a colour scheme. */
data class ThemeSettings(
    /** The colour everything else is derived from. */
    val accent: Color = DefaultAccent,
    val mode: ThemeMode = ThemeMode.System,
    /**
     * True to keep surfaces untinted.
     *
     * Off by default: a slight wash of the accent is what makes a picked colour
     * feel like it belongs to the app rather than being painted on top of it.
     */
    val neutralSurfaces: Boolean = false,
    /**
     * Preferred display refresh rate in Hz, or `0` to follow the system default.
     */
    val preferredRefreshRateHz: Int = 0,
    /**
     * True to drop to the display's lowest supported refresh rate shortly after
     * scrolling or touch activity stops when a custom [preferredRefreshRateHz] is active;
     * false to keep [preferredRefreshRateHz] locked continuously (fixed refresh rate).
     */
    val idleRefreshRateDropEnabled: Boolean = true,
) {
    /** True when a non-zero fixed refresh rate gear is locked without idle drop. */
    val isFixedRefreshRate: Boolean
        get() = preferredRefreshRateHz > 0 && !idleRefreshRateDropEnabled
}

/**
 * Stores the user's theme and display preferences: [ThemeSettings.accent],
 * [ThemeSettings.mode], [ThemeSettings.neutralSurfaces],
 * [ThemeSettings.preferredRefreshRateHz], and
 * [ThemeSettings.idleRefreshRateDropEnabled].
 *
 * The full Material colour scheme is still derived from those inputs on each
 * composition rather than persisted directly, so palette algorithm updates take
 * effect immediately without migrating stored files.
 */
@Singleton
class ThemePreferences @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val dataStore = context.themeDataStore

    val settings: Flow<ThemeSettings> = dataStore.data
        .catch { throwable ->
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { prefs ->
            val rawHz = (prefs[KEY_REFRESH_RATE_HZ] ?: 0).coerceAtLeast(0)
            val rawIdleDrop = prefs[KEY_IDLE_REFRESH_RATE_DROP] ?: true
            ThemeSettings(
                accent = prefs[KEY_ACCENT]
                    ?.let { Color(it) }
                    ?: DefaultAccent,
                mode = ThemeMode.fromName(prefs[KEY_MODE]),
                neutralSurfaces = prefs[KEY_NEUTRAL_SURFACES] ?: false,
                preferredRefreshRateHz = rawHz,
                idleRefreshRateDropEnabled = if (rawHz == 0) true else rawIdleDrop,
            )
        }
        .distinctUntilChanged()

    suspend fun setAccent(color: Color) {
        dataStore.edit { it[KEY_ACCENT] = color.toArgb() }
    }

    suspend fun setMode(mode: ThemeMode) {
        dataStore.edit { it[KEY_MODE] = mode.name }
    }

    suspend fun setNeutralSurfaces(enabled: Boolean) {
        dataStore.edit { it[KEY_NEUTRAL_SURFACES] = enabled }
    }

    /**
     * Selects a variable refresh-rate gear: `0` for system default, or a positive
     * peak refresh rate in Hz that drops back to the panel's lowest rate when idle.
     */
    suspend fun setVariableRefreshRateHz(hz: Int) {
        val clamped = hz.coerceAtLeast(0)
        dataStore.edit { prefs ->
            prefs[KEY_REFRESH_RATE_HZ] = clamped
            prefs[KEY_IDLE_REFRESH_RATE_DROP] = true
        }
    }

    /**
     * Selects a fixed refresh-rate gear: `hz > 0` locks the window continuously to
     * that rate without idle drop; `hz <= 0` turns fixed refresh rate off and
     * returns to system default variable scheduling.
     */
    suspend fun setFixedRefreshRateHz(hz: Int) {
        val clamped = hz.coerceAtLeast(0)
        dataStore.edit { prefs ->
            prefs[KEY_REFRESH_RATE_HZ] = clamped
            prefs[KEY_IDLE_REFRESH_RATE_DROP] = clamped == 0
        }
    }

    private companion object {
        val KEY_ACCENT = intPreferencesKey("accent_argb")
        val KEY_MODE = stringPreferencesKey("theme_mode")
        val KEY_NEUTRAL_SURFACES = booleanPreferencesKey("neutral_surfaces")
        val KEY_REFRESH_RATE_HZ = intPreferencesKey("preferred_refresh_rate_hz")
        val KEY_IDLE_REFRESH_RATE_DROP = booleanPreferencesKey("idle_refresh_rate_drop_enabled")
    }
}
