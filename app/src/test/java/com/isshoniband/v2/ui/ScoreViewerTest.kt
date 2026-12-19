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
    @Test fun scrubbingRequiresPauseAndRechecksOnRelease() {
        val sent = mutableListOf<Long>()
        var running = true
        val seek = RoomScrub({ !running }, { sent.add(it) })
        val scale = SongScale(-2_000_000L, 38_000_000L)
        seek.move(.75f, scale)
        assertNull(seek.preview)
        assertEquals(.05f, scale.fraction(0.0), .0001f)
        running = false
        seek.move(.25f, scale)
        seek.move(.75f, scale)
        assertEquals(28_000_000L, seek.preview)
        assertTrue(sent.isEmpty())
        running = true
        seek.finish()
        assertTrue(sent.isEmpty())
        running = false
        seek.move(.75f, scale)
        seek.finish()
        seek.finish()
        assertEquals(listOf(28_000_000L), sent)
        assertEquals(0L, scale.target(0f, null))
        val range = com.isshoniband.v2.sync.PracticeLoop("a", "b", 10_000_000L, 20_000_000L)
        assertEquals(range.startUs, scale.target(0f, range))
        assertEquals(range.endUs - 1, scale.target(1f, range))
        assertEquals("−0:01", fmtTime(-1.0))
        assertEquals("视频将在 0:26 后进入", scoreEntryLabel(24e6, -2e6))
        assertEquals("视频将在 0:01 后进入", scoreEntryLabel(24e6, 24e6 - 1))
        assertNull(scoreEntryLabel(24e6, 24e6))
    }
}
