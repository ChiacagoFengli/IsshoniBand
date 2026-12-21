package com.isshoniband.v2.sync

import com.isshoniband.v2.ui.startHint
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToLong

class RoomTransport350Test {
    private val grid = Grid(120, 4, countInBars = 2)
    private val room = RoomPlan(epoch = 7, grid = grid, state = PlanState.PLAYING, startAtHostUs = 500_000)
    private val length = 120_000_000L

    @Test fun pauseDragBookmarkAndStepUseTheSameBarAndCountIn() {
        val t = 49_000_000L
        val paused = PlanMath.planPause(room, t + room.startAtHostUs, 8)
        val before = PlanMath.planSeek(paused, 48_800_000, 9)
        val jump = before.roomStep(before.positionUs, BackStep.BEAT, true, length, null) as RoomStep.Move
        val step = PlanMath.planSeek(before, jump.targetUs, 10)
        val mark = PlanMath.planBookmark(paused, SongBookmark("m", t / 1000), 11)
        for (at in listOf(paused, step, mark, PlanMath.planSeek(room, t, 12))) {
            assertEquals(t, at.positionUs)
            val next = PlanMath.planPlay(at.positionUs, grid, 0L, 13)
            assertEquals(44_000_000L, next.positionUs)
            assertEquals(48_000_000L, next.targetUs)
            assertEquals("预备 8 拍 · 第 25 小节进", startHint(grid, at.positionUs, null))
        }
        val loop = PracticeLoop("a", "b", t, t + 2_000_000)
        assertEquals(t, PlanMath.startAt(t, grid, loop, 0, 14, false).targetUs)
        assertEquals("预备 8 拍 · A 点进", startHint(grid, t, loop))
        assertEquals("从第 25 小节开始", startHint(grid.copy(countInBars = 0), t, null))
    }

    @Test fun forwardAtEndNeverPausesRoomOrBreaksLoop() {
        for (tempo in listOf(12000, 17200, 18200, 18190, 5695, 20726)) for (beats in 1..12) {
            val p = room.copy(grid = grid.withBeats(beats).withAutoTempo(tempo))
            for (step in BackStep.entries) {
                val end = 60_000_000L
                val last = p.roomStep(end - 1000, step, true, end, null)
                assertTrue(last == RoomStep.End || (last is RoomStep.Move && last.targetUs < end))
                assertEquals(RoomStep.End, p.roomStep(end + 1000, step, true, end, null))
                assertTrue(p.roomStep(end - 1000, step, false, end, null) is RoomStep.Move)
                val loop = PracticeLoop("a", "b", 10_000_000, end)
                assertNotEquals(RoomStep.End, p.roomStep(end - 1000, step, true, end, loop))
                assertNotEquals(RoomStep.End, p.copy(state = PlanState.PAUSED)
                    .roomStep(end - 1000, step, true, end, null))
            }
        }
        assertEquals(RoomStep.End, room.roomStep(59_000_000, BackStep.FOUR_BARS, true, 60_000_000, null))
    }

    @Test fun oneTapRescueUsesVideoMeterEveryDirectionAndKeepsPhase() {
        val offset = 33_556.0
        for (tempo in listOf(18200, 11973, 18190)) for (meter in 1..12) {
            val band = room.copy(grid = grid.withBeats(1).withAutoTempo(tempo))
            val file = band.grid.withBeats(meter)
            val t = band.startAtHostUs + offset.toLong() + (72.30 * file.beatUs).roundToLong()
            val original = IndependentVideo.detach(band, t - offset, TrackTiming(), length, file, null)
            for (step in BackStep.entries) for (forward in listOf(true, false)) {
                val expected = step.beats(file) * (if (forward) 1L else -1L)
                val updated = original.rescue(step, forward, t, band, offset)!!
                assertEquals(VideoMode.BEAT, updated.mode)
                assertEquals(expected, updated.diff)
                assertTrue(updated.playing)
                assertEquals(band.videoTimeUs(t - offset) + expected * file.beatUs,
                    updated.fileNow(t, band, offset), 1.1)
                assertEquals(7L, band.epoch)
                val paused = updated.roomChanged(PlanMath.planPause(band, t, 8))
                assertFalse(paused.playing)
                assertEquals(expected, paused.diff)
                assertTrue(paused.roomChanged(band).playing)
                val back = updated.move(step, !forward, t, 0, band, offset)
                assertEquals(0L, back.diff)
                assertSame(back, back.toggle(t, 0, band, offset))
            }
        }
    }

    @Test fun beforeEntryAndPastTheEndNeverAccidentallyStartTheVideo() {
        val idle = RoomPlan(grid = grid)
        val first = IndependentVideo.detach(idle, 0.0, TrackTiming(), length, grid, null)
        val waiting = first.switchTo(VideoMode.BEAT, 0, idle, 0.0, true)!!
        assertSame(waiting, waiting.toggle(0, 0, idle))
        assertFalse(waiting.roomChanged(room).playing)
        assertTrue(waiting.toggle(1_000_000L, 0, room).following)
        assertNull(first.rescue(BackStep.BAR, false, room.startAtHostUs, room, 0.0))
        assertNull(first.rescue(BackStep.BEAT, true, 0, idle, 0.0))
        val t = length + room.startAtHostUs - 1
        val end = IndependentVideo.detach(room, t.toDouble(), TrackTiming(), length, grid, null)
        assertNull(end.rescue(BackStep.BEAT, true, t, room, 0.0))
        val video = first.switchTo(VideoMode.BEAT, room.startAtHostUs, room, 0.0, true)!!
        val jump = video.jump(2_000_000, room, room.startAtHostUs, 0.0)
        assertTrue(jump.following && jump.playing)
        assertEquals(4L, jump.diff)
    }
}
