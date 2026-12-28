package com.isshoniband.v2.gp

import com.isshoniband.v2.sync.*
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.decodeFromString
import org.junit.Assert.*
import org.junit.Test

class GpChartTest {
    private val grid = Grid()
    private val track = GpTrack("吉他", "6 弦", true, listOf(2, 5))
    private fun bar(meter: Int = 4, unit: Int = 4, open: Int = 0, count: Int = 0, odd: Int = 0) =
        listOf(meter, unit, open, count, odd)
    private val standard = listOf(bar(open = 1), bar(), bar(), bar(count = 2), bar(), bar())
    private fun chart(bars: List<List<Int>> = standard) = GpChart(120.0, false, bars, listOf(track))
    private val course = chart().course()

    @Test fun roomHasTwoBarIntroAndTwoVisits() {
        val offset = course.anchor(0, 0, 3, 1)!!
        assertEquals(-8, offset)
        assertEquals(24_000_000L, course.endUs(grid, offset))
        val bars = listOf(-1, -1, 0, 1, 2, 3, 0, 1, 2, 3, 4, 5)
        repeat(48) { i ->
            val place = course.at(gpBeat(i * 500000.0, grid) + offset)
            assertEquals(bars[i / 4], place?.bar ?: -1)
            if (place != null) {
                assertEquals((i % 4).toDouble(), place.beat, .000001)
                assertEquals(if (i in 24..39) 2 else 1, place.pass)
            }
        }
        assertNull(course.at(40.0))
    }

    @Test fun pickThirdBeatOfSecondVisitAsFirstBeat() {
        val offset = course.anchor(4, 2, 1, 1)!!
        assertEquals(18, offset)
        assertEquals(GpPlace(0,2,2,2.0,4), course.at(offset.toDouble()))
        assertEquals(11_000_000L, course.endUs(grid, offset))
        assertNull(course.anchor(10, 0, 1, 1))
        assertNull(course.anchor(3, 4, 1, 1))
        assertNull(course.anchor(1, 0, 1, 5))
    }

    @Test fun activeMeasuresKeepAllSilentBarsAcrossRepeats() {
        assertArrayEquals(intArrayOf(2,2,2,6,6,6,6,9,9,9), course.nextActive(track))
        assertTrue(course.nextActive(track.copy(active = emptyList())).all { it == -1 })
    }

    @Test fun stableOrderWhenRepeatHasThreeVisits() {
        val x = chart(listOf(bar(), bar(open = 1), bar(count = 3), bar(), bar(open = 1), bar(count = 2))).course()
        assertEquals(listOf(0,1,2,1,2,1,2,3,4,5,4,5), x.order)
        assertEquals(3, x.at(24.0)!!.pass)
        assertEquals(2, x.at(44.0)!!.pass)
    }

    @Test fun unreliableTimesNeverFollow() {
        for (bars in listOf(
            listOf(bar(6, 8)), listOf(bar(3),bar()), listOf(bar(odd = 1)), listOf(bar(open = 1)),
            listOf(bar(count = 99)), listOf(bar(open = 1),bar(open = 1),bar(count = 2)),
            List(500) { if (it == 499) bar(count = 32) else bar() }
        )) {
            val x = chart(bars).copy(tracks = listOf(track.copy(active = emptyList()))).course()
            assertNotNull(x.warning)
            assertEquals(0L, x.endUs(grid, 0))
        }
        assertNotNull(chart().copy(tempoChange = true).course().warning)
        assertNotNull(chart().copy(bpm = Double.NaN).course().warning)
    }

    @Test fun metadataFromOfflineBridge() {
        val json = Json { ignoreUnknownKeys = true }
        val doc = json.decodeFromString<GpChart>("""{"type":"score","bpm":92,"tempoChange":false,"bars":[[3,4,0,0,0]],"tracks":[{"name":"贝斯","detail":"4 弦","canTab":true,"active":[0]}]}""")
        assertEquals(3, doc.course().meter)
        assertThrows(IllegalArgumentException::class.java) { doc.copy(bars = listOf(listOf(1))).course() }
        assertThrows(IllegalArgumentException::class.java) { doc.copy(tracks = emptyList()).course() }
        assertThrows(IllegalArgumentException::class.java) { doc.copy(bars = List(2500) { bar() }).course() }
    }

    @Test fun eachRescueStepPreservesPhaseAndNeverMovesTheRoom() {
        val plan = PlanMath.startAt(10_250_000, grid, null, 0, 1, true)
        for (step in BackStep.entries) for (forward in listOf(false, true)) {
            val map = GpTimeline(grid, course, 0)
            val shifted = map.detach(plan, 0, 0.0).rescue(step, forward, 0, plan, 0.0)!!
            val delta = step.beats(grid) * if (forward) 1 else -1
            assertEquals(VideoMode.BEAT, shifted.mode)
            assertTrue(shifted.following)
            assertEquals(delta, shifted.diff)
            assertEquals(20.5 + delta, map.position(plan.videoTimeUs(0.0), grid, shifted.diff!!), 0.0)
            assertEquals(10_250_000L, plan.positionUs)
            assertNull(shifted.switchTo(VideoMode.SYNC, 0, plan, 0.0))
        }
        val map = GpTimeline(grid, course, 0)
        for ((us, forward) in listOf(250_000L to false, 19_500_000L to true)) {
            val room = PlanMath.startAt(us, grid, null, 0, 2, true)
            assertNull(map.detach(room, 0, 0.0).rescue(BackStep.BEAT, forward, 0, room, 0.0))
        }
    }

    @Test fun waitToEnterAndPausePreservesOffset() {
        val map = GpTimeline(grid, course, 0)
        val stopped = RoomPlan(grid = grid)
        val waiting = map.detach(stopped, 0, 0.0).switchTo(VideoMode.BEAT, 0, stopped, 0.0, true)!!
        assertFalse(waiting.following)
        assertEquals(waiting, waiting.toggle(0, 0, stopped))
        val room = PlanMath.startAt(2_000_000L, grid, null, 0, 1, true)
        val joined = waiting.toggle(0, 0, room)
        assertTrue(joined.following)
        assertEquals(-4L, joined.diff)
        val paused = PlanMath.planPause(room, 750_000, 2)
        val frozen = joined.roomChanged(paused)
        assertTrue(frozen.following)
        assertFalse(frozen.playing)
        assertEquals(750_000L, frozen.head(30_000_000, paused, 0.0))
        assertEquals(-4L, frozen.roomChanged(room).diff)
        assertFalse(frozen.roomChanged(PlanMath.planStop(paused, 3)).following)
    }

    @Test fun freeOnlyAdvancesByItsOwnClock() {
        val map = GpTimeline(grid, course, 0)
        val stopped = RoomPlan(grid = grid)
        val free = map.detach(stopped, 0, 0.0).seek(2_750_000).toggle(100, 0)
        assertEquals(9.5, map.filePosition(free.fileNow(2_000_100, stopped, 0.0)), 0.0)
        val paused = free.toggle(2_000_100, 0)
        assertEquals(9.5, map.filePosition(paused.fileNow(30_000_000, stopped, 0.0)), 0.0)
        assertEquals(0L, paused.seek(map.durationUs).toggle(0, 0).position(0))
        assertEquals(4_500_000L, paused.move(BackStep.BEAT, false, 0, 0).position(0))
    }

    @Test fun shiftedFirstBeatSurvivesRescuePauseAndRejoinAtDifferentTempos() {
        val roomGrid = grid.withAutoTempo(12037)
        val native = grid.withAutoTempo(9931)
        val long = chart(List(150) { bar() }).course()
        for (offset in listOf(-8, 0, 18)) {
            val map = GpTimeline(native, long, offset)
            val room = PlanMath.startAt(20_012_345L, roomGrid, null, 800, 9, true)
            val now = 10_800L
            val latency = 131.0
            val reference = room.videoTimeUs(now - latency)
            val current = map.position(reference, roomGrid)
            for (step in BackStep.entries) for (dir in listOf(false, true)) {
                val moved = map.detach(room, now, latency).rescue(step, dir, now, room, latency)!!
                val shift = step.beats(native) * if (dir) 1 else -1
                assertEquals(shift, moved.diff)
                assertEquals(current + shift, map.position(reference, roomGrid, shift), 1e-9)
                assertEquals(current + shift, map.filePosition(moved.fileNow(now, room, latency)), .00001)
                assertEquals(0L, moved.move(step, !dir, now, 0, room, latency).diff)
                val frozen = moved.roomChanged(PlanMath.planPause(room, now, 10))
                assertEquals(shift, frozen.diff)
                assertTrue(frozen.following)
            }
        }
    }

    @Test fun sameVideoClockHandlesFreeSwitchZeroDiffAndLoopGuard() {
        val map = GpTimeline(grid, course, 4)
        val room = PlanMath.startAt(4_250_000, grid, null, 0, 1, true)
        val here = map.detach(room, 0, 0.0)
        val beat = here.switchTo(VideoMode.BEAT, 0, room, 0.0, true)!!
        assertTrue(beat.following)
        assertEquals(0L, beat.diff)
        val free = here.switchTo(VideoMode.FREE, 0, room, 0.0, true)!!
        assertTrue(free.playing)
        assertEquals(6_250_000L, free.position(0))
        assertTrue(free.switchTo(VideoMode.BEAT, 100, room, 0.0)!!.following)
        val loop = room.copy(loop = PracticeLoop("a","b",2_000_000,5_000_000))
        assertNull(here.rescue(BackStep.BEAT, true, 0, loop, 0.0))
        assertEquals(6_000_000L, map.projected(SongBookmark("m", 4_000), grid))
    }

    @Test fun decimalTempoNoDriftOrOffByOneAtRoundedBoundary() {
        for (centi in listOf(3000, 9913, 13731, 32500)) {
            val g = grid.withAutoTempo(centi)
            for (n in listOf(-8L,-1L,0L,1L,5L,327L,4777L)) {
                val at = kotlin.math.floor(g.beatTimeUs(n))
                assertEquals(n.toDouble(),gpBeat(at,g),.00000001)
                assertTrue(gpBeat(at-1,g) < n)
            }
        }
    }

    @Test fun changingGridRequiresNewAlignment() {
        val a = GpAlignment(-8,4,120.0,0,0)
        assertTrue(a.fits(grid,course))
        assertTrue(a.fits(grid.copy(active=false,countInBeats=9),course))
        assertFalse(a.fits(grid.copy(beatsPerBar=3),course))
        assertFalse(a.fits(grid.withAutoTempo(12001),course))
    }

    @Test fun countInAndPracticeLoopUseSameRoomOrigin() {
        val g=grid.copy(countInBeats=8)
        val plan=PlanMath.startAt(17_500_000,g,null,0,1,false)
        assertEquals(16_000_000L,plan.targetUs)
        assertEquals(12_000_000L,plan.positionUs)
        val actual=course.at(gpBeat(plan.targetUs.toDouble(),g)-8)!!
        assertEquals(2,actual.bar)
        assertEquals(2,actual.pass)
        val loop=PracticeLoop("a","b",12_000_000,16_000_000)
        val p=PlanMath.loopPlay(g,loop,0,2)
        repeat(20) { i ->
            val where=course.at(gpBeat(p.timelineAtHostUs(4_000_000.0+i*8_000_000.0),g)-8)!!
            assertEquals(0,where.bar)
            assertEquals(2,where.pass)
        }
    }

    @Test fun invalidContainerAndMislabeledGpxAreRejected() {
        val f = File.createTempFile("gp-check",".gpx").apply { deleteOnExit() }
        f.writeText("<gpx><trk>invalid</trk></gpx>")
        assertThrows(IllegalArgumentException::class.java) { validateGp(f) }
        f.writeBytes("BCFZ".toByteArray() + ByteArray(20) { 127 })
        assertThrows(IllegalArgumentException::class.java) { validateGp(f) }
        f.writeBytes(byteArrayOf(24) + "FICHIER GUITAR PRO v5.10".toByteArray() + ByteArray(9))
        validateGp(f)
    }

    @Test fun archivesNeedARealEntryAndNeverUseExtractedPaths() {
        val f=File.createTempFile("gp-check",".gp").apply { deleteOnExit() }
        fun write(name: String) {
            ZipOutputStream(f.outputStream()).use {
                it.putNextEntry(ZipEntry(name))
                it.write("<GPIF/>".toByteArray())
            }
        }
        for (name in listOf("Other.gpif","Content/../score.gpif","/Content/score.gpif","C:/score.gpif")) {
            write(name)
            assertThrows(IllegalArgumentException::class.java) { validateGp(f) }
        }
        write("Content/score.gpif")
        validateGp(f)
    }
}
