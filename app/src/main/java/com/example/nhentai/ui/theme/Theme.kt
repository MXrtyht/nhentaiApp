package com.example.nhentai.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.example.nhentai.data.preferences.ThemeMode
import com.example.nhentai.data.preferences.ThemeSettings

/**
 * The app's theme.
 *
 * Every screen is wrapped in this, and its colours come from one accent colour the
 * user picks. Nothing here reads the store directly -- the caller passes the
 * settings in, so a preview can render any theme without touching DataStore.
 *
 * Also synchronises the host window's status-bar icon contrast with the resolved
 * [darkTheme] (handling manual [ThemeMode.Light] / [ThemeMode.Dark] overrides as
 * well as [ThemeMode.System]), unless a destination such as the reader claims a
 * dark-icon override via [LocalStatusBarAppearanceScope].
 */
@Composable
fun NhentaiTheme(
    settings: ThemeSettings = ThemeSettings(),
    darkTheme: Boolean = when (settings.mode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    },
    content: @Composable () -> Unit,
) {
    val statusBarScope = remember { StatusBarAppearanceScope() }

    StatusBarIconAppearanceEffect(
        darkTheme = darkTheme,
        statusBarScope = statusBarScope,
    )

    CompositionLocalProvider(LocalStatusBarAppearanceScope provides statusBarScope) {
        MaterialTheme(
            colorScheme = colorSchemeFor(
                accent = settings.accent,
                dark = darkTheme,
                neutralSurfaces = settings.neutralSurfaces,
            ),
            typography = NhentaiTypography,
            content = content,
        )
    }
}

/**
 * Coordinates window status-bar icon contrast between the active app theme and
 * destinations that require dark (black) status-bar text and icons (such as the
 * reader).
 *
 * Uses a reference count rather than a raw boolean so overlapping enter/exit
 * transitions in `NavHost` never drop an active override prematurely. On exit,
 * [StatusBarIconAppearanceEffect] re-derives the status-bar style from the live
 * `darkTheme` instead of restoring a stale pre-entry snapshot.
 */
@Stable
class StatusBarAppearanceScope {
    private var darkIconClaims by mutableIntStateOf(0)

    val hasDarkIconOverride: Boolean
        get() = darkIconClaims > 0

    /** Forces dark (black) status-bar text and icons while the caller is composed. */
    @Composable
    fun ForceDarkIconsWhileComposed() {
        DisposableEffect(this) {
            acquireDarkIconOverride()
            onDispose { releaseDarkIconOverride() }
        }
    }

    internal fun acquireDarkIconOverride() {
        darkIconClaims++
    }

    internal fun releaseDarkIconOverride() {
        if (darkIconClaims > 0) {
            darkIconClaims--
        }
    }
}

/**
 * Root-provided status-bar appearance scope. Provided by [NhentaiTheme] and claimed
 * by destinations such as [com.example.nhentai.ui.feature.reader.ReaderRoute].
 */
val LocalStatusBarAppearanceScope = staticCompositionLocalOf { StatusBarAppearanceScope() }

/**
 * Returns the value for `WindowInsetsControllerCompat.isAppearanceLightStatusBars`.
 *
 * Android names the *background*, not the ink: `true` draws dark/black icons and
 * text (for light theme surfaces and comic pages), while `false` draws light/white
 * icons and text (for dark theme surfaces).
 */
internal fun resolveLightStatusBarAppearance(
    darkTheme: Boolean,
    forceDarkIcons: Boolean,
): Boolean = forceDarkIcons || !darkTheme

@Composable
private fun StatusBarIconAppearanceEffect(
    darkTheme: Boolean,
    statusBarScope: StatusBarAppearanceScope,
) {
    val view = LocalView.current
    if (view.isInEditMode) return

    // Read the claim count here (not in NhentaiTheme) and collapse it via derivedStateOf
    // so entering/exiting the reader in light theme or overlapping transitions never
    // recompose NhentaiTheme or this effect when the resolved boolean is unchanged.
    val lightStatusBars by remember(darkTheme, statusBarScope) {
        derivedStateOf {
            resolveLightStatusBarAppearance(
                darkTheme = darkTheme,
                forceDarkIcons = statusBarScope.hasDarkIconOverride,
            )
        }
    }

    // Keyed on (view, lightStatusBars) so unrelated recompositions never look up the
    // window controller; DisposableEffect applies synchronously on commit (avoiding
    // a one-frame icon flash compared to LaunchedEffect).
    DisposableEffect(view, lightStatusBars) {
        val window = view.context.findActivity()?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, view)
            if (controller.isAppearanceLightStatusBars != lightStatusBars) {
                controller.isAppearanceLightStatusBars = lightStatusBars
            }
        }
        onDispose {}
    }
}

/**
 * Unwraps [ContextWrapper] chains (such as in-app locale or theme wrappers around
 * `LocalView.current.context`) to locate the hosting [Activity] window.
 */
internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext?.takeIf { it !== this }?.findActivity()
    else -> null
}

/**
 * Builds the scheme for an accent, cached so recomposition does not re-derive it.
 *
 * The derivation is a binary search per colour role -- cheap, but not something to
 * repeat on every one of the many recompositions a scroll produces.
 */
@Composable
fun colorSchemeFor(
    accent: Color,
    dark: Boolean,
    neutralSurfaces: Boolean,
) = androidx.compose.runtime.remember(accent, dark, neutralSurfaces) {
    if (dark) {
        AccentPalette.dark(accent, neutralSurfaces)
    } else {
        AccentPalette.light(accent, neutralSurfaces)
    }
}
