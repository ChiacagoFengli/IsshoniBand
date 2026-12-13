package com.isshoniband.v2.ui

import androidx.compose.ui.geometry.Offset
import com.isshoniband.v2.video.*
import org.junit.Assert.*
import org.junit.Test

class ScoreViewerTest {
    private fun hit(fingers: Int, y: Float = 0f, ms: Long = 120) =
        scoreGesture(List(fingers) { Offset(0f, y) }, kotlin.math.abs(y), ms, 10f, 44f, 500L)

    @Test fun gesturesAreDistinct() {
        assertNull(hit(1))
        assertNull(hit(4))
        assertNull(hit(1, 70f))
        assertNull(hit(3, -70f))
        assertEquals(ScoreGesture.TWO_DOWN, hit(2, 60f))
        assertEquals(ScoreGesture.TWO_UP, hit(2, -60f))
        assertEquals(ScoreGesture.TWO_TAP, hit(2))
        assertEquals(ScoreGesture.THREE_TAP, hit(3))
        assertEquals(ScoreGesture.THREE_DOWN, hit(3, 60f))
        assertEquals(ScoreGesture.LONG_PRESS, hit(1, ms = 500))
    }

    @Test fun rejectDragAndReturnOrPinch() {
        assertNull(scoreGesture(List(2) { Offset.Zero }, 20f, 150L, 10f, 44f, 500L))
        assertNull(scoreGesture(listOf(Offset(0f, 70f), Offset(0f, -70f)), 70f, 150L, 10f, 44f, 500L))
    }

    @Test fun rotatedAndAnamorphicVideo() {
        assertEquals(16f / 9, scoreAspect(720, 576, 64, 45, 0), 0.0001f)
        assertEquals(9f / 16, scoreAspect(1920, 1080, 0, 0, 270), 0.0001f)
        assertEquals(9f / 16, scoreAspect(720, 576, 64, 45, 90), 0.0001f)
    }

    @Test fun audioOriginOffsetAndVideoBounds() {
        assertEquals(620_000L, scoreTarget(20_000, 300_000.0, 300_000, 0, 900_000))
        assertEquals(10_000L, scoreTarget(20_000, -400_000.0, -30_000, 10_000, 900_000))
        assertEquals(900_000L, scoreTarget(20_000, 950_000.0, 0, 10_000, 900_000))
    }

    @Test fun seekOnLoopOrForwardJumpButNotFreeze() {
        assertTrue(needsScoreSeek(600_000, 100_000, 580_000))
        assertTrue(needsScoreSeek(100_000, 600_000, 90_000))
        assertFalse(needsScoreSeek(100_000, 100_000, 90_000))
        assertFalse(needsScoreSeek(100_000, 99_000, 90_000))
    }
    @Test fun scrubbingPausesOnceAndOnlyCommitsOnRelease() {
        for (playing in listOf(false, true)) {
            var begins = 0
            val sent = mutableListOf<Pair<Long, Boolean>>()
            val seek = RoomScrub({ begins++; playing }, { target, resume -> sent.add(target to resume) })
            seek.move(.25f, 40_000_000)
            seek.move(.75f, 40_000_000)
            assertTrue(sent.isEmpty())
            assertEquals(1, begins)
            assertEquals(30_000_000L, seek.preview)
            seek.finish()
            seek.finish()
            assertEquals(listOf(30_000_000L to playing), sent)
            assertNull(seek.preview)
        }
    }
}
