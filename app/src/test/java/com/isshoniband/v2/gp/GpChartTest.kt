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
        assertEquals(-8.0, offset, 0.0)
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
        assertEquals(18.0, offset, 0.0)
        assertEquals(GpPlace(0,2,2,2.0,4), course.at(offset))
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

    @Test fun explicitFirstAndSecondEndingsSkipOnlyTheFirstTail() {
        val bars = listOf(bar(), bar(open = 1), bar(), bar(odd = 7), bar(count = 2), bar(odd = 8), bar())
        val c = chart(bars).course()
        assertNull(c.warning)
        assertEquals(listOf(0, 1, 2, 3, 4, 1, 2, 5, 6), c.order)
        assertEquals(18_000_000L, c.endUs(grid, 0.0))
        assertEquals(2, c.at(24.0)!!.pass)
        assertEquals(5, c.at(28.0)!!.bar)
        for ((i, change) in listOf(1 to bar(), 2 to bar(open = 1), 3 to bar(), 3 to bar(odd = 5),
            4 to bar(count = 3), 5 to bar(), 5 to bar(count = 2, odd = 8))) {
            val unsafe = chart(bars.toMutableList().apply { this[i] = change }).course()
            assertNotNull(unsafe.warning)
            assertEquals(0L, unsafe.endUs(grid, 0.0))
        }
    }

    @Test fun unreliableTimesNeverFollow() {
        for (bars in listOf(
            listOf(bar(5, 7)), listOf(bar(odd = 1)), listOf(bar(open = 1)),
            listOf(bar(count = 99)), listOf(bar(open = 1),bar(open = 1),bar(count = 2)),
            List(500) { if (it == 499) bar(count = 32) else bar() }
        )) {
            val x = chart(bars).copy(tracks = listOf(track.copy(active = emptyList()))).course()
            assertNotNull(x.warning)
            assertEquals(0L, x.endUs(grid, 0.0))
        }
        assertNotNull(chart().copy(tempoChange = true).course().warning)
        assertNotNull(chart().copy(bpm = Double.NaN).course().warning)
    }

    private fun variable(bars: List<List<Int>>, ticks: List<Int> = emptyList()) =
        chart(bars).copy(ticks = ticks, tracks = listOf(track.copy(active = listOf(bars.lastIndex)))).course()

    @Test fun sparseBarsStillUseTheFullDistanceBetweenBarLines() {
        val c = variable(List(106) { bar() }, List(106) { 3840 })
        assertNull(c.warning)
        assertEquals(4, c.meter)
        assertEquals(424.0, c.length, 0.0)
        assertEquals(212_000_000L, c.endUs(grid, 0.0))
        for (i in 0 until 106) {
            assertEquals(i, c.at(i * 4 + 3.99)!!.bar)
            assertEquals(i, c.at(i * 4.0)!!.bar)
        }
        assertNull(c.at(424.0))
    }

    @Test fun changingMeterKeepsStrictRoomClockAndPrintedBars() {
        val c = variable(listOf(bar(), bar(3), bar(), bar(6, 8)))
        assertNull(c.warning)
        assertTrue(c.continuous)
        assertEquals(7.0, c.start(2), 0.0)
        assertEquals(14.0, c.length, 0.0)
        assertEquals(1, c.at(6.999)!!.bar)
        assertEquals(2, c.at(7.0)!!.bar)
        assertEquals(13.5, c.point(3, 5)!!, 0.0)
        assertEquals("4 小节 · 6 拍", c.at(13.5)!!.label())
        assertNull(c.point(3, 6))
        val offset = c.anchor(3, 1, 3, 4, 4)!!
        assertEquals(.5, offset, 0.0)
        assertTrue(GpAlignment(offset, 4, 120.0, 3, 1).fits(grid, c))
        assertEquals(6_750_000L, c.endUs(grid, offset))
        assertNull(c.anchor(3, 1, 1, 5, 4))
        assertEquals(0.5, c.anchor(3, 1, 1, 12, 12)!!, 0.0)
    }

    @Test fun partialBarsAndRepeatsKeepHalfBeatBoundariesAcrossEveryVisit() {
        val c = variable(listOf(bar(), bar(7, 8, open = 1), bar(3, count = 2), bar()),
            listOf(480, 3360, 2880, 1440))
        assertNull(c.warning)
        assertEquals(listOf(0, 1, 2, 1, 2, 3), c.order)
        assertEquals(listOf(0.0, .5, 4.0, 7.0, 10.5, 13.5), c.order.indices.map(c::start))
        assertEquals(15.0, c.length, 0.0)
        assertNull(c.point(0, 1))
        assertNull(c.point(5, 2))
        assertEquals(2, c.at(7.0)!!.pass)
        assertEquals(6, c.at(10.499)!!.printedBeat)
        assertEquals(10.0, c.anchor(3, 6, 1, 1, 4)!!, 0.0)
        assertEquals(13.5, c.start(c.nextActive(track.copy(active = listOf(3)))[0]), 0.0)
        for (g in listOf(grid, grid.withAutoTempo(9913), grid.withAutoTempo(32500))) {
            for (v in c.order.indices) {
                val us = kotlin.math.floor(c.start(v) * g.beatUs)
                assertEquals(v, c.at(gpBeat(us, g))!!.visit)
                assertEquals(v - 1, c.at(gpBeat(us - 1, g))?.visit ?: -1)
            }
        }
    }

    @Test fun fractionalOffsetRescueChangesOnlyThisDevice() {
        val c = variable(listOf(bar(), bar(3), bar(), bar(), bar()), listOf(480, 2880, 3840, 3840, 3840))
        val source = grid.copy(beatsPerBar = 1)
        val map = GpTimeline(source, c, c.anchor(1, 0, 1, 1, 4)!!)
        val room = PlanMath.startAt(2_625_000L, grid, null, 0, 1, true)
        val now = room.videoTimeUs(0.0)
        assertEquals(5.75, map.position(now, grid), 0.0)
        assertEquals(2_875_000L, map.projected(SongBookmark("intro", 2625), grid))
        for (step in listOf(BackStep.BEAT, BackStep.FOUR_BARS)) {
            val moved = map.detach(room, 0, 0.0).rescue(step, true, 0, room, 0.0)!!
            assertEquals(VideoMode.BEAT, moved.mode)
            assertEquals(if (step == BackStep.BEAT) 1L else 4L, moved.diff)
            assertTrue(moved.roomChanged(PlanMath.planPause(room, 0, 2)).following)
            assertEquals(0L, moved.move(step, false, 0, 0, room).diff)
            assertEquals(4, room.grid.beatsPerBar)
            assertEquals(2_625_000L, room.positionUs)
        }
    }

    @Test fun savedWholeBeatAlignmentsAndCachedLengthsRemainReadable() {
        val old = Json.decodeFromString<GpAlignment>("""{"offset":-8,"meter":4,"tempo":120,"visit":0,"beat":0}""")
        val file = Json.decodeFromString<GpFile>("""{"id":"x","name":"x","bytes":1,"meter":4,"bpmCenti":12000,"beats":40}""")
        assertTrue(old.fits(grid, course))
        assertTrue(file.matches(old))
        assertEquals(grid.effectiveBpm, file.grid()!!.effectiveBpm, 0.0)
        val mixed = file.copy(meter = 1, beats = 7.5, visits = 3)
        assertTrue(mixed.grid()!!.singleBeat)
        assertTrue(mixed.matches(old.copy(offset = 2.5, visit = 2, beat = 5)))
        assertFalse(mixed.matches(old.copy(offset = 7.5)))
        assertFalse(mixed.matches(old.copy(visit = 3)))
    }

    @Test fun pickupIsNotPrintedAsBarOne() {
        val doc = chart(listOf(bar(), bar(), bar(3))).copy(
            tracks = listOf(track.copy(active = listOf(1))), ticks = listOf(480, 3840, 2880),
            numbers = listOf("弱起", "1", "2"))
        val c = doc.course()
        assertEquals("弱起 · 1 拍", c.at(.25)!!.label())
        assertEquals("1 小节 · 1 拍", c.at(.5)!!.label())
        assertEquals("第 2 小节", c.title(2))
        assertEquals("第 1 小节有速度变化", doc.copy(tempoChange = true, tempoBar = 2).course().warning)
    }

    @Test fun unresolvedTimingIdentifiesTheAffectedBar() {
        val issues = listOf("时值", "自由", "延长", "跳转", "结尾", "声部")
        issues.forEachIndexed { i, why ->
            val message = variable(listOf(bar(), bar(odd = i + 1))).warning!!
            assertTrue(message.contains("第 2 小节") && message.contains(why))
        }
        assertTrue(chart().copy(tempoChange = true, tempoBar = 4).course().warning!!.contains("第 4 小节"))
        assertNotNull(variable(listOf(bar()), listOf(0)).warning)
        assertNotNull(variable(listOf(bar()), listOf(3841)).warning)
        assertThrows(IllegalArgumentException::class.java) { variable(listOf(bar()), listOf(960, 960)) }
    }

    @Test fun storedLayoutsDefaultToAutomaticAndPreserveTrackAndZoom() {
        val old = Json.decodeFromString<GpViewOptions>("""{"track":1,"zoom":120,"profile":1}""")
        assertEquals(GpLayout.AUTO, old.layout)
        for (layout in GpLayout.entries) {
            val view = old.copy(layout = layout)
            val value = Json.encodeToString(GpViewOptions.serializer(), view)
            assertEquals(view, Json.decodeFromString<GpViewOptions>(value))
        }
    }

    @Test fun loopLookaheadUsesTheSameOriginAsAudioAndDoesNotChangeThePlayPlan() {
        val loop = PracticeLoop("a","b",6_000_000,12_000_000)
        val g = grid.copy(countInBeats = 3)
        val plan = PlanMath.loopPlay(g, loop, 0, 2)
        val timeline = GpTimeline(grid, course, .5)
        assertEquals(GpCycle(9.5,24.5,12.5),timeline.cycle(plan))
        assertEquals(GpCycle(10.5,25.5,13.5),timeline.cycle(plan,1L))
        assertEquals(timeline.position(plan.musicEntry(1).toDouble(),g),timeline.cycle(plan)!!.from,0.0)
        assertNull(timeline.cycle(plan.copy(loop = null)))
        assertNull(GpTimeline(grid,course,29.0).cycle(plan))
        assertNull(GpTimeline(grid,course,-25.0).cycle(plan))
        assertEquals(loop,plan.loop)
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
            val map = GpTimeline(grid, course, 0.0)
            val shifted = map.detach(plan, 0, 0.0).rescue(step, forward, 0, plan, 0.0)!!
            val delta = step.beats(grid) * if (forward) 1 else -1
            assertEquals(VideoMode.BEAT, shifted.mode)
            assertTrue(shifted.following)
            assertEquals(delta, shifted.diff)
            assertEquals(20.5 + delta, map.position(plan.videoTimeUs(0.0), grid, shifted.diff!!), 0.0)
            assertEquals(10_250_000L, plan.positionUs)
            assertNull(shifted.switchTo(VideoMode.SYNC, 0, plan, 0.0))
        }
        val map = GpTimeline(grid, course, 0.0)
        for ((us, forward) in listOf(250_000L to false, 19_500_000L to true)) {
            val room = PlanMath.startAt(us, grid, null, 0, 2, true)
            assertNull(map.detach(room, 0, 0.0).rescue(BackStep.BEAT, forward, 0, room, 0.0))
        }
    }

    @Test fun waitToEnterAndPausePreservesOffset() {
        val map = GpTimeline(grid, course, 0.0)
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
        val map = GpTimeline(grid, course, 0.0)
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
            val map = GpTimeline(native, long, offset.toDouble())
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
        val map = GpTimeline(grid, course, 4.0)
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
        val a = GpAlignment(-8.0,4,120.0,0,0)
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

    @Test fun gpReadsReversedStreamingSizesButChecksActualContent() {
        val f = File.createTempFile("gp-descriptor", ".gp").apply { deleteOnExit() }
        val payload = "<GPIF>                                                                                                                                                                                                                                                                </GPIF>".toByteArray()
        ZipOutputStream(f.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("Content/score.gpif"))
            out.write(payload)
        }
        val bytes = f.readBytes()
        val directory = bytes.size - 22 - 46 - "Content/score.gpif".length
        assertArrayEquals(byteArrayOf(80, 75, 1, 2), bytes.copyOfRange(directory, directory + 4))
        val sizes = bytes.copyOfRange(directory - 8, directory)
        assertFalse(sizes.take(4) == sizes.takeLast(4))
        sizes.copyInto(bytes, directory - 8, 4, 8)
        sizes.copyInto(bytes, directory - 4, 0, 4)
        f.writeBytes(bytes)
        validateGp(f)

        // Reject both a wrong CRC and a wrong uncompressed length in the directory.
        for (offset in listOf(16, 24)) {
            val changed = bytes.copyOf()
            changed[directory + offset] = (changed[directory + offset].toInt() xor 1).toByte()
            f.writeBytes(changed)
            assertThrows(IllegalArgumentException::class.java) { validateGp(f) }
        }
    }
}
