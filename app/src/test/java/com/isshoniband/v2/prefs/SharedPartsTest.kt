package com.isshoniband.v2.prefs

import com.isshoniband.v2.sync.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class SharedPartsTest {
    @Test fun oldLinksCopyRenameRemoveAndReopen() {
        val old = Json.decodeFromString(SongFiles.serializer(),
            """{"presets":{"v.mp4":"A","g.mp3":"A"},"chosen":{"A":"g.mp3"},"personalChosen":{"A":"v.mp4"},"loopMarks":{"preset:A":["x","y"]}}""")
        for (grid in TempoSamples.four) {
            val original = TrackPreset("A", bpm = grid.bpm, autoBpmCenti = grid.autoBpmCenti,
                bookmarks = listOf(SongBookmark("x", 500), SongBookmark("y", 2000)))
            var db = SongLibrary(listOf(original), old).duplicateOrRename("A", "B", false)
            assertEquals(2, db.files.presets.size)
            assertEquals(old.parts("A"), db.files.parts("B"))
            assertEquals("v.mp4", db.files.selection("B", true))
            assertEquals("g.mp3", db.files.selection("B", false))
            assertEquals(listOf("x", "y"), db.files.loopMarks["preset:B"])
            assertSame(db, db.duplicateOrRename("B", "A", false))
            assertSame(db, db.duplicateOrRename("A", " ", true))
            val book = HostSongBook(db) { next, _ -> db = next }
            assertEquals(grid, book.openSong("B")?.grid())
            book.applyPreview(grid.withManualTempo(if (grid.bpm == 130) 140 else 130))
            book.remove(BookmarkDraft(book.snapshot.revision, book.snapshot.items.first()))
            assertEquals(original, db.tracks.first { it.name == "A" })
            assertNull(db.files.loopMarks["preset:B"])
            val renamed = db.duplicateOrRename("A", "C", true)
            val encoded = Json.encodeToString(SongFiles.serializer(), renamed.files)
            val files = Json.decodeFromString(SongFiles.serializer(), encoded)
            assertEquals(setOf("B", "C"), files.owners("v.mp4"))
            assertTrue(files.parts("A").isEmpty())
            assertEquals(listOf("x", "y"), files.loopMarks["preset:C"])
            val only = renamed.without("B")
            assertEquals("C", only.files.presets["v.mp4"])
            assertTrue(only.files.extraSongs.isEmpty())
            assertEquals("v.mp4", only.files.selection("C", true))
            val changed = only.files.moveFile("v.mp4", "新.mp4")
            assertEquals("新.mp4", changed.selection("C", true))
            assertEquals("g.mp3", changed.selection("C", false))
            assertTrue(changed.owners("v.mp4").isEmpty())
        }
    }

    @Test fun independentFileNeverOpensAnOwnerOrTakesItsBookmarks() {
        var data = SongLibrary(listOf(TrackPreset("原曲", bookmarks = listOf(SongBookmark("a", 200)))),
            SongFiles(presets = mapOf("a.mp4" to "原曲")))
        val book = HostSongBook(data) { next, _ -> data = next }
        book.openFile("a.mp4")
        assertTrue(book.snapshot.presetName.isBlank())
        assertTrue(book.snapshot.items.isEmpty())
        book.add(BookmarkDraft(book.snapshot.revision, SongBookmark("b", 600)), "引子")
        assertEquals(1, data.tracks.size)
        book.saveWithPart("新曲", Grid(), "a.mp4")
        assertEquals(setOf("原曲", "新曲"), data.files.owners("a.mp4"))
        assertEquals("b", book.snapshot.items.single().id)
        assertEquals("a", data.tracks.first().bookmarks.single().id)
        assertEquals(listOf("a.mp4"), data.without("新曲").files.parts("原曲"))
    }

    @Test fun settingsKeysAndRenameNeverCollide() {
        assertEquals("point.330:8:9:旧.mp4", partSettingKey("point", "", "旧.mp4", 8, 9))
        val keys = listOf("", "A", "A:1", "B", "换:编排").flatMap { song ->
            listOf("point", "frame").map { kind -> partSettingKey(kind, song, "x:y.mp4", 8, 9) }
        }
        assertEquals(keys.size, keys.distinct().size)
        assertEquals("新.mp4", renamedPart("旧.mp4", "新"))
        assertEquals("新.mp4", renamedPart("旧.mp4", "新.mp4"))
        for (bad in listOf(" ", ".", "..", "../test", "a/b", "旧", "文".repeat(80)))
            assertNull(renamedPart("旧.mp4", bad))
    }
}
