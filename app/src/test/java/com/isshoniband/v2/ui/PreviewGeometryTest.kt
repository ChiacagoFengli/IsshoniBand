package com.isshoniband.v2.ui

import org.junit.Assert.*
import org.junit.Test

class PreviewGeometryTest {
    @Test fun oneAxisForPlaybackAndMarkerEvenAtTheFileEdges() {
        for (end in listOf(100L, 24656000L, 30000000000L)) {
            assertEquals(0f, progressOnFile(-1, end), 0f)
            assertEquals(.25f, progressOnFile(end / 4, end), .000001f)
            assertEquals(.5f, progressOnFile(end / 2, end), .000001f)
            assertEquals(.75f, progressOnFile(end * 3 / 4, end), .000001f)
            assertEquals(1f, progressOnFile(end + 1, end), 0f)
        }
    }

    @Test fun wideAndNarrowProjectionKeepTransientsAndIgnoreUndecodedTail() {
        for (columns in listOf(1, 58, 93, 238, 512)) {
            val input = FloatArray(1000)
            input[731] = .36f
            val left = projectWave(input.copyOf(750), 1000L * PEAK_US, columns)
            val full = projectWave(input, 1000L * PEAK_US, columns)
            assertArrayEquals(full, left, .00001f)
            assertEquals(.6f, full[(.731 * columns).toInt()], .00001f)
            assertTrue(projectWave(floatArrayOf(), PEAK_US, columns).all { it == 0f })
        }
    }

    @Test fun narrowWideAndLargeTextLeaveRoomForControls() {
        val phone = PreviewSizing(332f, 720f, 1f)
        assertFalse(phone.split)
        assertFalse(phone.inlineControls)
        assertTrue(phone.pinWave)
        val short = PreviewSizing(562f, 275f, 1f)
        assertFalse(short.split)
        assertTrue(short.inlineControls)
        assertFalse(short.pinWave)
        val wide = PreviewSizing(720f, 338f, 1f)
        assertTrue(wide.split)
        assertTrue(wide.inlineControls)
        assertTrue(wide.pinWave)
        val large = PreviewSizing(720f, 330f, 1.3f)
        assertFalse(large.split)
        assertTrue(large.inlineControls)
        assertTrue(PreviewSizing(292f, 510f, 1.6f).compactControls)
        assertTrue(PreviewSizing(292f, 510f, 1.6f).compactTitle)
        assertFalse(phone.stackTempo(300f))
        assertTrue(wide.stackTempo(230f))
        assertTrue(large.stackTempo(300f))
        assertFalse(PreviewSizing(332f, 408f, 1f).pinWave)
    }
}
