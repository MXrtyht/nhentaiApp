package com.example.nhentai

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.view.Display
import android.view.MotionEvent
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.nhentai.data.preferences.ReaderPreferences
import com.example.nhentai.data.storage.ArchiveThumbnailCache
import com.example.nhentai.ui.NhentaiApp
import com.example.nhentai.ui.common.BASELINE_LOW_REFRESH_RATE_HZ
import com.example.nhentai.ui.common.LanguageViewModel
import com.example.nhentai.ui.common.LocalAppLanguage
import com.example.nhentai.ui.common.LocalReaderRefreshRateScope
import com.example.nhentai.ui.common.ReaderRefreshRateScope
import com.example.nhentai.ui.common.findActiveDisplay
import com.example.nhentai.ui.common.resolveIdleRevertDelayMs
import com.example.nhentai.ui.common.resolveTargetDisplayMode
import com.example.nhentai.ui.common.sameResolutionModes
import com.example.nhentai.ui.common.shouldEnableDynamicIdleDrop
import com.example.nhentai.ui.feature.reader.ArchiveReader
import com.example.nhentai.ui.theme.NhentaiTheme
import com.example.nhentai.ui.theme.ProvideLocalizedResources
import com.example.nhentai.ui.theme.ThemeViewModel
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
 * Also manages window display refresh-rate scheduling across variable and fixed
 * modes: boosts to the preferred rate during touch/scroll activity and hands
 * scheduling back to the system after inactivity when idle drop is active (or
 * while the immersive reader is active via [ReaderRefreshRateScope]), restores the
 * requested mode on [onResume], and re-evaluates modes across multi-display,
 * foldable, and resolution changes via [DisplayManager.DisplayListener] and
 * [onConfigurationChanged].
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var archiveThumbnails: ArchiveThumbnailCache
    @Inject lateinit var readerPreferences: ReaderPreferences

    private var latestPreferredRefreshRateHz: Int = 0
    private var latestIdleRefreshRateDropEnabled: Boolean = true
    private var isReaderActive: Boolean = false
    private var activeModeId: Int = SYSTEM_DEFAULT_MODE_ID
    private var lastAppliedModeId: Int = UNKNOWN_MODE_ID
    private var isDynamicIdleDropActive: Boolean = false
    private var idleRevertJob: Job? = null
    private var idleRevertDelayMs = -1L
    private var lastUserInteractionNanos = 0L
    private var lastDisplayConfigSnapshot: DisplayConfigSnapshot? = null

    private val readerRefreshRateScope = ReaderRefreshRateScope { active ->
        if (isReaderActive != active) {
            isReaderActive = active
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                configureRefreshRate(
                    targetHz = latestPreferredRefreshRateHz,
                    idleDropEnabled = latestIdleRefreshRateDropEnabled,
                )
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) =
            refreshDisplayModeIfConfigurationChanged(displayId)

        override fun onDisplayRemoved(displayId: Int) = Unit

        override fun onDisplayChanged(displayId: Int) =
            refreshDisplayModeIfConfigurationChanged(displayId)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Edge to edge with both system bars fully transparent.
        // `enableEdgeToEdge()` defaults the navigation bar to a scrim so the
        // gesture handle stays visible, which read as a grey band around the pill,
        // and the status bar is kept clear as well.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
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

            LaunchedEffect(
                themeSettings.preferredRefreshRateHz,
                themeSettings.idleRefreshRateDropEnabled,
            ) {
                latestPreferredRefreshRateHz = themeSettings.preferredRefreshRateHz
                latestIdleRefreshRateDropEnabled = themeSettings.idleRefreshRateDropEnabled
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    configureRefreshRate(
                        targetHz = themeSettings.preferredRefreshRateHz,
                        idleDropEnabled = themeSettings.idleRefreshRateDropEnabled,
                    )
                }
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
                LocalReaderRefreshRateScope provides readerRefreshRateScope,
            ) {
                ProvideLocalizedResources {
                    NhentaiTheme(settings = themeSettings) {
                        val archive = intent.data
                        if (intent.action == Intent.ACTION_VIEW && archive != null) {
                            ArchiveReader(archive, readerPreferences, archiveThumbnails)
                        } else {
                            NhentaiApp(onUserActivity = ::notifyUserInteraction)
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (getSystemService(DISPLAY_SERVICE) as? DisplayManager)?.registerDisplayListener(
            displayListener,
            null,
        )
    }

    override fun onResume() {
        super.onResume()
        lastAppliedModeId = UNKNOWN_MODE_ID
        configureRefreshRate(
            targetHz = latestPreferredRefreshRateHz,
            idleDropEnabled = latestIdleRefreshRateDropEnabled,
        )
    }

    override fun onPause() {
        isDynamicIdleDropActive = false
        idleRevertDelayMs = -1L
        idleRevertJob?.cancel()
        idleRevertJob = null
        applyDisplayModeId(SYSTEM_DEFAULT_MODE_ID)
        super.onPause()
    }

    override fun onStop() {
        (getSystemService(DISPLAY_SERVICE) as? DisplayManager)?.unregisterDisplayListener(
            displayListener,
        )
        super.onStop()
    }

    /**
     * Re-evaluates display refresh-rate modes when configuration changes (such as
     * foldable posture or resolution switches) do not emit a matching
     * [DisplayManager.DisplayListener.onDisplayChanged] callback first.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshDisplayModeIfConfigurationChanged()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_POINTER_UP,
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL,
            -> notifyUserInteraction()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_SCROLL) {
            notifyUserInteraction()
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    /**
     * Boosts the window to [activeModeId] on touch or scroll activity and
     * hands refresh-rate scheduling back to the system (`preferredDisplayModeId = 0`)
     * once input and inertial scrolling settle, allowing both LTPS (60 Hz) and
     * LTPO (down to 1 Hz) panels to drop to their lowest idle rate.
     *
     * Inside the reader ([isReaderActive]), the idle revert delay is shortened
     * to [com.example.nhentai.ui.common.READER_IDLE_REVERT_DELAY_MS] so static
     * page viewing yields back to low refresh rate promptly after each turn/zoom.
     */
    private fun notifyUserInteraction() {
        if (!isDynamicIdleDropActive || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            return
        }
        lastUserInteractionNanos = System.nanoTime()
        applyDisplayModeId(activeModeId)

        val delayMs = resolveIdleRevertDelayMs(isReaderActive = isReaderActive)
        // Touch moves arrive at display frequency. Updating a timestamp is cheap;
        // cancelling and relaunching the revert job on every move was not. The
        // single loop wakes at the deadline, re-reads the timestamp, and only
        // reverts after the configured idle window has actually elapsed. A policy
        // change (reader enter/leave) replaces the loop so the new delay applies.
        if (idleRevertJob?.isActive == true && idleRevertDelayMs == delayMs) return

        idleRevertJob?.cancel()
        idleRevertDelayMs = delayMs
        idleRevertJob = lifecycleScope.launch {
            while (true) {
                val requiredDelayMs = resolveIdleRevertDelayMs(isReaderActive = isReaderActive)
                val elapsedMs = (System.nanoTime() - lastUserInteractionNanos) / 1_000_000
                val remainingMs = requiredDelayMs - elapsedMs
                if (remainingMs <= 0L) break
                delay(remainingMs)
            }
            if (isDynamicIdleDropActive) {
                applyDisplayModeId(SYSTEM_DEFAULT_MODE_ID)
            }
            idleRevertJob = null
        }
    }

    /**
     * Re-applies the active refresh-rate policy whenever the current display's
     * mode list or resolution snapshot changes. When [changedDisplayId] is omitted
     * (via [onConfigurationChanged]) or the active display ID itself switched,
     * the snapshot comparison still runs unconditionally.
     */
    private fun refreshDisplayModeIfConfigurationChanged(changedDisplayId: Int? = null) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val activeDisplay = findActiveDisplay() ?: return
        if (
            changedDisplayId != null &&
            changedDisplayId != activeDisplay.displayId &&
            lastDisplayConfigSnapshot?.displayId == activeDisplay.displayId
        ) {
            return
        }
        val snapshot = activeDisplay.toConfigSnapshot()
        if (snapshot == lastDisplayConfigSnapshot) return
        lastDisplayConfigSnapshot = snapshot
        configureRefreshRate(
            targetHz = latestPreferredRefreshRateHz,
            idleDropEnabled = latestIdleRefreshRateDropEnabled,
        )
    }

    /**
     * Resolves the active display mode matching [targetHz] at the active
     * display's current physical resolution (`physicalWidth` x `physicalHeight`),
     * or sets `preferredDisplayModeId = 0` when [targetHz] `<= 0` so the system
     * manages refresh-rate scheduling full-time.
     *
     * When [idleDropEnabled] is false and [isReaderActive] is false, pins the
     * window to [activeModeId] continuously (fixed refresh rate); when either
     * [idleDropEnabled] or [isReaderActive] is true, boosts on input and reverts
     * to `preferredDisplayModeId = 0` after the active screen's inactivity delay.
     */
    private fun configureRefreshRate(targetHz: Int, idleDropEnabled: Boolean) {
        val activeDisplay = findActiveDisplay() ?: return
        lastDisplayConfigSnapshot = activeDisplay.toConfigSnapshot()

        if (targetHz <= 0) {
            activeModeId = SYSTEM_DEFAULT_MODE_ID
            isDynamicIdleDropActive = false
            idleRevertJob?.cancel()
            idleRevertJob = null
            applyDisplayModeId(SYSTEM_DEFAULT_MODE_ID)
            return
        }

        val candidates = activeDisplay.sameResolutionModes()
        val targetMode = resolveTargetDisplayMode(candidates, targetHz)
        val resolvedActiveId = targetMode?.modeId ?: SYSTEM_DEFAULT_MODE_ID
        val shouldDynamicallyDrop = shouldEnableDynamicIdleDrop(
            candidates = candidates,
            targetMode = targetMode,
            idleDropEnabled = idleDropEnabled,
            baselineLowRefreshRateHz = BASELINE_LOW_REFRESH_RATE_HZ,
            isReaderActive = isReaderActive,
        )

        activeModeId = resolvedActiveId
        isDynamicIdleDropActive = shouldDynamicallyDrop

        if (shouldDynamicallyDrop) {
            notifyUserInteraction()
        } else {
            idleRevertJob?.cancel()
            idleRevertJob = null
            applyDisplayModeId(activeModeId)
        }
    }

    private fun applyDisplayModeId(targetModeId: Int) {
        if (lastAppliedModeId == targetModeId) return
        val params = window.attributes
        if (params.preferredDisplayModeId != targetModeId) {
            params.preferredDisplayModeId = targetModeId
            window.attributes = params
        }
        lastAppliedModeId = targetModeId
    }

    private data class DisplayConfigSnapshot(
        val displayId: Int,
        val physicalWidth: Int,
        val physicalHeight: Int,
        val modeIds: List<Int>,
    )

    private fun Display.toConfigSnapshot(): DisplayConfigSnapshot = DisplayConfigSnapshot(
        displayId = displayId,
        physicalWidth = mode.physicalWidth,
        physicalHeight = mode.physicalHeight,
        modeIds = supportedModes.map { it.modeId }.sorted(),
    )

    private companion object {
        /** Requests system-managed dynamic refresh-rate scheduling. */
        const val SYSTEM_DEFAULT_MODE_ID = 0
        const val UNKNOWN_MODE_ID = -1
    }
}
