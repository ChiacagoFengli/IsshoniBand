package com.isshoniband.v2.sync

import com.isshoniband.v2.net.*
import com.isshoniband.v2.prefs.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class TempoPersistenceTest {
    @Test fun legacyAndCurrent() {
        val old = Json.decodeFromString(TrackPreset.serializer(), """{"name":"旧歌","bpm":181,"anchorUs":2330000}""")
        assertEquals("181", old.grid().tempoLabel)
        assertNull(old.autoBpmCenti)
        assertEquals(emptyList<SongBookmark>(), old.bookmarks)
        val join = handshake(MsgType.JOIN, "test")
        val accepted = join.joinResponse("Room", "c1").copy(roomId = "fresh-session")
        val restored = Json.decodeFromString(Msg.serializer(), Json.encodeToString(Msg.serializer(), accepted))
        assertEquals(PROTOCOL_VERSION, restored.ver)
        assertEquals("fresh-session", restored.roomId)
        assertNull(restored.handshakeError())
        assertNotNull(restored.copy(ver = 7).handshakeError())
        val grid = old.grid().withAutoTempo(11973).copy(countInBars = 1)
        val p = PlanMath.planPlay(0, grid, 4_000_000, 12)
        val msg = Msg(type = MsgType.PLAN, plan = p)
        val roundTrip = Json.decodeFromString(Msg.serializer(), Json.encodeToString(Msg.serializer(), msg))
        assertEquals(msg, roundTrip)
        assertEquals(119.73, roundTrip.plan!!.grid.effectiveBpm, 0.0)
        assertEquals(p.grid.beatTimeUs(1000), roundTrip.plan!!.grid.beatTimeUs(1000), 0.0)
    }

    @Test fun libraryDraftNamedPresetAndBeatBookmarks() {
        var files = "{}"
        var tracks = emptyList<TrackPreset>()
        fun reopen() = HostSongBook(SongLibrary(tracks, Json.decodeFromString(SongFiles.serializer(), files))) { lib, _ ->
            files = Json.encodeToString(SongFiles.serializer(), lib.files)
            tracks = lib.tracks.map { Json.decodeFromString(TrackPreset.serializer(), Json.encodeToString(TrackPreset.serializer(), it)) }
        }
        val grid = Grid(anchorUs = 2_330_000, countInBars = 1).withAutoTempo(11973)
        val book = reopen()
        book.openFile("song.m4a")
        book.applyPreview(grid)
        book.add(BookmarkDraft(book.snapshot.revision, SongBookmark("one", 4000)), "开头")
        val edited = BookmarkDraft(book.snapshot.revision, book.snapshot.items.first())
        book.edit(edited, "副歌", grid.beatTimeUs(9).toLong() / 1000, 3, 2)
        book.add(BookmarkDraft(book.snapshot.revision, SongBookmark("two", 5020)), "固定")
        val again = reopen()
        again.openFile("different.flac")
        assertNull(again.savedGrid)
        assertTrue(again.snapshot.items.isEmpty())
        again.openFile("song.m4a")
        assertEquals(grid.copy(anchorUs = 0), again.savedGrid)
        assertEquals("two", again.snapshot.items.first().id)
        again.save("排练", grid)
        val newer = grid.withManualTempo(240).copy(anchorUs = 0)
        again.applyPreview(newer)
        val restored = reopen()
        restored.openSong("排练")
        assertEquals(newer, restored.savedGrid)
        assertEquals(2250L, restored.snapshot.items.first().positionMs)
        assertEquals("one", restored.snapshot.items.first().id)
        assertEquals(5020L, restored.snapshot.items.last().positionMs)
        assertEquals(3, restored.snapshot.items.first().bar)
    }
}
