package com.isshoniband.v2.sync

import com.isshoniband.v2.audio.ClickCursor
import com.isshoniband.v2.ui.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class Arrangement358Test {
    private val cases = TempoSamples.four + Grid(172)
    private val changes = listOf(84, 86).map { SongBookmark("m$it", 0, bar = it, beat = 1, meterChange = 3, oneBar = true) }
    private fun tempo(target: Int, span: Int = 0) =
        SongBookmark("t",0,bar = 9,beat = 1,tempoChange = target, rampBeats = span)

    @Test fun remakePausedAndPlayingAgreeWithRenderedClicksFrom83To88() {
        for (g in cases.map { it.withArrangement(changes) }) {
            val play = PlanMath.planPlay(0, g, 0, 1)
            val cursor = ClickCursor()
            val accents = mutableListOf<Long>()
            val start = g.scoreTimeUs(g.firstOf(83))
            val end = g.scoreTimeUs(g.firstOf(89))
            for (t in start..end step 5000L) {
                cursor.render(play, 0, t == start, t.toDouble(), t + 5000.0, false) { k, _ ->
                    if (g.isDownbeat(k)) accents.add(k)
                }
            }
            assertEquals(listOf(4L,3L,4L,3L,4L,4L), accents.zipWithNext { a,b -> b-a })
            for (bar in 83L..88L) {
                val k = g.firstOf(bar)
                val us = g.scoreTimeUs(k)
                val expected = if (bar == 84L || bar == 86L) 3 else 4
                val paused = PlanMath.planSeek(play, us, 2)
                assertEquals(expected, readBeat(paused, us.toDouble()).count)
                assertEquals(g.countAt(k - 1), readBeat(paused, us - 1.0).count)
                assertEquals(expected, readBeat(play, g.beatTimeUs(k)).count)
                assertEquals(0, readBeat(play, g.beatTimeUs(k)).active)
                assertEquals("从第 $bar 小节开始", startHint(g, us, null))
                assertEquals(bar.toInt(), timelineLength(g, g.scoreTimeUs(g.firstOf(bar + 1)), 0))
            }
            assertEquals(86, timelineLength(g, 0, 86))
            if (g.effectiveBpm == 172.0) {
                assertEquals(115_813_953L, g.scoreTimeUs(g.firstOf(84)))
                assertEquals(118_255_813L, g.scoreTimeUs(g.firstOf(86)))
            }
        }
    }

    @Test fun fixedSourceInPrecutVideoUsesTheStrictReferenceEvenAfterTempoChanges() {
        val g = Grid(120).withArrangement(listOf(tempo(18000)))
        val plan = PlanMath.planPlay(0, g, 0, 777)
        val strict = ScorePoint().timing(g)
        val local = IndependentVideo.detach(plan, 10e6, strict, 200_000_000, Grid(120), ScorePoint())
        val lock = local.switchTo(VideoMode.BEAT, 10_000_000, plan, 0.0, true)!!
        assertEquals(0L, lock.diff)
        assertEquals(20e6, lock.fileNow(20_000_000, plan, 0.0), .00001)
        assertEquals(1.0, lock.timing!!.rateAt(20e6, 5000.0), 1e-7)
        val advance = local.rescue(BackStep.BEAT, true, 10_000_000, plan, 0.0)!!
        val delay = local.rescue(BackStep.BEAT, false, 10_000_000, plan, 0.0)!!
        assertEquals(2.0 / 3, advance.timing!!.rateAt(15.5e6, 5000.0), 1e-7)
        assertEquals(1.5, delay.timing!!.rateAt(16e6, 5000.0), 1e-7)
        assertEquals(1.0, delay.timing.rateAt(20e6, 5000.0), 1e-7)
        assertEquals(777L, plan.epoch)
        assertEquals(0L, plan.positionUs)
    }

    @Test fun pausedLocalStepPreservesClockMeterConfirmationAndBothCorrectionPoints() {
        for (base in cases) for (ramp in listOf(0,8)) {
            val g = base.withArrangement(changes + tempo(if (base.bpm < 150) 20623 else 10741,ramp))
            val second = g.scoreTimeUs(g.firstOf(90))
            val p = ScorePoint(1_777_000,second = SecondPoint(1_777_000L + (second * 1.011).roundToLong(), 90,1))
            assertNull(p.correctionError(g))
            val strict = p.timing(g)
            val now = 12_000_000L
            val pos = g.durationToBeat(31.35).toLong()
            val paused = PlanMath.planSeek(RoomPlan(grid = g),pos,13)
            val original = IndependentVideo.detach(paused,now.toDouble(),strict,1_000_000_000L,base,p)
            for (forward in listOf(false,true)) {
                val local = original.rescue(BackStep.BAR,forward,now,paused,0.0)!!
                assertEquals(if (forward) 4L else -4L,local.diff)
                assertFalse(local.playing)
                assertEquals(pos,paused.positionUs)
                val play = PlanMath.startAt(pos,g,null,now,14,true)
                val resumed = local.roomChanged(play)
                for (b in listOf(27.25,31.0,32.125,36.77,42.0,120.9)) {
                    val t = g.durationToBeat(b)
                    val file = resumed.timing!!.at(t)
                    val expected = g.durationToBeat(b + local.diff!!)
                    assertEquals(strict.at(expected), file, .0001)
                    assertEquals(t,resumed.timing.scoreAt(file),.0001)
                    assertEquals(expected,resumed.audio.cueUs(t,strict),.0001)
                }
                val zero = resumed.move(BackStep.BAR,!forward,now,0,play)
                assertEquals(0L,zero.diff)
                assertSame(strict,zero.timing)
                val free = resumed.switchTo(VideoMode.FREE,now,play,0.0)!!
                assertEquals(local.diff,free.switchTo(VideoMode.BEAT,now,play,0.0)!!.diff)
            }
        }
    }

    @Test fun oneBeatClockRetainsFourBeatFileNavigationAndFollowsRoomTempoPoints() {
        val base = Grid(120,1)
        val room = base.withArrangement(listOf(tempo(18000)))
        val plan = PlanMath.planPlay(0,room,0,1)
        val point = ScorePoint(450000L)
        val strict = point.timing(room)
        val local = IndependentVideo.detach(plan,20e6,strict,60_000_000,Grid(120,4),point)
        assertEquals(4,local.grid.beatsPerBar)
        assertEquals(180.0,local.grid.speedAt(8),.001)
        val next = local.rescue(BackStep.BAR,true,20_000_000,plan,0.0)!!
        assertEquals(4L,next.diff)
        val mark = SongBookmark("a",0,bar=22,beat=1)
        assertEquals(strict.at(room.beatTimeUs(21)),mark.videoUs(room,next.grid,strict).toDouble(),1.0)
    }

    @Test fun warningOnlyAtRealTempoTransitionsOnEitherSideIncludingRamps() {
        val steady = Grid(120).withArrangement(changes)
        assertNull(steady.tempoWarningAt(331.0,1))
        assertNull(Grid(120).withArrangement(listOf(tempo(12000))).tempoWarningAt(32.0,0))
        val g = Grid(120).withArrangement(listOf(tempo(18000,8)))
        assertNull(g.tempoWarningAt(26.99,1))
        assertEquals(32L,g.tempoWarningAt(27.0,1))
        assertEquals(32L,g.tempoWarningAt(39.9,0))
        assertEquals(32L,g.tempoWarningAt(43.2,-4))
        assertNull(g.tempoWarningAt(45.01,-4))
    }
}
