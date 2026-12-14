package com.example.nhentai.ui.common

import android.view.Display
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayRefreshRateTest {

    @Test
    fun `resolveEffectiveRefreshRateHz returns 0 for system default or empty rates`() {
        assertEquals(0, resolveEffectiveRefreshRateHz(listOf(60, 120), preferredHz = 0))
        assertEquals(0, resolveEffectiveRefreshRateHz(listOf(60, 120), preferredHz = -1))
        assertEquals(0, resolveEffectiveRefreshRateHz(emptyList(), preferredHz = 120))
    }

    @Test
    fun `resolveEffectiveRefreshRateHz preserves exact match when supported`() {
        assertEquals(60, resolveEffectiveRefreshRateHz(listOf(60, 90, 120), preferredHz = 60))
        assertEquals(90, resolveEffectiveRefreshRateHz(listOf(60, 90, 120), preferredHz = 90))
        assertEquals(120, resolveEffectiveRefreshRateHz(listOf(60, 90, 120), preferredHz = 120))
    }

    @Test
    fun `resolveEffectiveRefreshRateHz picks nearest rate and breaks ties toward higher Hz`() {
        // 90 Hz restored onto a [60, 120] panel is equidistant (30 Hz) and must round up to 120 Hz.
        assertEquals(120, resolveEffectiveRefreshRateHz(listOf(60, 120), preferredHz = 90))
        assertEquals(60, resolveEffectiveRefreshRateHz(listOf(60, 120), preferredHz = 75))
        assertEquals(120, resolveEffectiveRefreshRateHz(listOf(60, 120), preferredHz = 144))
    }

    @Test
    fun `resolveRefreshRatePolicy distinguishes SystemDefault, Variable, and Fixed modes`() {
        val rates = listOf(60, 90, 120)

        assertEquals(
            RefreshRatePolicy.SystemDefault,
            resolveRefreshRatePolicy(rates, preferredHz = 0, idleDropEnabled = true),
        )
        // Boundary: preferredHz == 0 always resolves to SystemDefault even if idleDropEnabled is false.
        assertEquals(
            RefreshRatePolicy.SystemDefault,
            resolveRefreshRatePolicy(rates, preferredHz = 0, idleDropEnabled = false),
        )
        assertEquals(
            RefreshRatePolicy.SystemDefault,
            resolveRefreshRatePolicy(emptyList(), preferredHz = 120, idleDropEnabled = false),
        )

        assertEquals(
            RefreshRatePolicy.Variable(peakHz = 120),
            resolveRefreshRatePolicy(rates, preferredHz = 120, idleDropEnabled = true),
        )
        assertEquals(
            RefreshRatePolicy.Fixed(fixedHz = 120),
            resolveRefreshRatePolicy(rates, preferredHz = 120, idleDropEnabled = false),
        )
        assertEquals(
            RefreshRatePolicy.Fixed(fixedHz = 60),
            resolveRefreshRatePolicy(rates, preferredHz = 60, idleDropEnabled = false),
        )
    }

    @Test
    fun `resolveRefreshRatePolicy snaps unsupported rates deterministically in both modes`() {
        val rates = listOf(60, 120)
        assertEquals(
            RefreshRatePolicy.Variable(peakHz = 120),
            resolveRefreshRatePolicy(rates, preferredHz = 90, idleDropEnabled = true),
        )
        assertEquals(
            RefreshRatePolicy.Fixed(fixedHz = 120),
            resolveRefreshRatePolicy(rates, preferredHz = 90, idleDropEnabled = false),
        )
    }

    @Test
    fun `resolveRefreshRatePolicy exempts fixed high refresh rate while reader is active`() {
        val rates = listOf(60, 90, 120, 144)

        // Outside reader: Fixed 120/144 Hz stays Fixed.
        assertEquals(
            RefreshRatePolicy.Fixed(fixedHz = 120),
            resolveRefreshRatePolicy(rates, preferredHz = 120, idleDropEnabled = false, isReaderActive = false),
        )
        assertEquals(
            RefreshRatePolicy.Fixed(fixedHz = 144),
            resolveRefreshRatePolicy(rates, preferredHz = 144, idleDropEnabled = false, isReaderActive = false),
        )

        // Inside reader: Fixed 120/144 Hz switches to Variable (adaptive drop when idle).
        assertEquals(
            RefreshRatePolicy.Variable(peakHz = 120),
            resolveRefreshRatePolicy(rates, preferredHz = 120, idleDropEnabled = false, isReaderActive = true),
        )
        assertEquals(
            RefreshRatePolicy.Variable(peakHz = 144),
            resolveRefreshRatePolicy(rates, preferredHz = 144, idleDropEnabled = false, isReaderActive = true),
        )

        // Boundary: SystemDefault remains SystemDefault inside reader even if idleDropEnabled is false.
        assertEquals(
            RefreshRatePolicy.SystemDefault,
            resolveRefreshRatePolicy(rates, preferredHz = 0, idleDropEnabled = false, isReaderActive = true),
        )
    }

    @Test
    fun `resolveRefreshRatePolicy keeps fixed lowest refresh rate pinned while reader is active`() {
        val multiRates = listOf(60, 90, 120, 144)

        // Multi-mode panel: Fixed 60 Hz stays Fixed(60) in reader so system cannot boost to 120 Hz.
        assertEquals(
            RefreshRatePolicy.Fixed(fixedHz = 60),
            resolveRefreshRatePolicy(multiRates, preferredHz = 60, idleDropEnabled = false, isReaderActive = true),
        )

        // Single-mode 60 Hz panel: stays Fixed(60) in reader.
        assertEquals(
            RefreshRatePolicy.Fixed(fixedHz = 60),
            resolveRefreshRatePolicy(listOf(60), preferredHz = 60, idleDropEnabled = false, isReaderActive = true),
        )

        // Single-mode 120 Hz LTPO panel: above 60 Hz baseline, so reader enables Variable(120).
        assertEquals(
            RefreshRatePolicy.Variable(peakHz = 120),
            resolveRefreshRatePolicy(listOf(120), preferredHz = 120, idleDropEnabled = false, isReaderActive = true),
        )

        // Sub-60 Hz lowest tier (e.g. 48 Hz LTPO floor): Fixed 48 Hz stays Fixed(48) in reader.
        assertEquals(
            RefreshRatePolicy.Fixed(fixedHz = 48),
            resolveRefreshRatePolicy(listOf(48, 60, 120), preferredHz = 48, idleDropEnabled = false, isReaderActive = true),
        )
    }

    @Test
    fun `shouldEnableDynamicIdleDrop handles multi-mode, single-mode LTPO, lowest rate, and invalid targets`() {
        val mode60 = mockMode(modeId = 1, refreshRate = 60f)
        val mode120 = mockMode(modeId = 2, refreshRate = 120f)
        val multiModes = listOf(mode60, mode120)

        // Multi-mode [60f, 120f]
        assertTrue(shouldEnableDynamicIdleDrop(multiModes, mode120, idleDropEnabled = true, isReaderActive = false))
        assertFalse(shouldEnableDynamicIdleDrop(multiModes, mode120, idleDropEnabled = false, isReaderActive = false))
        assertTrue(shouldEnableDynamicIdleDrop(multiModes, mode120, idleDropEnabled = false, isReaderActive = true))
        assertFalse(shouldEnableDynamicIdleDrop(multiModes, mode60, idleDropEnabled = true, isReaderActive = false))
        assertFalse(shouldEnableDynamicIdleDrop(multiModes, mode60, idleDropEnabled = false, isReaderActive = true))

        // Single-mode 120 Hz LTPO
        val single120 = listOf(mode120)
        assertTrue(shouldEnableDynamicIdleDrop(single120, mode120, idleDropEnabled = true, isReaderActive = false))
        assertTrue(shouldEnableDynamicIdleDrop(single120, mode120, idleDropEnabled = false, isReaderActive = true))

        // Single-mode 60 Hz
        val single60 = listOf(mode60)
        assertFalse(shouldEnableDynamicIdleDrop(single60, mode60, idleDropEnabled = true, isReaderActive = true))

        // Null or system default (modeId == 0) target modes
        val systemDefaultMode = mockMode(modeId = 0, refreshRate = 120f)
        assertFalse(shouldEnableDynamicIdleDrop(multiModes, targetMode = null, idleDropEnabled = true, isReaderActive = true))
        assertFalse(shouldEnableDynamicIdleDrop(multiModes, targetMode = systemDefaultMode, idleDropEnabled = true, isReaderActive = true))
    }

    @Test
    fun `resolveTargetDisplayMode matches fractional rates, breaks equidistant ties up, and handles invalid input`() {
        val mode5994 = mockMode(modeId = 1, refreshRate = 59.94f)
        val mode11988 = mockMode(modeId = 2, refreshRate = 119.88f)
        assertEquals(mode11988, resolveTargetDisplayMode(listOf(mode5994, mode11988), preferredHz = 120))
        assertEquals(mode5994, resolveTargetDisplayMode(listOf(mode5994, mode11988), preferredHz = 60))

        // Equidistant 90 Hz between 60 Hz and 120 Hz resolves toward higher refresh rate (120 Hz)
        val mode60 = mockMode(modeId = 10, refreshRate = 60f)
        val mode120 = mockMode(modeId = 20, refreshRate = 120f)
        assertEquals(mode120, resolveTargetDisplayMode(listOf(mode60, mode120), preferredHz = 90))

        // Invalid preferredHz or empty candidate list
        assertNull(resolveTargetDisplayMode(listOf(mode60, mode120), preferredHz = 0))
        assertNull(resolveTargetDisplayMode(listOf(mode60, mode120), preferredHz = -1))
        assertNull(resolveTargetDisplayMode(emptyList(), preferredHz = 120))
    }

    @Test
    fun `sameResolutionModes and supportedRefreshRatesHz filter by physical resolution and sort distinct rates`() {
        val fhd60 = mockMode(modeId = 1, refreshRate = 60f, physicalWidth = 1080, physicalHeight = 2400)
        val fhd90 = mockMode(modeId = 2, refreshRate = 90f, physicalWidth = 1080, physicalHeight = 2400)
        val fhd11988 = mockMode(modeId = 3, refreshRate = 119.88f, physicalWidth = 1080, physicalHeight = 2400)
        val fhd120Dup = mockMode(modeId = 4, refreshRate = 120f, physicalWidth = 1080, physicalHeight = 2400)
        val wqhd60 = mockMode(modeId = 5, refreshRate = 60f, physicalWidth = 1440, physicalHeight = 3200)
        val wqhd144 = mockMode(modeId = 6, refreshRate = 144f, physicalWidth = 1440, physicalHeight = 3200)

        val display = mockDisplay(
            currentMode = fhd120Dup,
            modes = arrayOf(wqhd144, fhd120Dup, wqhd60, fhd60, fhd11988, fhd90),
        )

        assertEquals(
            listOf(fhd120Dup, fhd60, fhd11988, fhd90),
            display.sameResolutionModes(),
        )
        assertEquals(
            listOf(60, 90, 120),
            display.supportedRefreshRatesHz(),
        )

        // Fallback when no supported mode matches current physical resolution
        val unmatchedCurrent = mockMode(modeId = 99, refreshRate = 60f, physicalWidth = 720, physicalHeight = 1600)
        val fallbackDisplay = mockDisplay(
            currentMode = unmatchedCurrent,
            modes = arrayOf(fhd60, wqhd144),
        )
        assertEquals(listOf(fhd60, wqhd144), fallbackDisplay.sameResolutionModes())
        assertEquals(listOf(60, 144), fallbackDisplay.supportedRefreshRatesHz())
    }

    @Test
    fun `resolveIdleRevertDelayMs shortens delay in reader within 150-200ms window`() {
        assertEquals(400L, resolveIdleRevertDelayMs(isReaderActive = false))
        assertEquals(180L, resolveIdleRevertDelayMs(isReaderActive = true))
        assertTrue(READER_IDLE_REVERT_DELAY_MS in 150L..200L)
        assertTrue(READER_IDLE_REVERT_DELAY_MS < DEFAULT_IDLE_REVERT_DELAY_MS)
    }

    @Test
    fun `ReaderRefreshRateScope tracks overlapping claims and guards underflow`() {
        val transitions = mutableListOf<Boolean>()
        val scope = ReaderRefreshRateScope { active -> transitions += active }

        assertFalse(scope.isReaderActive)

        // First reader enters: false -> true
        scope.acquire()
        assertTrue(scope.isReaderActive)
        assertEquals(listOf(true), transitions)

        // Overlapping reader enters during transition: stays true without duplicate callback
        scope.acquire()
        assertTrue(scope.isReaderActive)
        assertEquals(listOf(true), transitions)

        // Outgoing reader disposes: still 1 active claim, stays true
        scope.release()
        assertTrue(scope.isReaderActive)
        assertEquals(listOf(true), transitions)

        // Last reader disposes: true -> false
        scope.release()
        assertFalse(scope.isReaderActive)
        assertEquals(listOf(true, false), transitions)

        // Defensive extra release does not underflow or emit spurious transitions
        scope.release()
        assertFalse(scope.isReaderActive)
        assertEquals(listOf(true, false), transitions)
    }

    private fun mockMode(
        modeId: Int,
        refreshRate: Float,
        physicalWidth: Int = 1080,
        physicalHeight: Int = 2400,
    ): Display.Mode = mockk {
        every { this@mockk.modeId } returns modeId
        every { this@mockk.refreshRate } returns refreshRate
        every { this@mockk.physicalWidth } returns physicalWidth
        every { this@mockk.physicalHeight } returns physicalHeight
    }

    private fun mockDisplay(
        currentMode: Display.Mode,
        modes: Array<Display.Mode>,
    ): Display = mockk {
        every { mode } returns currentMode
        every { supportedModes } returns modes
    }
}
