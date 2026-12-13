package com.isshoniband.v2.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class CapsuleGeometryTest {
    @Test
    fun capsuleSharesDeckCornerCenterWhenTextGrows() {
        assertEquals(10.dp, roomCapsuleInset(36.dp))
        assertEquals(28.dp, roomCapsuleInset(44.dp) + 22.dp)
        assertEquals(28.dp, roomCapsuleInset(56.dp) + 28.dp)
    }

    @Test
    fun capsuleOffsetFollowsSplitAndCenteredDecks() {
        assertEquals(10.dp, roomLandscapeDeckStart(800.dp, 232.dp, 1f))
        assertEquals(110.dp, roomLandscapeDeckStart(800.dp, 231.dp, 1f))
        assertEquals(110.dp, roomLandscapeDeckStart(800.dp, 232.dp, 1.5f))
        assertEquals(10.dp, roomLandscapeDeckStart(420.dp, 220.dp, 1f))
    }
}
