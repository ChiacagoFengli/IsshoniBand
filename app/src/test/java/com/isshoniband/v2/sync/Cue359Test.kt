package com.isshoniband.v2.sync

import com.isshoniband.v2.audio.*
import com.isshoniband.v2.net.*
import com.isshoniband.v2.rehearsal.*
import com.isshoniband.v2.ui.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.math.*

class Cue359Test {
    @Test fun twoBeatContextUsesEachSideOfTempoChangeAndActualWarpedTail() {
        val fixed = Grid(120)
        val take = CueTake.record(fixed, 0.0, 2_000_000)
        val cue = Cue(SongBookmark("a", 0, bar = 2, beat = 1), take = take, offsetMs = 37)
        val ramp = SongBookmark("tempo", 0, bar = 2, beat = 2, tempoChange = 18190, rampBeats = 3)
        for (grid in TempoSamples.four + fixed + fixed.withArrangement(listOf(ramp)) +
            fixed.withArrangement(listOf(ramp.copy(rampBeats = 0)))) {
            val w = cue.audition(grid, 0, 64_000)!!
            assertEquals(cue.anchor(grid) + 37_000, w.insert)
            assertEquals(2.0, grid.fractionalBeat(w.insert.toDouble()) - grid.fractionalBeat(w.start.toDouble()), .00001)
            assertEquals(2.0, grid.fractionalBeat(w.stop.toDouble()) - grid.fractionalBeat(w.voiceEnd.toDouble()), .00001)
            assertEquals(grid.durationToBeat(8.0) + 37_000, w.voiceEnd.toDouble(), 3.0)
            val monitor = CueMonitor(grid.monitorPlan(w.start, 5_000_000, -2L, false), TrackTiming(), w.stop)
            val stopHost = monitor.plan.hostUsAtTimeline(w.stop.toDouble())
            assertEquals(12, monitor.framesUntilStop(stopHost - 750, 80, 62.5))
            assertEquals(0, monitor.framesUntilStop(stopHost + 2000, 80, 62.5))
            assertEquals(w.stop, monitor.plan.monitorPosition((stopHost + 2020).toLong(), w.stop))
        }
    }

    @Test fun earlyAndLateVoicesTrimOnlyContextNotTheRecording() {
        val g = Grid(120, countInBars = 2)
        val cue = Cue(SongBookmark("1", 0))
        assertEquals(CueWindow(0, 0, 1_000_000, 2_000_000), cue.audition(g, 5_000_000, 32000))
        assertNull(cue.copy(offsetMs = -1).audition(g, 0, 32000))
        assertEquals(1_000_000L, cue.audition(g, 500_000, 32000)!!.stop)
        assertEquals(1_350_000L, cue.audition(g, 1_350_000, 32000)!!.stop)
        assertNull(cue.audition(g, 0, 480002))
        assertNull(cue.audition(g, 0, 3))
    }

    @Test fun countOnlyOffFullAndNoExtraLeadInOnPreview() {
        for (base in TempoSamples.four) {
            val grid = base.copy(countInBars = 2)
            val normal = grid.monitorPlan(0, 9_000_000, -1, true)
            assertEquals(grid.countInStartUs(0L), normal.positionUs)
            assertTrue(normal.clickAllowed(normal.positionUs.toDouble(), localCountOnly = true))
            assertTrue(normal.clickAllowed(0.0))
            assertFalse(normal.clickAllowed(0.0, localCountOnly = true))
            val silent = grid.copy(active = false).monitorPlan(0, 0, -2, true)
            assertFalse(silent.clickAllowed(silent.positionUs.toDouble()))
            assertFalse(silent.clickAllowed(0.0))
            val preview = grid.monitorPlan(0, 0, -3, false)
            assertEquals(0L, preview.positionUs)
            assertFalse(preview.clickAllowed(-1.0))
            assertFalse(preview.clickAllowed(0.0, localCountOnly = true))
        }
    }

    @Test fun captureUsesMonotonicFirstFrameAndNotOutputLatencyTwice() {
        val expected = 4_015_000L
        val origin = captureOriginUs(640, 4_055_000, 4_000_000, 4_059_000, 640)
        assertEquals(expected, origin)
        assertEquals(4_019_000, captureOriginUs(0, 0, 4_000_000, 4_059_000, 640))
        assertEquals(4_019_000, captureOriginUs(32, 300_000, 4_000_000, 4_059_000, 640))
        for (g in TempoSamples.four) {
            val plan = g.monitorPlan(2_000_000, 3_000_000, -9, false)
            val at = plan.captureAt(origin)
            assertEquals(3_015_000.0, at.position, .00001)
            assertEquals(3_015_000.0, at.personalCue("sample").anchor(g).toDouble(), 1.0)
            assertEquals(2_000_000.0, plan.copy(state = PlanState.PAUSED).captureAt(origin).position, 0.0)
        }
    }

    @Test fun levelingKeepsEverySamplePositionRelativeAccentAndPeakCeiling() {
        val src = ShortArray(8000) { when (it) {
            in 1000..1999 -> -512
            in 4000..5000 -> 1024
            else -> 0
        } }
        fun voice() = ByteBuffer.wrap(levelSpeech(src, src.size)).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val audible = voice()
        assertEquals(src.size, audible.remaining())
        assertTrue(audible[1000] < -512)
        assertEquals(-2.0 * audible[1000], audible[4100].toDouble(), 1.0)
        assertTrue(src.indices.all { (src[it].toInt() == 0) == (audible[it].toInt() == 0) })
        src[4100] = Short.MIN_VALUE
        assertTrue(abs(voice()[4100].toInt()) <= 29000)
        assertTrue(runCatching { levelSpeech(ShortArray(8000), 8000) }.isFailure)
        assertTrue(runCatching { levelSpeech(src, 100) }.isFailure)
    }

    @Test fun monitorAndStoredVoiceProduceSameSamplesThroughTheMixer() {
        val dir = Files.createTempDirectory("monitor-cue").toFile()
        try {
            val tracks = File(dir, "tracks").apply { mkdirs() }
            val g = Grid(172)
            val raw = ShortArray(6400) { if (it in 640..1040) 9000 else 0 }
            val bytes = levelSpeech(raw, raw.size)
            val draft = Cue(SongBookmark("v", 2000), offsetMs = 37, take = CueTake.record(g,2e6,400000))
            val sheet = CueSheet.preview(draft, g, bytes)
            val saved = storeVoice(tracks, draft, bytes)
            val lanes = emptyList<CueLane>().withPersonalCue("", saved)
            val window = draft.audition(g, 0L, bytes.size.toLong())!!
            val plan = g.monitorPlan(window.start, 0, -2, false)
            fun render(voice: CueSheet): FloatArray {
                val out = FloatArray(1600)
                CueCursor().mix(voice, out, 0, 800, plan, 0L, null, TrackTiming(), 2_037_000.0, 62.5)
                return out
            }
            val preview = render(sheet)
            assertTrue(preview.indexOfFirst { it != 0f } in 1278..1282)
            assertArrayEquals(preview, render(CueSheet.read(tracks, lanes, g)), .00001f)
            assertTrue(render(CueSheet.empty).all { it == 0f })
        } finally { dir.deleteRecursively() }
    }

    @Test fun personalAndRoomMarksWithTheSameIdNeverOverwriteEachOther() {
        val cue = Cue(SongBookmark("x", 1000), "主歌")
        val lanes = listOf(CueLane("1", "键盘", cues = listOf(cue)), CueLane("2", "贝斯", cues = listOf(cue)))
        val rows = lanes.rows(Grid())
        val original = SongBookmark("cue:" + rows[0].key, 950)
        val combined = VisibleLabels(listOf(original), rows, Grid())
        assertEquals(3, combined.all.distinctBy { it.id }.size)
        assertEquals(original, combined.all.first())
        assertFalse(original.id in combined.local)
        val after = lanes.editCue(rows[1], cue.copy(text = "副歌"), "")!!
        assertEquals(cue, after[0].cues.single())
        assertEquals("副歌", after[1].cues.single().text)
        assertNull(after.editCue(rows[1], null, ""))
        assertEquals(1, after.editCue(rows[0], null, "")!!.rows(Grid()).size)
        val key = DraftKey("song", "a", "")
        val drafts = CueDrafts()
        drafts[key] = CueEdit(cue, rows[0], pcm = byteArrayOf(1, 0))
        assertNull(drafts[key.copy(media = "b")])
        assertTrue(drafts[key]!!.dirty)
        drafts[key] = CueEdit(cue, rows[0])
        assertNull(drafts[key])
    }

    @Test fun removeVoiceRetainsTheSameTrackLabelAndDoesNotTouchTheArrangementOrOtherTrack() {
        val mark = SongBookmark("same", 49176, "副歌", 25, 3)
        val room = mark.copy(tempoChange = 17200)
        val grid = Grid(120).withArrangement(listOf(room))
        val source = Cue(mark, text = "切音色", offsetMs = -17, audio = "a".repeat(64),
            bytes = 32000, take = CueTake.record(grid, 49_176_000.0, 1_000_000), phase = .352)
        val lanes = listOf(CueLane("p", "键盘", "演奏.mp4", false, listOf(source)),
            CueLane("b", "贝斯", cues = listOf(source)))
        val row = CueRow(lanes.first(), source)
        val before = CueEdit(source, row)
        assertTrue(before.saved && before.hasSound)
        val after = before.withoutVoice()
        assertFalse(after.hasSound)
        assertEquals(source.copy(audio = "", bytes = 0, take = null), after.cue)
        assertEquals(source.time(grid), after.cue.time(grid))
        assertEquals(source.anchor(grid), after.cue.anchor(grid))
        val result = lanes.editCue(row, after.cue, "")!!
        result.validateLanes(setOf("演奏.mp4"))
        assertEquals(lanes.first().copy(cues = listOf(after.cue)), result.first())
        assertEquals(lanes.last(), result.last())
        assertEquals(lanes.voices(), result.voices())
        assertEquals(room, VisibleLabels(listOf(room), result.rows(grid), grid).all.first())
        val removed = result.editCue(CueRow(result.first(), after.cue), null, "")!!
        assertTrue(removed.first().cues.isEmpty())
        assertEquals(lanes.last(), removed.last())
    }

    @Test fun anUnnamedVoiceCanBecomeAnOrdinaryLabelThenBeRecordedAgain() {
        val voice = Cue(SongBookmark("one", 49176), audio = "f".repeat(64), bytes = 4)
        val lane = CueLane("empty", "仅节拍器", cues = listOf(voice))
        val saved = CueEdit(voice, CueRow(lane, voice))
        val stripped = saved.withoutVoice().cue
        val result = listOf(lane).editCue(saved.original, stripped, "")!!
        result.validateLanes(emptySet())
        assertTrue(result.voices().isEmpty())
        val restored = Json.decodeFromString(CueLane.serializer(),
            Json.encodeToString(CueLane.serializer(), result.single()))
        val plain = CueRow(restored, restored.cues.single())
        assertEquals(Cue(SongBookmark("one", 49176)), plain.cue)
        assertEquals(saved.original!!.key, plain.key)
        assertEquals("音轨标签", plain.title)
        val attached = CueEdit(plain.cue, plain).withImportedVoice(byteArrayOf(1, 2))
        assertTrue(attached.dirty && attached.hasSound && !attached.saved)
        assertEquals(plain.cue.mark, attached.cue.mark)
        assertEquals(plain, attached.discarded()!!.original)
        assertFalse(attached.discarded()!!.hasSound)
    }

    @Test fun discardingAReplacementRecoversTheWholeOriginalAndNewDraftHasNoOriginal() {
        val old = Cue(SongBookmark("id", 123, "名字"), "文字", 30, "a".repeat(64), 6400,
            CueTake.record(Grid(), 123000.0, 200000))
        val row = CueRow(CueLane("a", "提示", cues = listOf(old)), old)
        val draft = CueEdit(old, row).withImportedVoice(byteArrayOf(3, 4))
        assertNull(draft.cue.take)
        val changed = draft.copy(cue = draft.cue.copy(mark = old.mark.copy(name = "新名字", positionMs = 990)))
        val back = changed.discarded()!!
        assertTrue(back.saved && back.hasSound)
        assertEquals(old, back.cue)
        assertNull(back.pcm)
        assertNull(draft.copy(original = null).discarded())
    }

    @Test fun aBadSongChangeCannotInvalidateAnUnrelatedLocalLabelWithTheSameId() {
        val bad = SongBookmark("overlap", 500, bar = 1, beat = 2, meterChange = 3)
        val grid = Grid(120).withArrangement(listOf(bad))
        assertNotNull(bad.issue(grid))
        val local = Cue(bad.copy(meterChange = null))
        assertEquals(500_000L, local.time(grid))
        assertNull(local.copy(mark = local.mark.copy(beat = 5)).time(grid))
    }

    @Test fun renameOnlyChangesTheNameIncludingWhenTheGridWasResolvedAgain() {
        val cue = Cue(SongBookmark("id", 49176, bar = 25, beat = 3), "切音色", -37,
            "d".repeat(64), 32000, CueTake.record(Grid(120), 49_176_000.0, 1_000_000), .352)
        val edited = cue.mark.resolve(Grid(172)).copy(name = "副歌")
        val updated = cue.withLabelEdits(edited, cue.text, cue.offsetMs)
        assertEquals(cue.copy(mark = cue.mark.copy(name = "副歌")), updated)
        assertEquals("副歌", updated.displayTitle())
        assertEquals(0.0, updated.withLabelEdits(edited.copy(bar = 26), cue.text, -37).phase, 0.0)
        assertEquals("切音色", cue.displayTitle())
    }

    @Test fun waveformShowsLateEntryAndNoStretchWhileDecoding() {
        val timing = TrackTiming(scoreUs = PEAK_US * 2L)
        val peaks = floatArrayOf(1f, .25f)
        val bins = studioWave(peaks, 6, PEAK_US * 6, timing)
        assertArrayEquals(floatArrayOf(0f,0f,1f,.5f,0f,0f), bins, .001f)
        assertArrayEquals(bins, studioWave(peaks + floatArrayOf(0f,0f), 6, PEAK_US * 6, timing), .001f)
    }

    @Test fun editingPresenceDoesNotChangeReadinessOrSendTransport() {
        val old = Json.decodeFromString(Msg.serializer(), """{"type":"track","ready":true}""")
        assertFalse(old.editingCues)
        lateinit var server: HostServer
        server = HostServer("键盘", "工作区", object : HostServer.Listener {
            override fun onMembersChanged(members: List<MemberInfo>) = 0L
            override fun onLog(text: String) = Unit
            override fun onClientMessage(fromId: String, msg: Msg) {
                if (msg.type == MsgType.TRACK) server.updateTrack(fromId, msg)
            }
        }, info = {})
        assertTrue(server.start(0))
        try {
            val peer = JsonLineLink(Socket("127.0.0.1", server.port), 3000)
            assertTrue(peer.write(handshake(MsgType.JOIN, "client", "鼓手")))
            assertEquals(MsgType.ACCEPTED, peer.read()!!.type)
            assertEquals(MsgType.MEMBERS, peer.read()!!.type)
            val status = Msg(MsgType.TRACK, appliedEpoch = 8, ready = true, songId = "", trackName = "鼓.mp3")
            for (editing in listOf(false, true, false)) {
                assertTrue(peer.write(status.copy(editingCues = editing)))
                val snapshot = peer.read()!!
                assertEquals(MsgType.MEMBERS, snapshot.type)
                assertNull(snapshot.plan)
                val user = snapshot.members.single { it.name == "鼓手" }
                assertEquals(editing, user.editingCues)
                assertTrue(user.ready)
                assertEquals(8L, user.appliedEpoch)
                assertEquals("鼓.mp3", user.trackName)
            }
            server.updateHostEditing(true)
            assertTrue(peer.read()!!.members.single { it.id == "host" }.editingCues)
            peer.close()
        } finally { server.stop() }
    }
}
