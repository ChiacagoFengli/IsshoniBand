package com.isshoniband.v2.sync

import com.isshoniband.v2.ui.previewPlan
import com.isshoniband.v2.ui.readBeat
import com.isshoniband.v2.prefs.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class MeasureLengthTest {
    private val tempos = TempoSamples.four + listOf(Grid(bpm = 172), Grid(bpm = 182), Grid().withAutoTempo(11973))

    @Test fun changingMeterNeverChangesTempoAndDownbeatMatchesTheRuler() {
        for (g in tempos) for (count in BeatsPerBarRange) for (selected in 1..count) {
            val grid = g.copy(countInBars = 2, anchorUs = 2_330_000, previewBeat = selected).withBeats(count)
            val plan = previewPlan(grid)
            assertEquals(g.beatUs, plan.grid.beatUs, 0.0)
            assertEquals(g.autoBpmCenti, plan.grid.autoBpmCenti)
            assertEquals(0, plan.grid.countInBars)
            assertEquals(2, grid.countInBars)
            assertFalse(plan.clickAllowed(grid.beatTimeUs(-1)))
            for (i in -count..count) {
                val expect = Math.floorMod(selected - 1 + i, count)
                assertEquals(expect, plan.grid.posInBar(i.toLong()))
                assertEquals(expect == 0 && count > 1, plan.grid.isDownbeat(i.toLong()))
            }
        }
    }

    @Test fun twoBarsMatchTheDisplayThenResumeAndLoopAtNonFourBeatBookmarks() {
        for (g in tempos) for (count in BeatsPerBarRange) {
            val grid = g.withBeats(count).copy(countInBars = 2)
            val p = PlanMath.planPlay(0, grid, 0, 1)
            for (n in 1..count * 2) {
                val reading = readBeat(p, grid.beatTimeUs(-n.toLong()) + 10)
                assertEquals("预备 · $n 拍", reading.caption)
                assertEquals(Math.floorMod(-n, count), reading.active)
            }
            val reading = readBeat(p, grid.beatUs * count + 10)
            assertEquals(if (count == 1) "第 2 拍" else "第 2 小节", reading.caption)
            assertEquals(0, reading.active)
            if (count == 1) assertEquals(-1, readBeat(p, grid.beatUs * 1.8).active)
            val a = SongBookmark("a", 0, bar = 9, beat = count)
            val b = SongBookmark("b", 0, bar = 20, beat = 1)
            val expected = grid.scoreTimeUs(9L * count - 1)
            assertEquals(expected, a.exactUs(grid))
            val seek = PlanMath.planBookmark(p, a, 2)
            val continued = PlanMath.planPlay(seek.positionUs, grid, 0, 3)
            assertEquals(grid.scoreTimeUs(8L * count), continued.targetUs)
            val range = PracticeLoop.between(a, b, grid, 0)!!
            val loop = PlanMath.loopPlay(grid, range, 0, 4)
            for (turn in 0L..2L) {
                assertEquals(expected, loop.nominalEntry(turn))
                val clicks = (0L..(10L * count)).filter { loop.clickAllowed(grid.beatTimeUs(it), turn, true) }
                assertEquals((7L * count - 1 until 9L * count - 1).toList(), clicks)
            }
        }
    }

    @Test fun singlePulseUsesTheSameAbsoluteBeatForBothAnchors() {
        for (g in tempos) for (count in 2..12) {
            val grid = g.withBeats(count)
            val one = grid.withBeats(1)
            val file = 3_500_000L
            val point = ScorePoint(file, 9, 1, SecondPoint(file + one.scoreTimeUs(80) - one.scoreTimeUs(8), 81, 1), 1)
            val resolved = point.inGrid(grid)
            assertEquals(8 / count + 1, resolved.bar)
            assertEquals(8 % count + 1, resolved.beat)
            assertEquals(one.scoreTimeUs(8), point.scoreUs(grid))
            assertEquals(1.0, point.timing(grid).rate, .000001)
            assertNull(point.correctionError(grid))
            assertEquals(point.copy(savedBeatsPerBar = null), resolved.copy(savedBeatsPerBar = count).inGrid(one))
        }
    }

    @Test fun beatMarkersStayOnTheirPulseWhenEnteringOrLeavingSingleMode() {
        for (g in tempos) for (count in 2..12) for (named in listOf(false, true)) {
            val source = g.withBeats(count)
            val single = g.withBeats(1)
            val fixed = SongBookmark("f", 810)
            val start = SongBookmark("a", 0, bar = 3, beat = count).resolve(source)
            val end = SongBookmark("b", 0, bar = 12, beat = 1).resolve(source)
            var library = SongLibrary()
            fun open() = HostSongBook(library) { db, _ -> library = db }
            val owner = open()
            owner.openFile("track.mp4")
            owner.applyPreview(source)
            for (mark in listOf(start, end, fixed)) owner.add(BookmarkDraft(owner.snapshot.revision, mark))
            if (named) owner.save("test", source)
            val range = PracticeLoop.between(start, end, source, 0)!!
            owner.rememberLoop(range)
            owner.applyPreview(single)
            val restored = open()
            if (named) restored.openSong("test") else restored.openFile("track.mp4")
            assertEquals(3 * count, restored.snapshot.items.single { it.id == "a" }.bar)
            assertEquals(range, restored.rememberedLoop(single, 0))
            assertTrue(restored.snapshot.items.contains(fixed))
            restored.applyPreview(source)
            assertTrue(restored.snapshot.items.containsAll(listOf(start, end, fixed)))
            assertEquals(range, restored.rememberedLoop(source, 0))
        }
    }

    @Test fun unboundSingleBeatNineBecomesBarThreeBeatThree() {
        val g = Grid(beatsPerBar = 1)
        val mark = SongBookmark("a", 4000, bar = 9, beat = 1)
        assertEquals(mark.copy(bar = 3, beat = 3), mark.resolve(g.withBeats(3), g))
        var records = SongLibrary()
        val file = HostSongBook(records) { db, _ -> records = db }
        file.openFile("bass.flac")
        file.applyPreview(g)
        file.add(BookmarkDraft(file.snapshot.revision, mark))
        file.newSong("bass", "bass.flac", Grid(), g.withBeats(3))
        assertEquals(3, records.tracks.single().bookmarks.single().bar)
        assertEquals(3, records.tracks.single().bookmarks.single().beat)
        assertEquals(4000L, records.tracks.single().bookmarks.single().positionMs)
    }

    @Test fun shortMeasuresAndPreviouslyValidLongMeasureCorrections() {
        for (grid in tempos) for (meter in 2..12) {
            val g = grid.withBeats(meter)
            val length = minOf(4, meter)
            val later = SecondPoint(g.scoreTimeUs(length.toLong()), length / meter + 1, length % meter + 1)
            val point = ScorePoint(0, 1, 1, second = later)
            assertNull(point.correctionError(g))
            assertEquals(1.0, point.timing(g).rate, .000001)
        }
    }

    @Test fun sharingPreservesIndependentMeterAndAcceptsOldPackages() {
        for (n in BeatsPerBarRange) {
            val song = TrackPreset("song", beatsPerBar = n, countInBars = 2)
            val source = 13 - n
            val track = PackedTrack("mix.flac", 300, ScorePoint(1000, 9, 1, savedBeatsPerBar = source),
                sourceCenti = 18190, sourceBeatsPerBar = source)
            val data = SongPackage(1, song, listOf(track)).checked()
            val encoded = Json.encodeToString(SongPackage.serializer(), data)
            val restored = Json.decodeFromString(SongPackage.serializer(), encoded).checked()
            val library = SongLibrary().restore(restored, listOf(track.name)).first
            assertEquals(n, library.tracks.single().beatsPerBar)
            assertEquals(source, library.files.grids[track.name]!!.beatsPerBar)
            assertEquals(181.90, library.files.grids[track.name]!!.effectiveBpm, 0.0)
            assertEquals(n, track.copy(sourceBeatsPerBar = null).sourceGrid(n)!!.beatsPerBar)
            assertTrue(runCatching { data.copy(tracks = listOf(track.copy(sourceBeatsPerBar = 13))).checked() }.isFailure)
        }
    }
}
