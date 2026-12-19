package com.example.nhentai.ui.theme

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusBarAppearanceTest {

    @Test
    fun `status bar icons follow resolved app theme when no override is active`() {
        // Light theme (system light or manual ThemeMode.Light) -> black icons (true)
        assertTrue(resolveLightStatusBarAppearance(darkTheme = false, forceDarkIcons = false))
        // Dark theme (system dark or manual ThemeMode.Dark) -> white icons (false)
        assertFalse(resolveLightStatusBarAppearance(darkTheme = true, forceDarkIcons = false))
    }

    @Test
    fun `reader override forces black status bar icons regardless of app theme`() {
        assertTrue(resolveLightStatusBarAppearance(darkTheme = false, forceDarkIcons = true))
        assertTrue(resolveLightStatusBarAppearance(darkTheme = true, forceDarkIcons = true))
    }

    @Test
    fun `StatusBarAppearanceScope reference counts overlapping claims and guards underflow`() {
        val scope = StatusBarAppearanceScope()

        assertFalse(scope.hasDarkIconOverride)

        scope.acquireDarkIconOverride()
        assertTrue(scope.hasDarkIconOverride)

        // Simulated overlapping NavHost transition: second reader composes before first disposes
        scope.acquireDarkIconOverride()
        assertTrue(scope.hasDarkIconOverride)

        scope.releaseDarkIconOverride()
        assertTrue(scope.hasDarkIconOverride)

        scope.releaseDarkIconOverride()
        assertFalse(scope.hasDarkIconOverride)

        // Extra release must not push claim count negative
        scope.releaseDarkIconOverride()
        assertFalse(scope.hasDarkIconOverride)

        scope.acquireDarkIconOverride()
        assertTrue(scope.hasDarkIconOverride)
    }
}
