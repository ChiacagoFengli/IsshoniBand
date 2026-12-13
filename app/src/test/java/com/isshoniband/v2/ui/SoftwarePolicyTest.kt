package com.isshoniband.v2.ui

import org.junit.Assert.*
import org.junit.Test

class SoftwarePolicyTest {
    @Test fun screenLifecycle() {
        for (playing in listOf(false, true)) {
            for (mode in ScreenMode.entries) assertFalse(mode.keepsAwake(false, playing))
            assertTrue(ScreenMode.FOREGROUND.keepsAwake(true, playing))
            assertFalse(ScreenMode.SYSTEM.keepsAwake(true, playing))
            assertEquals(playing, ScreenMode.PLAYING.keepsAwake(true, playing))
        }
    }

    @Test fun allowNoGestures() {
        val start = setOf("down")
        assertTrue(start.toggleGesture("down", false).isEmpty())
        val both = start.toggleGesture("tap", true)
        assertEquals(setOf("tap", "down"), both)
        assertEquals(setOf("tap"), both.toggleGesture("down", false))
    }
}
