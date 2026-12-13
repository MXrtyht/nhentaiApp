package com.example.nhentai.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nhentai.data.preferences.ThemeMode
import com.example.nhentai.data.preferences.ThemePreferences
import com.example.nhentai.data.preferences.ThemeSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Exposes the theme to whatever needs to read or change it.
 *
 * # Scope is not a property of this class
 *
 * `@HiltViewModel` does not choose a scope; `hiltViewModel()` takes its
 * `ViewModelStoreOwner` from the nearest one in composition. `MainActivity` calls
 * it outside the `NavHost`, so that copy lives as long as the activity and is what
 * draws the theme above the navigation graph. A screen calling it inside a
 * destination gets a *second* instance scoped to that `NavBackStackEntry`.
 *
 * That is fine -- and it is why this class holds no state of its own to diverge.
 * The single source of truth is [ThemePreferences], which every instance reads and
 * writes. An accent change made on a settings screen reaches the activity's copy
 * because the DataStore emits, not because the two objects are one.
 *
 * Nothing here should be cached in a field for that reason: a value remembered
 * from [settings] would be this instance's view of a store the others also write.
 */
@HiltViewModel
class ThemeViewModel @Inject constructor(
    private val preferences: ThemePreferences,
) : ViewModel() {

    /**
     * The current theme.
     *
     * Eagerly collected rather than `WhileSubscribed`: the very first frame should
     * already use the user's accent, and a late switch would flash the default
     * colour on every launch.
     */
    val settings: StateFlow<ThemeSettings> = preferences.settings
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = ThemeSettings(),
        )

    fun setAccent(color: Color) {
        viewModelScope.launch { preferences.setAccent(color) }
    }

    fun setMode(mode: ThemeMode) {
        viewModelScope.launch { preferences.setMode(mode) }
    }

    fun setNeutralSurfaces(enabled: Boolean) {
        viewModelScope.launch { preferences.setNeutralSurfaces(enabled) }
    }

    fun setVariableRefreshRateHz(hz: Int) {
        viewModelScope.launch { preferences.setVariableRefreshRateHz(hz) }
    }

    fun setFixedRefreshRateHz(hz: Int) {
        viewModelScope.launch { preferences.setFixedRefreshRateHz(hz) }
    }
}
