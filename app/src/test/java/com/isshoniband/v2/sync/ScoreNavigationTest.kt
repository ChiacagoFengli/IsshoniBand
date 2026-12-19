package com.isshoniband.v2.sync

import com.isshoniband.v2.audio.ClickCursor
import com.isshoniband.v2.ui.scoreLabel
import org.junit.Assert.*
import org.junit.Test

class ScoreNavigationTest {
    private val tempos = TempoSamples.four + listOf(Grid(172), Grid(182), Grid().withAutoTempo(18190))

    @Test fun everyBoundaryAndOneMicrosecondLater() {
        var checks = 0
        for (tempo in tempos) for (meter in BeatsPerBarRange) for (anchor in listOf(-1234567L, 0L, 2330000L)) {
            val g = tempo.withBeats(meter).copy(anchorUs = anchor)
            fun at(k: Long) = (anchor + g.scoreTimeUs(k)).coerceAtLeast(0L)
            for (bar in listOf(8L, 9L, 101L, 987L)) {
                val k = bar * meter
                val now = at(k)
                assertEquals(k, g.beatAt(now))
                assertEquals(k - 1, g.beatAt(now - 1))
                assertEquals(at(k - 1), g.previousLine(now, BackStep.BEAT))
                assertEquals(at(k), g.previousLine(now + 1, BackStep.BEAT))
                assertEquals(at(k - meter), g.previousLine(now, BackStep.BAR))
                assertEquals(at(k), g.previousLine(now + 1, BackStep.BAR))
                assertEquals(at(k - 4 * meter), g.previousLine(now, BackStep.FOUR_BARS))
                assertEquals(at(k - 3 * meter), g.previousLine(now + 1, BackStep.FOUR_BARS))
                assertEquals(now - 7L, g.previousLine(now, BackStep.FOUR_BARS, now - 7L))
                checks++
            }
            for (step in BackStep.entries) assertEquals(0L, g.previousLine(0L, step))
        }
        println("VIDEO_GRID points=$checks meters=1..12 offsets=-1234567/0/2330000")
    }

    @Test fun rewindCannotCrossStartOfLateEntryVideoOrActiveLoop() {
        val late = Grid(240, 1, anchorUs = -1_234_567)
        assertEquals(0L, late.previousLine(765_433L, BackStep.FOUR_BARS))
        val normal = Grid(182, 4)
        val inside = normal.scoreTimeUs(4L) + 60L
        assertEquals(inside, normal.previousLine(inside + 182, BackStep.BAR, inside))
        assertEquals(inside, normal.previousLine(inside + 182, BackStep.BEAT, inside))
        assertEquals(inside, normal.previousLine(inside + 182, BackStep.FOUR_BARS, inside))
    }

    @Test fun exampleAndRepeatedRewindFromInsideBar() {
        for (g in tempos) {
            val inside = g.scoreTimeUs(34) + 3L
            assertEquals("9 小节 · 3 拍", scoreLabel(g, inside))
            assertEquals(g.scoreTimeUs(34), g.previousLine(inside, BackStep.BEAT))
            assertEquals(g.scoreTimeUs(32), g.previousLine(inside, BackStep.BAR))
            assertEquals(g.scoreTimeUs(20), g.previousLine(inside, BackStep.FOUR_BARS))
            assertEquals(g.scoreTimeUs(16), g.previousLine(g.scoreTimeUs(32), BackStep.FOUR_BARS))
            val video = IndependentVideo(RoomPlan(grid = g), 600_000_000L).seek(inside, true, 999_000L)
            val back = video.back(BackStep.BEAT, 100_000L, 350_000L)
            assertTrue(back.playing)
            assertEquals(g.scoreTimeUs(33), back.position(101_000L))
            assertEquals(g.scoreTimeUs(32), back.back(BackStep.BEAT, 105_000L, 350_000L).position(110_000L))
            assertEquals(g.scoreTimeUs(33) + 99_000L, back.position(549_000L))
        }
    }

    @Test fun soloVideoAndRoomHaveIndependentTransportAndEnd() {
        val roomGrid = Grid(182, 1, countInBars = 2)
        val room = RoomPlan(grid = roomGrid)
        val source = Grid(182, 4, countInBars = 2)
        val point = ScorePoint(2_330_000L, 1, 1, savedBeatsPerBar = 4)
        val local = IndependentVideo.detach(room, 0.0, point.timing(roomGrid), 30_000_000L, source, point)
        assertEquals(0L, local.position(1_000_000L))
        assertFalse(local.playing)
        val start = local.toggle(1_000_000, 0)
        assertEquals(1_000_000L, start.plan.startAtHostUs)
        assertEquals(1L, start.position(1_000_001))
        assertFalse(start.plan.grid.active)
        assertEquals(0, start.grid.countInBars)
        assertEquals(4, start.grid.beatsPerBar)
        assertEquals(1, room.grid.beatsPerBar)
        assertEquals(0L, room.positionUs)
        assertFalse(room.isPlaying)
        assertEquals("1 小节 · 1 拍", scoreLabel(start.grid, 2_330_000))
        val paused = start.toggle(3_777_111L, 0L)
        assertFalse(paused.playing)
        assertEquals(2_777_111L, paused.position(15_000_000))
        assertEquals(2_330_000L, paused.back(BackStep.BAR, 15_000_000, 0).position(15_000_000))
        assertEquals(30_000_000L, start.position(50_000_000))
        val again = start.toggle(50_000_000, 300_000)
        assertEquals(0L, again.position(50_250_000))
        assertEquals(1L, again.position(50_300_001))
        assertFalse(start.seek(50_000_000L).playing)
    }

    @Test fun bookmarksFromRoomUseLocalScoreAndExistingAlignment() {
        val room = Grid(182, 1)
        val p = ScorePoint(400_000L, 9, 1, savedBeatsPerBar = 4)
        val g = videoFileGrid(Grid().withAutoTempo(18190), p, room)
        assertEquals("9 小节 · 1 拍", scoreLabel(g, 400_000L))
        assertEquals(p.fileUs, SongBookmark("b", 0, bar = 33, beat = 1).videoUs(room, g, p.timing(room)))
        assertTrue(SongBookmark("tooEarly", 0, bar = 1, beat = 1).videoUs(room, g, p.timing(room)) < 0L)
        val time = SongBookmark("t", 3000)
        assertEquals(4_000_000L, time.videoUs(room, g, TrackTiming(1_000_000L)))
        assertEquals(4, videoFileGrid(null, p, room).beatsPerBar)
        val calibrated = ScorePoint(1_500_000L, 1, 1, SecondPoint(17_600_000L, 9, 1), 4)
        val corrected = videoFileGrid(Grid(120), calibrated, room)
        assertEquals(calibrated.fileUs, corrected.anchorUs)
        assertEquals(17_600_000.0, (corrected.anchorUs + corrected.scoreTimeUs(32L)).toDouble(), 1.0)
    }

    @Test fun localMarksUseTheirOwnSavedMeterAndNeverDisguiseNegativeTargets() {
        for (tempo in tempos) for (meter in 2..12) {
            val many = tempo.withBeats(meter).copy(anchorUs = 2_330_000L)
            val one = many.withBeats(1)
            val local = SongBookmark("b", 0, bar = 9, beat = 2)
            val single = local.inVideoGrid(meter, one)
            assertEquals(8 * meter + 2, single.bar)
            assertEquals(local.fileUs(many), single.fileUs(one))
            assertEquals(9, single.inVideoGrid(1, many).bar)
            assertEquals(2, single.inVideoGrid(1, many).beat)
            val fixed = SongBookmark("t", 3512)
            assertEquals(fixed, fixed.inVideoGrid(meter, one))
            assertEquals(3_512_000L, fixed.fileUs(one))
            val late = many.copy(anchorUs = -many.scoreTimeUs(9L * meter))
            assertTrue(local.inVideoGrid(meter, late).fileUs(late) < 0L)
        }
    }

    @Test fun localChangesNeverResetTheClickCursor() {
        for (g in tempos) {
            val click = g.withBeats(1).copy(countInBars = 2)
            val room = PlanMath.planPlay(0, click, 850_000, 11)
            val cursor = ClickCursor()
            val events = mutableListOf<Long>()
            var video = IndependentVideo.detach(room, 0.0, TrackTiming(), 200_000_000L, g, null)
            val end = room.hostUsAtTimeline(g.beatTimeUs(16))
            var host = 650_000L
            while (host < end) {
                val pos = room.timelineAtHostUs(host.toDouble())
                cursor.render(room, 0, host == 650_000L, pos, minOf(pos + 5000, g.beatTimeUs(16)), false) { k, _ ->
                    events.add(k)
                }
                if (host % 425_000L == 0L) video = video.toggle(host, 10_000L)
                if (host % 585_000L == 0L) video = video.back(BackStep.BEAT, host, 10_000L)
                host += 5000
            }
            assertEquals((-2L..15L).toList(), events)
            assertFalse(video.grid.active)
            assertFalse(video.grid.singleBeat)
        }
    }
}
