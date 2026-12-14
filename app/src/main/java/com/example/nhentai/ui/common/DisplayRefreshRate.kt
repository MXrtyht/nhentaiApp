package com.example.nhentai.ui.common

import android.content.Context
import android.os.Build
import android.view.Display
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Resolves the [Display] associated with this [Context], falling back safely to
 * [WindowManager.defaultDisplay] when [Context.getDisplay] is unsupported (such
 * as inside a non-visual [android.content.ContextWrapper], Compose Preview, or
 * unit test environment).
 */
fun Context.findActiveDisplay(): Display? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val contextDisplay = runCatching { display }.getOrNull()
        if (contextDisplay != null) return contextDisplay
    }
    @Suppress("DEPRECATION")
    return (getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay
}

/**
 * Returns the display modes matching this display's current physical resolution
 * (`physicalWidth` x `physicalHeight`), or all [Display.getSupportedModes] if
 * none match.
 */
fun Display.sameResolutionModes(): List<Display.Mode> {
    val current = mode
    val sameRes = supportedModes.filter { candidate ->
        candidate.physicalWidth == current.physicalWidth &&
            candidate.physicalHeight == current.physicalHeight
    }
    return sameRes.ifEmpty { supportedModes.toList() }
}

/**
 * Returns the distinct, sorted positive integer refresh rates (in Hz) supported
 * at this display's current physical resolution.
 */
fun Display.supportedRefreshRatesHz(): List<Int> =
    sameResolutionModes()
        .map { it.refreshRate.roundToInt() }
        .filter { it > 0 }
        .distinct()
        .sorted()

/**
 * Resolves the effective refresh rate (in Hz) from [supportedRates] for a stored
 * [preferredHz] preference.
 *
 * Returns `0` when [preferredHz] `<= 0` (system default) or [supportedRates] is
 * empty. When [preferredHz] is not directly supported on the active panel (for
 * example, after restoring a backup from another device or switching displays),
 * picks the closest supported rate and breaks equidistant ties toward the higher
 * refresh rate so UI selection and window mode resolution stay consistent.
 */
fun resolveEffectiveRefreshRateHz(supportedRates: List<Int>, preferredHz: Int): Int {
    if (preferredHz <= 0 || supportedRates.isEmpty()) return 0
    return supportedRates.minWithOrNull(
        compareBy<Int> { abs(it - preferredHz) }
            .thenByDescending { it },
    ) ?: 0
}

/**
 * Resolved display refresh-rate policy for the active window.
 */
sealed interface RefreshRatePolicy {
    /** System-managed adaptive refresh rate (`preferredDisplayModeId = 0`). */
    data object SystemDefault : RefreshRatePolicy

    /**
     * Variable refresh rate: boosts to [peakHz] during touch or scroll activity,
     * then hands control back to the system after idle so the panel can drop
     * to its lowest refresh rate.
     */
    data class Variable(val peakHz: Int) : RefreshRatePolicy

    /**
     * Fixed refresh rate: pins the window continuously to [fixedHz] while in
     * the foreground without dropping on idle.
     */
    data class Fixed(val fixedHz: Int) : RefreshRatePolicy
}

/** Standard idle revert delay (ms) outside the reader (browsing grids, detail, settings). */
const val DEFAULT_IDLE_REVERT_DELAY_MS = 400L

/** Shortened idle revert delay (ms) inside the reader so static page viewing drops quickly. */
const val READER_IDLE_REVERT_DELAY_MS = 180L

/** Standard baseline refresh rate used when a panel exposes only a single high-Hz mode. */
const val BASELINE_LOW_REFRESH_RATE_HZ = 60f

/**
 * Resolves the inactivity delay (in milliseconds) before releasing a peak refresh-rate
 * lock back to system scheduling (`preferredDisplayModeId = 0`).
 */
fun resolveIdleRevertDelayMs(isReaderActive: Boolean): Long =
    if (isReaderActive) READER_IDLE_REVERT_DELAY_MS else DEFAULT_IDLE_REVERT_DELAY_MS

/**
 * Resolves the effective [RefreshRatePolicy] from [supportedRates], stored
 * [preferredHz], [idleDropEnabled], and whether the immersive reader is active.
 *
 * Boundary rules:
 * - Any `preferredHz <= 0` or empty [supportedRates] resolves to [RefreshRatePolicy.SystemDefault].
 * - Positive rates snap to the nearest supported rate (breaking equidistant ties toward
 *   higher Hz) and resolve to [RefreshRatePolicy.Variable] when [idleDropEnabled] is true,
 *   or when [isReaderActive] is true and the effective rate exceeds the panel's lowest
 *   supported rate (exempting the reader from continuous fixed high-Hz lock while keeping
 *   fixed lowest-rate gears such as 60 Hz pinned so the system scheduler cannot boost them
 *   up to 120 Hz on touch).
 * - Resolves to [RefreshRatePolicy.Fixed] when [idleDropEnabled] is false and either
 *   [isReaderActive] is false or [effectiveHz] is already at or below the panel's lowest
 *   supported refresh rate.
 */
fun resolveRefreshRatePolicy(
    supportedRates: List<Int>,
    preferredHz: Int,
    idleDropEnabled: Boolean,
    isReaderActive: Boolean = false,
): RefreshRatePolicy {
    val effectiveHz = resolveEffectiveRefreshRateHz(supportedRates, preferredHz)
    if (effectiveHz <= 0) return RefreshRatePolicy.SystemDefault
    val minRate = supportedRates.minOrNull()
    val canDropBelowEffective = if (minRate != null && minRate != effectiveHz) {
        effectiveHz > minRate
    } else {
        effectiveHz > BASELINE_LOW_REFRESH_RATE_HZ.roundToInt()
    }
    val effectiveIdleDropEnabled = idleDropEnabled || (isReaderActive && canDropBelowEffective)
    return if (effectiveIdleDropEnabled) {
        RefreshRatePolicy.Variable(peakHz = effectiveHz)
    } else {
        RefreshRatePolicy.Fixed(fixedHz = effectiveHz)
    }
}

/**
 * Returns true when the window should boost to [targetMode] on input and revert
 * to system scheduling (`preferredDisplayModeId = 0`) after idle.
 *
 * Returns false when neither [idleDropEnabled] nor [isReaderActive] allows idle drop
 * (Fixed mode outside the reader), when [targetMode] is null or system default
 * (`modeId == 0`), or when [targetMode] is already at or below the panel's lowest
 * supported refresh rate (e.g. Fixed 60 Hz stays pinned at 60 Hz even inside the reader
 * so the system scheduler cannot boost it up to 120 Hz on touch).
 */
fun shouldEnableDynamicIdleDrop(
    candidates: List<Display.Mode>,
    targetMode: Display.Mode?,
    idleDropEnabled: Boolean,
    baselineLowRefreshRateHz: Float = BASELINE_LOW_REFRESH_RATE_HZ,
    isReaderActive: Boolean = false,
): Boolean {
    val effectiveIdleDrop = idleDropEnabled || isReaderActive
    if (!effectiveIdleDrop || targetMode == null || targetMode.modeId == 0) return false
    val minMode = candidates.minByOrNull { it.refreshRate }
    val hasDistinctLowerMode = minMode != null && minMode.modeId != targetMode.modeId
    return if (hasDistinctLowerMode) {
        targetMode.refreshRate > minMode.refreshRate + 0.5f
    } else {
        targetMode.refreshRate > baselineLowRefreshRateHz + 0.5f
    }
}

/**
 * Picks the [Display.Mode] from [candidates] closest to [preferredHz], breaking
 * equidistant ties deterministically toward the higher refresh rate.
 */
fun resolveTargetDisplayMode(
    candidates: List<Display.Mode>,
    preferredHz: Int,
): Display.Mode? {
    if (preferredHz <= 0 || candidates.isEmpty()) return null
    val target = preferredHz.toFloat()
    return candidates.minWithOrNull(
        compareBy<Display.Mode> { abs(it.refreshRate - target) }
            .thenByDescending { it.refreshRate },
    )
}
