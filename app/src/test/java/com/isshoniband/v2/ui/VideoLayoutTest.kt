package com.isshoniband.v2.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test

class VideoLayoutTest {
    @Test fun menuFollowsWindowNotOrientation() {
        assertTrue(scoreLayout(720f, 780f, 1f).side)
        assertTrue(scoreLayout(660f, 310f, 1.5f).side)
        assertFalse(scoreLayout(355f, 600f, 1f).side)
        assertTrue(scoreLayout(1200f, 960f, 1f).menu <= 360f)
    }
    @Test fun panIsNormalizedAndResettable() {
        val size = IntSize(900, 500)
        val center = Offset(450f, 250f)
        val crop = VideoFraming().change(size, center, Offset(900f, -500f), 2f)
        assertEquals(VideoFraming(2f, .5f, -.5f), crop)
        assertEquals(crop, VideoFraming.read(crop.encode()))
        val reset = crop.change(size, center, Offset.Zero, .4f)
        assertEquals(1f, reset.zoom, 0f)
        assertEquals(0f, reset.x, 0f)
        assertEquals(0f, reset.y, 0f)
        assertEquals(VideoFraming(), VideoFraming.read("NaN,0,0"))
    }
}
