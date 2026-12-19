package com.isshoniband.v2.audio

import com.isshoniband.v2.sync.ScorePoint
import com.isshoniband.v2.sync.TempoSamples
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaBoundsTest {
    @Test fun lastPlayableFrameUsesAudioOrigin() {
        assertEquals(8_200_000L, mediaEndUs(5_000_000, 300_000, 8_000_000, 500_000, 0))
        assertEquals(7_800_000L, mediaEndUs(5_000_000, 500_000, 8_000_000, 300_000, 0))
        assertEquals(9_000_000L, mediaEndUs(9_000_000, 500_000, 8_000_000, 300_000, 0))
        assertEquals(7_500_000L, mediaEndUs(0, 0, 0, null, 7_500_000))
        assertEquals(0L, mediaEndUs(-1, 0, Long.MAX_VALUE, 20, -12))
    }

    @Test fun missingMetadataIsNotALateEntryEnd() {
        val point = ScorePoint(0, 13, 1)
        for (grid in TempoSamples.four) {
            assertEquals(0L, point.endUs(0, grid))
            assertEquals(point.scoreUs(grid) + 8_200_000L, point.endUs(8_200_000, grid))
        }
    }
}
