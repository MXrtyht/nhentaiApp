package com.example.nhentai.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
