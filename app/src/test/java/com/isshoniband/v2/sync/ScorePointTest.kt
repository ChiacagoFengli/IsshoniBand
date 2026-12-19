package com.isshoniband.v2.sync

import com.isshoniband.v2.audio.trackFrameAt
import com.isshoniband.v2.video.scoreTarget
import com.isshoniband.v2.ui.previewPlan
import com.isshoniband.v2.prefs.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.floor

class ScorePointTest {
    private val g = Grid(bpm = 120, countInBars = 1)

    @Test fun differentIntrosAndLateFiles() {
        val start = PlanMath.planPlay(0, g, 100_000, 1)
        val drum = ScorePoint(3_500_000)
        val guitar = ScorePoint(10_000_000)
        val voice = ScorePoint(2_000_000, 9, 1)
        assertEquals(1_500_000L, start.positionUs + drum.offsetUs(g))
        assertEquals(8_000_000L, start.positionUs + guitar.offsetUs(g))
        assertEquals(-14_000_000L, voice.offsetUs(g))
        assertEquals(0L, ScorePoint().offsetUs(g))
        assertEquals(114_000_000L, voice.endUs(100_000_000L, g))
        assertEquals(90_000_000L, guitar.endUs(100_000_000L, g))
        for (point in listOf(drum, guitar, voice, ScorePoint())) {
            val offset = point.offsetUs(g)
            val t = point.scoreUs(g).toDouble()
            assertEquals(point.fileUs, scoreTarget(0, t, offset, 0, 250_000_000))
            for (rate in listOf(44100, 48000)) {
                val frame = trackFrameAt(t, offset, rate)
                assertEquals(point.fileUs.toDouble(), frame * 1_000_000 / rate, 1e-6)
            }
        }
        assertTrue(trackFrameAt(0.0, voice.offsetUs(g), 48000) < 0)
        assertEquals(0L, scoreTarget(0, 0.0, voice.offsetUs(g), 0, 250_000_000))
    }

    @Test fun quarterNoteAndPickup() {
        val entry = ScorePoint(1_500_000, 9, 3)
        assertEquals(17_000_000L, entry.scoreUs(g))
        val preview = previewPlan(g.copy(anchorUs = entry.fileUs, previewBeat = entry.beatIn(g)))
        assertEquals(2, preview.grid.posInBar(0))
        assertEquals(0, preview.grid.posInBar(2))
        assertFalse(preview.clickAllowed(1_000_000.0))
        assertTrue(preview.clickAllowed(1_500_000.0))
        assertEquals(0, preview.grid.countInBars)
        val narrower = g.copy(beatsPerBar = 2)
        assertEquals(2, entry.beatIn(narrower))
        assertEquals(3, entry.beatIn(g))
        val pickup = ScorePoint(500_000)
        val play = PlanMath.planPlay(0, g, 0, 1)
        assertEquals(0L, play.videoTimeUs(1_500_000.0).toLong() + pickup.offsetUs(g))
        assertEquals(3, g.posInBar(-1L))
    }

    @Test fun longSongFractionalBeatsNeverSnapIntoPreviousBar() {
        for (tempo in TempoSamples.four + listOf(Grid(bpm = RoomBpmRange.first), Grid(bpm = RoomBpmRange.last))) for (meter in 1..12) {
            val grid = tempo.copy(countInBars = g.countInBars, beatsPerBar = meter)
            for (index in listOf(0L, 1L, 3L, 10L, 120L, 127L, 154L, 312L, 9999L)) {
                val mark = SongBookmark("b", 0, bar = index.toInt() + 1, beat = 1)
                val target = mark.exactUs(grid)
                val p = PlanMath.planPlay(target, grid, 500_000, 2)
                assertEquals("tempo=$tempo meter=$meter bar=$index", target, p.targetUs)
                assertEquals(index * meter - meter, grid.beatIndexAtOrAfter(p.clicksFromUs.toDouble()))
                assertTrue(p.clickAllowed(grid.beatTimeUs(index * meter - meter)))
                assertFalse(p.clickAllowed(grid.beatTimeUs(index * meter - meter - 1)))
                val middle = target + floor(grid.barUs * .75).toLong()
                assertEquals(target, grid.barStartUs(middle))
                assertEquals(middle, PlanMath.startAt(middle, grid, null, 0, 1, true).positionUs)
            }
        }
    }

    @Test fun joiningDuringPracticeContinuesFromTheSameClock() {
        val p = PlanMath.loopPlay(g, PracticeLoop("a","b", 2_250_000, 9_750_000), 600_000, 5)
        for (now in listOf(0L, 650_000, 2_700_000, 10_200_000, 30_000_000, 60_000_000)) {
            val next = PlanMath.withoutLoop(p, now, 6)
            assertNull(next.loop)
            assertEquals(p.timelineAtHostUs(now.toDouble()), next.timelineAtHostUs(now.toDouble()), 0.0)
            assertEquals(p.videoTimeUs(now.toDouble()), next.videoTimeUs(now.toDouble()), 0.0)
            assertTrue(next.timelineAtHostUs(now.toDouble() + 20_000_000) > 9_750_000)
        }
    }

    @Test fun oldPresetsOnlyMigrateUnambiguousBindings() {
        val lib = SongLibrary(listOf(TrackPreset("B", anchorUs = 500_000)), SongFiles(
            grids = mapOf("mix.mp4" to g.copy(anchorUs = 10_000_000)),
            presets = mapOf("voice.m4a" to "B")))
        assertEquals(ScorePoint(10_000_000), lib.legacyPoint("mix.mp4"))
        assertEquals(ScorePoint(500_000), lib.legacyPoint("voice.m4a"))
        assertNull(lib.legacyPoint("new.mp4"))
        val many = lib.copy(files = lib.files.copy(presets = lib.files.presets + ("guitar" to "B")))
        assertNull(many.legacyPoint("voice.m4a"))
        val point = ScorePoint(1_875_000, 34, 3)
        assertEquals(point, Json.decodeFromString(ScorePoint.serializer(), Json.encodeToString(ScorePoint.serializer(), point)))
        assertEquals(ScorePoint(), Json.decodeFromString(ScorePoint.serializer(), "{}"))
    }
}
