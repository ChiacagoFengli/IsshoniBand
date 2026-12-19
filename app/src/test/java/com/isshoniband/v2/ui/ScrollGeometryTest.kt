package com.isshoniband.v2.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class ScrollGeometryTest {
    @Test fun extraPaddingUsesAvailableMargins() {
        assertEquals(12.dp, scrollInset(0.dp))
        assertEquals(2.dp, scrollInset(10.dp))
        assertEquals(0.dp, scrollInset(16.dp))
    }

    @Test fun footerDoesNotTriggerItselfOrUseShortWindow() {
        assertFalse(needsPageRow(520, 164, 0, Int.MAX_VALUE))
        assertFalse(needsPageRow(520, 164, 520, 0))
        assertTrue(needsPageRow(520, 164, 520, 1))
        assertTrue(needsPageRow(520, 164, 480, 41))
        assertFalse(needsPageRow(520, 164, 480, 40))
        assertFalse(needsPageRow(140, 164, 140, 980))
    }

    @Test fun floatingLeaveOnlyOverFixedDeck() {
        assertTrue(roomLandscapeSplit(800.dp, 232.dp, 1f))
        assertFalse(roomLandscapeSplit(800.dp, 231.dp, 1f))
        assertFalse(roomLandscapeSplit(420.dp, 330.dp, 1f))
    }
}
