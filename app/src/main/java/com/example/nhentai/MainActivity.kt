package com.example.nhentai

import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nhentai.ui.NhentaiApp
import com.example.nhentai.ui.common.LanguageViewModel
import com.example.nhentai.ui.common.LocalAppLanguage
import com.example.nhentai.ui.theme.NhentaiTheme
import com.example.nhentai.ui.theme.ProvideLocalizedResources
import com.example.nhentai.ui.theme.ThemeViewModel
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import kotlin.math.abs

/**
 * Single activity host. Navigation destinations live in [NhentaiApp].
 *
 * Edge-to-edge with transparent system bars, and the theme opts into drawing
 * under display cutouts, so the content uses the whole panel.
 *
 * Back handling lives entirely in Compose: the predictive-back *window* animation
 * would otherwise play on the gesture and hide the navigation transition, which
 * is why the app does not opt into `OnBackInvokedCallback` at the activity level.
 * Instead the gesture is routed to Compose's back dispatcher, where the NavHost's
 * fade runs.
 *
 * Also applies the user's preferred display refresh rate to the window both
 * whenever the preference changes and on [onResume] (so returning from system
 * settings or background restores the requested mode).
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private var latestPreferredRefreshRateHz: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        // Edge to edge, with a different treatment per bar.
        //
        // Navigation bar: fully transparent. `enableEdgeToEdge()` defaults it to a
        // scrim so the gesture handle stays visible, but that read as a grey band
        // around the pill.
        //
        // Status bar: a light scrim. Content scrolls underneath it, and with no
        // scrim at all the clock sits directly on artwork.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                // A faint scrim rather than fully clear: content scrolls underneath
                // the bar, and without it the clock and battery sit directly on
                // artwork and become unreadable. Light enough to still read as
                // "the content is behind here".
                STATUS_BAR_SCRIM,
                STATUS_BAR_SCRIM,
            ),
            navigationBarStyle = SystemBarStyle.auto(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
            ),
        )
        super.onCreate(savedInstanceState)
        setContent {
            // The theme sits above the navigation graph, not inside a screen: an
            // accent change has to apply to every screen at once, including the
            // one currently on top.
            val themeViewModel: ThemeViewModel = hiltViewModel()
            val themeSettings by themeViewModel.settings.collectAsStateWithLifecycle()

            LaunchedEffect(themeSettings.preferredRefreshRateHz) {
                latestPreferredRefreshRateHz = themeSettings.preferredRefreshRateHz
                applyPreferredRefreshRate(themeSettings.preferredRefreshRateHz)
            }

            // The language lives here for the same reason, and one more.
            //
            // This activity is a plain `ComponentActivity`, so `AppCompatDelegate`
            // is not in play and cannot switch locales for it. What Compose's
            // `stringResource` actually reads is the locale inside
            // `LocalConfiguration`, so the locale is overridden there instead --
            // one value tree, no activity recreation, and every `stringResource`
            // below it resolves against the chosen language.
            val languageViewModel: LanguageViewModel = hiltViewModel()
            val language by languageViewModel.language.collectAsStateWithLifecycle()

            val baseConfiguration = LocalConfiguration.current

            // Both the configuration *and* the resources have to be re-provided:
            // `stringResource` looks the locale up in the resources, so the
            // configuration alone changes nothing visible. See
            // [ProvideLocalizedResources] for the two dead ends this avoids.
            val configuration = remember(language, baseConfiguration) {
                Configuration(baseConfiguration).apply {
                    setLocale(Locale.forLanguageTag(language.tag))
                }
            }

            CompositionLocalProvider(
                LocalAppLanguage provides language,
                LocalConfiguration provides configuration,
            ) {
                ProvideLocalizedResources {
                    NhentaiTheme(settings = themeSettings) {
                        NhentaiApp()
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        applyPreferredRefreshRate(latestPreferredRefreshRateHz)
    }

    /**
     * Requests a window display mode matching [targetHz] at the active display's
     * current physical resolution (`physicalWidth` x `physicalHeight`), or sets
     * `preferredDisplayModeId = 0` when [targetHz] `<= 0` so the system resumes
     * default dynamic refresh-rate scheduling.
     */
    private fun applyPreferredRefreshRate(targetHz: Int) {
        val activeDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay
        } ?: return

        val targetModeId = if (targetHz <= 0) {
            0
        } else {
            val activeMode = activeDisplay.mode
            val sameResolutionModes = activeDisplay.supportedModes.filter { mode ->
                mode.physicalWidth == activeMode.physicalWidth &&
                    mode.physicalHeight == activeMode.physicalHeight
            }
            val candidates = sameResolutionModes.ifEmpty {
                activeDisplay.supportedModes.toList()
            }
            candidates
                .minByOrNull { abs(it.refreshRate - targetHz.toFloat()) }
                ?.modeId
                ?: 0
        }

        val params = window.attributes
        if (params.preferredDisplayModeId != targetModeId) {
            params.preferredDisplayModeId = targetModeId
            window.attributes = params
        }
    }

    private companion object {
        /**
         * 45% black scrim over the status bar.
         *
         * Content scrolls underneath the bar, so a scrim is what keeps the clock
         * and battery readable over arbitrary artwork. 45% is dark enough to
         * guarantee contrast on light covers while still showing that there is
         * content behind it.
         */
        val STATUS_BAR_SCRIM = Color.argb(115, 0, 0, 0)
    }
}
