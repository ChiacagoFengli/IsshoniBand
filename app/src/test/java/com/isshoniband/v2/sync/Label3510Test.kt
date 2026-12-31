package com.isshoniband.v2.sync

import com.isshoniband.v2.prefs.*
import com.isshoniband.v2.rehearsal.CueEdit
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class Label3510Test {
    private val bar84 = SongBookmark("rehearsal", 115813, "过门", 84, 1, 3, true)
    private val text = Cue(SongBookmark("cue", 425), text = "下一段", offsetMs = 75,
        captionLength = 4, captionBeats = true)

    @Test fun secondsAreFixedBeatsFollowStepRampAndCountFromActualPosition() {
        val step = SongBookmark("faster", 0, bar = 1, beat = 3, tempoChange = 18000)
        val grid = Grid(120).withArrangement(listOf(step))
        val w = text.captionWindow(grid)!!
        assertEquals(500000L, w.start)
        assertEquals(2000000.0, w.end, 1.0)
        assertTrue(w.visible(0, 500000.0))
        assertFalse(w.visible(0, w.end))
        assertFalse(w.visible(500001L, 600000.0))
        for (ramp in listOf(0, 1, 3, 16)) {
            val g = grid.withArrangement(listOf(step.copy(rampBeats = ramp)))
            for (origin in listOf(0L, 1L, 3L)) {
                val actual = g.copy(anchorUs = 23000, previewOrigin = origin)
                val win = text.copy(offsetMs = 17).captionWindow(actual)!!
                assertEquals(4.0, actual.fractionalBeat(win.end) - actual.fractionalBeat(win.start.toDouble()), .00001)
                val fixed = text.copy(captionBeats = false).captionWindow(actual)!!
                assertEquals(4000000.0, fixed.end - fixed.start, 0.0)
            }
        }
    }

    @Test fun freePlaybackAndBeatAlignmentKeepRealSeconds() {
        val strict = TrackTiming(fileUs = 10000, rate = 1.5)
        val fixed = text.copy(captionLength = 3, captionBeats = false)
        val free = VideoAudio(RoomPlan(), null)
        val aligned = VideoAudio(RoomPlan(), TrackTiming(rate = 2.0))
        val a = fixed.captionWindow(Grid(), free, strict)!!
        val b = fixed.captionWindow(Grid(), aligned, strict)!!
        assertEquals(2000000.0, a.end - a.start, .01)
        assertEquals(4000000.0, b.end - b.start, .01)
        assertNull(fixed.copy(text = "  ").captionWindow(Grid()))
    }

    @Test fun packageKeepsTheUnitAndOldCaptionsReadWithoutIt() {
        val old = Json.decodeFromString(Cue.serializer(),
            """{"mark":{"id":"old","positionMs":123},"text":"进"}""")
        assertEquals(2, old.captionLength)
        assertFalse(old.captionBeats)
        val lane = CueLane("bass","贝斯", cues = listOf(old, text))
        val pack = SongPackage(2, TrackPreset("排练", lanes = listOf(lane)), emptyList())
        assertEquals(pack, Json.decodeFromString(SongPackage.serializer(),
            Json.encodeToString(SongPackage.serializer(), pack)).checked())
        for (value in listOf(0, -1, 10000)) {
            val bad = lane.copy(cues = listOf(text.copy(captionLength = value)))
            assertTrue(runCatching { listOf(bad).validateLanes(emptySet()) }.isFailure)
        }
    }

    @Test fun legacyCombinationsKeepBothEffectsAndStableIdsAcrossReads() {
        val legacy = bar84.copy(tempoChange = 13800, rampBeats = 5)
        val both = text.copy(audio = "a".repeat(64), bytes = 8000, take = CueTake.record(Grid(), 0.0, 250000))
        val track = TrackPreset("旧曲目", bookmarks = listOf(legacy), lanes = listOf(
            CueLane("keys","键盘",cues = listOf(both))))
        val migrated = track.singleFunctionLabels()
        assertEquals(migrated, track.singleFunctionLabels())
        assertEquals(migrated, migrated.singleFunctionLabels())
        assertEquals(bar84, migrated.bookmarks.first())
        assertEquals(2, migrated.bookmarks.map { it.id }.distinct().size)
        assertEquals(2, migrated.lanes.single().cues.map { it.mark.id }.distinct().size)
        val (voice, caption) = migrated.lanes.single().cues
        assertEquals(both.withoutCaption(), voice)
        assertEquals(text, caption.copy(mark = text.mark))
        assertTrue(voice.singleFunction() && caption.singleFunction())
        val g = migrated.grid()
        val previous = track.grid()
        for (i in 329L..345L) {
            assertEquals(previous.beatTimeUs(i), g.beatTimeUs(i), .001)
            assertEquals(previous.countAt(i), g.countAt(i))
        }
        assertEquals(3, g.countAt(g.firstOf(84)))
        assertEquals(4, g.countAt(g.firstOf(85)))
        assertTrue(migrated.bookmarks.all { it.issue(g) == null })
        assertEquals(track.lanes.voices(), migrated.lanes.voices())
    }

    @Test fun movingBothDirectionsIsOneWriteAndNeverOverwritesAnotherId() {
        val initial = SongLibrary(tracks = listOf(TrackPreset("排练", bookmarks = listOf(bar84))))
        var stored = initial
        var commits = 0
        val book = HostSongBook(initial) { next, _ -> commits++; stored = next }
        book.openSong("排练")
        val before = book.snapshot
        val count = commits
        val lanes = listOf(CueLane("g","吉他","分轨.mp4", cues = listOf(Cue(bar84.plain()))))
        assertTrue(book.moveLabel(before, emptyList(), emptyList(), lanes, Grid()))
        assertEquals(count + 1, commits)
        assertTrue(stored.files.containsPart("排练", "分轨.mp4"))
        assertTrue(stored.tracks.single().bookmarks.isEmpty())
        assertEquals(lanes, stored.tracks.single().lanes)
        assertFalse(book.moveLabel(before, lanes, listOf(bar84), emptyList(), Grid()))
        assertFalse(book.moveLabel(book.snapshot, emptyList(), listOf(bar84), emptyList(), Grid()))
        assertEquals(count + 1, commits)
        assertTrue(book.moveLabel(book.snapshot, lanes, listOf(bar84), emptyList(), Grid()))
        assertEquals(count + 2, commits)
        assertEquals(bar84.id, stored.tracks.single().bookmarks.single().id)
        assertTrue(stored.tracks.single().lanes.isEmpty())
        assertNotEquals(bar84.id, bar84.uniqueAgainst(listOf(bar84.id)).id)
    }

    @Test fun studioSwitchToVoiceClearsTextOnlyInDraftAndCancelRestoresIt() {
        val original = CueRow(CueLane("id", "本机", cues = listOf(text)), text)
        val voice = CueEdit(text, original).withImportedVoice(byteArrayOf(0, 1))
        assertTrue(voice.hasSound && voice.cue.text.isEmpty())
        assertEquals(text, voice.discarded()!!.cue)
        assertEquals(text.mark, voice.withoutVoice().cue.mark)
        assertEquals(LabelFunction.PLAIN, voice.withoutVoice().cue.function)
    }
}
