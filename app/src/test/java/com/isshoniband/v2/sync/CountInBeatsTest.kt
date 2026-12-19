package com.isshoniband.v2.sync

import com.isshoniband.v2.prefs.*
import com.isshoniband.v2.ui.previewPlan
import com.isshoniband.v2.ui.readBeat
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class CountInBeatsTest {
    private val samples = TempoSamples.four + listOf(Grid(bpm = 172), Grid(bpm = 182))

    @Test fun presetsFollowTheMeterAndStepsKeepAnExactBeatCount() {
        val old = Json.decodeFromString(TrackPreset.serializer(),
            """{"name":"old","beatsPerBar":4,"countInBars":2}""").grid()
        assertEquals(8, old.totalCountInBeats)
        assertEquals(6, old.withBeats(3).totalCountInBeats)
        val adjusted = old.withCountInBeats(7)
        assertEquals(7, adjusted.withBeats(3).totalCountInBeats)
        assertEquals(0, previewPlan(adjusted).grid.totalCountInBeats)
        var single = adjusted.withBeats(1)
        for (n in 8..97) {
            single = single.withCountInBeats(single.totalCountInBeats + 1)
            assertEquals(n.coerceAtMost(96), single.totalCountInBeats)
        }
        assertEquals(0, single.withCountInBeats(-1).totalCountInBeats)
    }

    @Test fun exactCountSurvivesSongSaveArchiveAndRoomPlan() {
        var library = SongLibrary()
        fun open() = HostSongBook(library) { saved, _ -> library = saved }
        for (tempo in samples) {
            val grid = tempo.withCountInBeats(7)
            open().save("song", grid)
            assertEquals(grid, open().select("song")!!.grid())
            val pkg = SongPackage(1, library.tracks.single(), emptyList())
            val manifest = Json.encodeToString(SongPackage.serializer(), pkg)
            assertEquals(grid, Json.decodeFromString(SongPackage.serializer(), manifest).checked().song.grid())
            val invalid = pkg.copy(song = pkg.song.copy(countInBeats = 97))
            assertTrue(runCatching { invalid.checked() }.isFailure)
            val plan = PlanMath.planPlay(0, grid, 0, 1)
            val wire = Json.encodeToString(RoomPlan.serializer(), plan)
            assertEquals(plan, Json.decodeFromString(RoomPlan.serializer(), wire))
            assertEquals("预备 · 7 拍", readBeat(plan, grid.beatTimeUs(-7) + 10).caption)
            assertFalse(grid.isDownbeat(-7))
            assertTrue(grid.isDownbeat(-4))
        }
    }

    @Test fun countOnlyCoversExactBeatsAtStartResumeAndEachLoop() {
        for (tempo in samples) for (meter in listOf(1, 4, 12)) for (n in listOf(0, 1, 7, 9, 96)) {
            val g = tempo.withBeats(meter).withCountInBeats(n)
            val a = g.scoreTimeUs(110) + 12345
            val loop = PracticeLoop("a", "b", a, a + 12_000_000)
            for (p in listOf(PlanMath.planPlay(0, g, 0, 1), PlanMath.planPlay(a, g, 0, 2),
                PlanMath.loopPlay(g, loop, 0, 3))) {
                val restricted = p.copy(grid = g.copy(countOnly = true))
                for (turn in if (p.loop == null) 0L..0L else 0L..2L) {
                    val first = g.beatIndexAtOrAfter(p.nominalEntry(turn).toDouble())
                    val beats = first - n - 1..first
                    val expected = (first - n until first).toList()
                    assertEquals(expected, beats.filter { restricted.clickAllowed(g.beatTimeUs(it), turn) })
                    assertEquals(expected, beats.filter { p.clickAllowed(g.beatTimeUs(it), turn, true) })
                }
            }
        }
    }
}
