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
        val plan = RoomPlan(grid = grid, positionUs = 10_250_000)
        for (step in BackStep.entries) for (forward in listOf(false,true)) {
            val position = gpBeat(plan.positionUs.toDouble(), grid)
            val shifted = GpPlay().step(step,forward,grid,position,0,120.0,40)!!
            val delta = step.beats(grid).toInt() * if (forward) 1 else -1
            assertEquals(VideoMode.BEAT,shifted.mode)
            assertTrue(shifted.joined)
            assertEquals(delta,shifted.shift)
            assertEquals(position + delta,shifted.position(position,10_000,120.0),0.0)
            assertEquals(10_250_000L,plan.positionUs)
            val restored = shifted.switch(VideoMode.SYNC,position,40)
            assertEquals(GpPlay(),restored)
        }
        assertNull(GpPlay().step(BackStep.BEAT,false,grid,.5,0,120.0,40))
        assertNull(GpPlay().step(BackStep.BEAT,true,grid,39.0,0,120.0,40))
    }

    @Test fun waitToEnterAndPausePreservesOffset() {
        val x=GpPlay().switch(VideoMode.BEAT,7.25,40)
        assertFalse(x.follows)
        assertEquals(7.25,x.position(11.5,0,120.0),0.0)
        val y=x.enter(11.5)
        assertTrue(y.follows)
        assertEquals(-4,y.shift)
        assertEquals(7.5,y.position(11.5,20_000_000,120.0),0.0)
        assertEquals(8.5,y.position(12.5,21_000_000,120.0),0.0)
    }

    @Test fun freeOnlyAdvancesByItsOwnClock() {
        val free=GpPlay().switch(VideoMode.FREE,5.5,40).toggle(100,120.0,40)
        assertEquals(9.5,free.position(99.0,2_000_100,120.0),0.0)
        val paused=free.toggle(2_000_100,120.0,40)
        assertEquals(9.5,paused.position(0.0,30_000_000,120.0),0.0)
        assertEquals(0.0,paused.copy(head=40.0).toggle(0,120.0,40).head,0.0)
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
