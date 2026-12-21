package com.isshoniband.v2.sync

import kotlin.math.roundToLong
import org.junit.Assert.*
import org.junit.Test

class VideoModeTest {
    private val samples = TempoSamples.four + listOf(Grid(182), Grid(172), Grid().withAutoTempo(18190))
    private fun active(g: Grid) = RoomPlan(epoch = 43, grid = g, state = PlanState.PLAYING, startAtHostUs = 500_000)
    private fun local(room: RoomPlan, now: Long, g: Grid, mode: VideoMode, offset: Double = 0.0,
                      point: ScorePoint? = null): IndependentVideo {
        val mapping = point?.timing(room.grid) ?: TrackTiming()
        return IndependentVideo.detach(room, now - offset, mapping, 720_000_000L, g, point)
            .switchTo(mode, now, room, offset, fromSync = true)!!
    }

    @Test fun freeMovesToAdjacentLinesInEitherDirectionAndClampsAtEnds() {
        for (base in samples) for (meter in BeatsPerBarRange) for (step in BackStep.entries) {
            val g = base.withBeats(meter).copy(anchorUs = 2_330_123L)
            val k = 10L * meter
            val start = g.anchorUs + g.scoreTimeUs(k)
            val next = g.anchorUs + g.scoreTimeUs(k + step.beats(g))
            val previous = g.anchorUs + g.scoreTimeUs(k - step.beats(g))
            val last = if (step == BackStep.BEAT) 1 else meter
            for (t in listOf(start, start + 1, g.anchorUs + g.scoreTimeUs(k + last) - 1)) {
                assertEquals(previous, g.stepTarget(t, step, false, true))
                assertEquals(next, g.stepTarget(t, step, true, true))
                assertEquals(next, g.stepTarget(t, step, true, false))
                assertEquals(start - 5, g.stepTarget(t, step, false, true, minimumUs = start - 5))
                assertEquals(t + 1, g.stepTarget(t, step, true, true, maximumUs = t + 1))
            }
        }
    }

    @Test fun integerBeatDifferenceKeepsPhaseAndMeterWithAClockOffset() {
        for (g in samples) {
            val room = active(g.withBeats(1))
            val offset = 33_556.0
            val now = room.startAtHostUs + offset.toLong() + (2.3 * g.beatUs).roundToLong()
            val point = ScorePoint(2_330_000L)
            val v = local(room, now, g.withBeats(4), VideoMode.BEAT, offset, point)
            assertEquals(0L, v.diff)
            assertTrue(v.playing)
            val ahead = v.move(BackStep.BEAT, true, now, 350000, room, offset)
            assertEquals(1L, ahead.diff)
            val behind = ahead.move(BackStep.BAR, false, now, 350000, room, offset)
            assertEquals(-3L, behind.diff)
            for (t in listOf(now, now + 330_333, now + 300_000_000L)) {
                val at = room.videoTimeUs(t - offset)
                assertEquals(point.fileUs + at + g.beatUs, ahead.fileNow(t, room, offset), 1.1)
                assertEquals(point.fileUs + at - 3 * g.beatUs, behind.audio.timing!!.at(at), 1.1)
                assertEquals(behind.audio.timing!!.at(at), behind.fileNow(t, room, offset), 0.0001)
            }
            assertEquals(43L, room.epoch)
        }
    }

    @Test fun sixChangesDoNotStopPlaybackOrChangeTheRoom() {
        val now = 8_179_000L
        for (g in samples) {
            val room = active(g)
            val free = local(room, now, g, VideoMode.FREE)
            val locked = local(room, now, g, VideoMode.BEAT)
            val native = locked.switchTo(VideoMode.FREE, now, room, 0.0)!!
            val late = free.seek(free.position(now) + (2.35 * g.beatUs).roundToLong(), true, now)
            val aligned = late.switchTo(VideoMode.BEAT, now, room, 0.0)!!
            assertEquals(2L, aligned.diff)
            assertEquals(free.position(now), native.position(now))
            assertEquals(free.position(now), locked.head(now, room, 0.0))
            assertTrue(listOf(free, locked, native, aligned).all { it.playing })
            assertNull(locked.switchTo(VideoMode.SYNC, now, room, 0.0))
            assertNull(free.switchTo(VideoMode.SYNC, now, room, 0.0))
            assertEquals(active(g), room)
        }
    }

    @Test fun beatPauseAndResumeRespectUserChoiceAndSourceSpeed() {
        val room = active(Grid(182, 1))
        val g = Grid().withAutoTempo(18190)
        val now = 2_800_000L
        val beat = local(room, now, g, VideoMode.BEAT)
        val later = now + 300_000_000L
        assertEquals(room.videoTimeUs(later.toDouble()) * 182.0 / 181.90,
            beat.fileNow(later, room, 0.0), 1.0)
        val pause = room.copy(state = PlanState.PAUSED, positionUs = now - room.startAtHostUs)
        val frozen = beat.roomChanged(pause)
        assertFalse(frozen.playing)
        assertEquals(beat.head(now, room, 0.0), frozen.head(later, pause, 0.0))
        assertTrue(frozen.roomChanged(room).playing)
        // 已跟随时画面播放键不能单独打断；需要独立暂停可切到自由模式。
        assertSame(beat, beat.toggle(now, 300_000, room))
        assertSame(frozen, frozen.toggle(now, 300_000, pause))
        val free = beat.switchTo(VideoMode.FREE, now, room, 0.0)!!
        val stopped = free.toggle(now, 300_000, room)
        assertNull(stopped.diff)
        assertFalse(stopped.roomChanged(pause).roomChanged(room).playing)
        assertEquals(stopped.head(now, room, 0.0), stopped.head(later, room, 0.0))
        val pending = stopped.switchTo(VideoMode.BEAT, later, room, 0.0)!!
        assertFalse(pending.playing)
        val restart = pending.toggle(later, 300_000, room)
        assertTrue(restart.playing)
        assertEquals(stopped.position(later).toDouble(), restart.fileNow(later + 300_000, room, 0.0), g.beatUs / 2 + 1.0)
        val rewound = beat.roomChanged(RoomPlan(grid = room.grid))
        assertFalse(rewound.playing)
        assertEquals(0L, rewound.position(later))
        assertNull(rewound.diff)
    }

    @Test fun lateVideoRetainsSilenceAndOneBeatNeverBecomesAPartialBeat() {
        val g = Grid(120, 4)
        val room = active(g)
        val point = ScorePoint(fileUs = 0, bar = 13, beat = 1)
        val v = local(room, 1_000_000L, g, VideoMode.BEAT, point = point)
        assertEquals(0L, v.diff)
        assertEquals(-23_500_000.0, v.fileNow(1_000_000, room, 0.0), 0.01)
        assertEquals(0L, v.head(1_000_000, room, 0.0))
        assertEquals(100_000L, v.head(24_600_000L, room, 0.0))
        assertSame(v, v.move(BackStep.BEAT, false, 24_600_000L, 0, room))
        val last = v.copy(durationUs = 200_000L)
        assertSame(last, last.move(BackStep.BEAT, true, 24_600_000L, 0, room))
    }
}
