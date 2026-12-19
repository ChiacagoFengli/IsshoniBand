package com.isshoniband.v2.prefs

import com.isshoniband.v2.sync.*
import org.junit.Assert.*
import org.junit.Test

class SongProjectsTest {
    @Test fun personalAndBandKeepIndependentPartsAndQuickDrafts() {
        var data = SongLibrary()
        fun open(solo: Boolean) = HostSongBook(data, solo) { lib, _ -> data = lib }
        val host = open(false)
        host.add(BookmarkDraft(host.snapshot.revision, SongBookmark("a", 1234)), "引子")
        host.newSong("合奏", "band.flac", Grid())
        val solo = open(true)
        assertTrue(solo.snapshot.items.isEmpty())
        solo.openSong("合奏")
        solo.choosePart("solo.mp4")
        solo.add(BookmarkDraft(solo.snapshot.revision, SongBookmark("b", 5000)), "副歌")
        solo.choosePart("")
        val back = open(false)
        assertEquals("引子", back.snapshot.items.single().name)
        back.openSong("合奏")
        assertEquals("副歌", back.snapshot.items.single().name)
        assertEquals("band.flac", data.files.selection("合奏", false))
        assertEquals("solo.mp4", data.files.selection("合奏", true))
        assertFalse(data.files.maySaveReference("另一首", "solo.mp4"))
        assertTrue(data.files.maySaveReference("合奏", "solo.mp4"))
        assertEquals("band.flac", data.assignPart("合奏", "solo.mp4", false).files.selection("合奏", true))
        assertTrue(data.without("合奏").files.personalChosen.isEmpty())
    }

    @Test fun quickStartRetainsMarksWhileSeparatePracticeDoesNotInheritThem() {
        for (grid in TempoSamples.four) {
            var data = SongLibrary()
            fun open() = HostSongBook(data) { lib, _ -> data = lib }
            val quick = open()
            quick.applyPreview(grid)
            quick.add(BookmarkDraft(quick.snapshot.revision, SongBookmark("a", 2500)), "前奏")
            val practice = open()
            practice.openFile("练习.mp4")
            assertTrue(practice.snapshot.items.isEmpty())
            val host = open()
            assertEquals(grid, host.savedGrid)
            assertTrue(data.tracks.isEmpty())
            host.saveWithPart("伴奏", grid, "伴奏.flac")
            assertEquals("前奏", host.snapshot.items.single().name)
            assertEquals(grid, host.savedGrid)
            assertEquals("伴奏", data.files.presets["伴奏.flac"])
            assertTrue(open().snapshot.items.isEmpty())
            host.newSong("空白", "", grid)
            assertEquals(grid, host.savedGrid)
            assertTrue(host.snapshot.items.isEmpty())
        }
    }

    @Test fun editPartsAndReconnectPreserveTheCorrectSong() {
        var data = SongLibrary()
        val host = HostSongBook(data) { lib, _ -> data = lib }
        host.newSong("A", "g.mp4", Grid())
        val a = host.snapshot
        host.choosePart("b.mp4")
        assertFalse(a.changedSong(host.snapshot))
        host.newSong("B", "", Grid())
        val b = host.snapshot
        assertTrue(a.changedSong(b))
        assertSame(b, b.receive(a))
        assertSame(a, b.receive(a, reconnected = true))
        val shared = data.assignPart("B", "g.mp4", true)
        assertEquals(setOf("A", "B"), shared.files.owners("g.mp4"))
        assertSame(shared, shared.assignPart("B", "g.mp4", true))
        assertSame(data, data.assignPart("B", "g.mp4", false))
        data = data.assignPart("A", "a.mp3", true)
        assertEquals("b.mp4", data.files.chosen["A"])
        data = data.assignPart("A", "b.mp4", false)
        assertNull(data.files.chosen["A"])
        assertFalse("b.mp4" in data.files.presets)
        data = data.assignPart("B", "b.mp4", true)
        assertEquals("B", data.files.presets["b.mp4"])
    }

    @Test fun multiplePartsShareArrangementAndRememberSelectionWithoutStealingOtherTracks() {
        var data = SongLibrary()
        fun open() = HostSongBook(data) { next, _ -> data = next }
        val host = open()
        val musical = Grid(countInBars = 2, countOnly = true).withAutoTempo(11973)
        host.newSong("排练版", "伴奏.flac", musical)
        host.choosePart("吉他.mp4")
        host.add(BookmarkDraft(host.snapshot.revision, SongBookmark("a", 8000)), "副歌")
        host.newSong("排练版", "现场.mp4", Grid(bpm = 181))
        assertEquals("排练版 (2)", host.snapshot.presetName)
        assertTrue(host.snapshot.items.isEmpty())
        host.choosePart("伴奏.flac")
        assertEquals("排练版", data.files.presets["伴奏.flac"])
        val reopened = open()
        reopened.openSong("排练版")
        assertEquals(musical, reopened.savedGrid)
        assertEquals("副歌", reopened.snapshot.items.single().name)
        assertEquals("吉他.mp4", data.files.chosen["排练版"])
        reopened.choosePart("")
        assertEquals("吉他.mp4", data.files.chosen["排练版"])
        assertEquals(2, data.files.presets.values.count { it == "排练版" })
        assertEquals(181, reopened.openSong("排练版 (2)")!!.bpm)
    }
}
