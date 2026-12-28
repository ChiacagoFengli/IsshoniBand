package com.isshoniband.v2.prefs

import com.isshoniband.v2.sync.BookmarkDraft
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.MaxBookmarkMs
import com.isshoniband.v2.sync.RoomBookmarks
import com.isshoniband.v2.sync.SongBookmark
import com.isshoniband.v2.sync.PlanMath
import com.isshoniband.v2.sync.RoomPlan
import com.isshoniband.v2.sync.capture
import com.isshoniband.v2.ui.bookmarkTime
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HostSongBookTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val tracks = ListSerializer(TrackPreset.serializer())
    private var trackData = "[]"
    private var fileData = "{}"

    // 每次重新打开都从 JSON 恢复。持久层边界与 PresetStore 相同。
    private fun open() = HostSongBook(
        SongLibrary(json.decodeFromString(tracks, trackData), json.decodeFromString(SongFiles.serializer(), fileData))
    ) { library, _ ->
        trackData = json.encodeToString(tracks, library.tracks)
        fileData = json.encodeToString(SongFiles.serializer(), library.files)
    }

    private fun HostSongBook.current(mark: SongBookmark) =
        BookmarkDraft(snapshot.revision, snapshot.items.first { it.id == mark.id })

    private fun HostSongBook.mark(ms: Long, name: String = "") =
        add(snapshot.capture(RoomPlan(positionUs = ms * 1000), 0L), name)

    @Test fun gpDraftCannotOverrideMetronomeOrAnotherScoreOrBecomeAMediaPart() {
        open().apply {
            applyPreview(Grid(94, 3))
            mark(2000, "节拍器")
            openGp("first")
            assertTrue(snapshot.items.isEmpty())
            assertEquals(null, savedGrid)
            applyPreview(Grid(117, 4))
            mark(1750, "GP")
        }
        open().apply {
            assertEquals(94, savedGrid?.bpm)
            assertEquals(2000L, snapshot.items.single().positionMs)
            openGp("other")
            assertTrue(snapshot.items.isEmpty())
            assertEquals(null, savedGrid)
            openGp("first")
            assertEquals(117, savedGrid?.bpm)
            assertEquals(1750L, snapshot.items.single().positionMs)
            saveWithPart("曲目", savedGrid!!, "")
            assertFalse(isDraftFor(gpDraftKey("first")))
            assertEquals(1750L, snapshot.items.single().positionMs)
        }
        val files = json.decodeFromString(SongFiles.serializer(), fileData)
        assertTrue(files.parts("曲目").isEmpty())
        assertFalse(files.presets.containsKey(gpDraftKey("first")))
        open().apply {
            openGp("first")
            val id = snapshot.songId
            resetSong()
            assertNotEquals(id, snapshot.songId)
            assertEquals(94, savedGrid?.bpm)
            assertEquals(2000L, snapshot.items.single().positionMs)
        }
    }

    @Test
    fun 连续打点立即保存并广播_稍后改名保持原时间() {
        val book = open()
        val plan = PlanMath.planPlay(60_000_000L, Grid(countInBars = 1), 1_000_000L, 1L)
        var client = RoomBookmarks()
        listOf(5_234_567L, 5_250_777L, 5_300_666L).forEachIndexed { i, now ->
            book.add(book.snapshot.capture(plan, now))
            assertEquals(i + 1, book.snapshot.items.size)
            assertEquals(book.snapshot.items, open().snapshot.items)
            client = client.receive(book.snapshot)
        }
        assertEquals(listOf(62_234L, 62_250L, 62_300L), client.items.map { it.positionMs })
        assertTrue(client.items.all { it.name.isEmpty() })
        val first = client.items.first()
        assertEquals("1:02.234", bookmarkTime(first.positionMs))
        book.edit(book.current(first), "  副歌  ", first.positionMs)
        assertEquals(first.copy(name = "副歌"), book.snapshot.items.first())
        assertEquals(67_234_567.0, plan.timelineAtHostUs(10_234_567.0), 0.0)
    }

    @Test
    fun 单次编辑同时改名校时_排序同步和持久化_保留原标识() {
        val book = open()
        book.save("序", Grid())
        book.mark(5000, "A")
        book.mark(6000, "B")
        val before = book.snapshot
        val changed = before.items.last()
        book.edit(book.current(changed), "  新名  ", 4999L)
        val after = book.snapshot
        assertEquals(before.revision + 1L, after.revision)
        assertEquals(listOf(changed.copy(positionMs = 4999, name = "新名"), before.items.first()), after.items)
        assertEquals(after, before.receive(after).receive(before))
        assertEquals(after.items, open().select("序")!!.bookmarks)
        val target = PlanMath.planBookmark(RoomPlan(), after.items.first(), 12L)
        assertEquals(4_999_000L, target.positionUs)
    }

    @Test
    fun 不接受过期编辑删除和异常时间() {
        val book = open()
        book.openFile("A.mp3")
        book.mark(1000, "A")
        val draft = book.current(book.snapshot.items.first())
        val initial = book.snapshot
        book.edit(draft, "过小", -1L)
        book.edit(draft, "过大", MaxBookmarkMs + 1)
        assertEquals(initial, book.snapshot)
        book.openFile("B.mp3")
        book.mark(1000, "B")
        book.openFile("A.mp3")
        book.edit(draft, "过期", 50)
        book.remove(draft)
        assertEquals(initial.items, book.snapshot.items)
    }

    @Test
    fun 同一时刻可以改名和单独删除_重启恢复() {
        var book = open()
        book.save("序曲", Grid())
        book.mark(1234, "进鼓")
        book.mark(1234, "进人声")
        val (a, b) = book.snapshot.items
        assertNotEquals(a.id, b.id)
        book.edit(book.current(a), "  第一段 ", a.positionMs)
        book.remove(book.current(b))
        book = open()
        book.select("序曲")
        assertEquals(listOf(a.copy(name = "第一段")), book.snapshot.items)
        book.edit(book.current(a), "", a.positionMs)
        assertTrue(book.snapshot.items.single().name.isEmpty())
        book.remove(book.current(a))
        assertTrue(open().select("序曲")!!.bookmarks.isEmpty())
    }

    @Test
    fun 旧歌曲不含书签_同速度曲目互不影响_更新预设也保留() {
        trackData = """[{"name":"旧曲","bpm":96,"audioVolume":55,"future":true}]"""
        val book = open()
        assertTrue(book.select("旧曲")!!.bookmarks.isEmpty())
        book.mark(12_340, "尾奏")
        book.save("新曲", Grid(bpm = 96))
        assertTrue(book.snapshot.items.isEmpty())
        book.mark(321)
        book.save("旧曲", Grid(bpm = 112))
        assertEquals("尾奏", book.snapshot.items.single().name)
        val restored = open()
        assertEquals(55, restored.select("旧曲")!!.audioVolume)
        assertEquals(112, restored.select("旧曲")!!.bpm)
        assertEquals(12_340L, restored.snapshot.items.single().positionMs)
        assertEquals(321L, restored.select("新曲")!!.bookmarks.single().positionMs)
    }

    @Test
    fun 两条主机分轨分别保存草稿_打开曲目才恢复编排_删预设清除关联() {
        var book = open()
        book.openFile("A.mp3")
        book.mark(2500, "开始")
        book.openFile("B.mp3")
        assertTrue(book.snapshot.items.isEmpty())
        book.mark(5000, "换拍")
        book = open()
        book.openFile("A.mp3")
        book.save("第一首", Grid(bpm = 108))
        assertEquals("开始", book.snapshot.items.single().name)
        book.openFile("B.mp3")
        assertEquals("换拍", book.snapshot.items.single().name)
        book = open()
        book.openFile("A.mp3")
        assertTrue(book.snapshot.presetName.isEmpty())
        book.openSong("第一首")
        assertEquals("第一首", book.snapshot.presetName)
        assertEquals(2500L, book.snapshot.items.single().positionMs)
        book.delete("第一首")
        book = open()
        book.openFile("A.mp3")
        assertTrue(book.snapshot.presetName.isEmpty())
        assertTrue(book.snapshot.items.isEmpty())
        book.openFile("B.mp3")
        assertEquals("换拍", book.snapshot.items.single().name)
    }

    @Test
    fun 纯节拍器草稿单独存放_可先选曲再载入分轨() {
        val book = open()
        book.mark(42)
        assertEquals(42L, open().snapshot.items.single().positionMs)
        book.save("现场版", Grid())
        book.choosePart("伴奏.mp3")
        assertEquals("现场版", book.snapshot.presetName)
        assertEquals(42L, book.snapshot.items.single().positionMs)
        book.openFile("")
        assertTrue(book.snapshot.items.isEmpty())
        book.openFile("伴奏.mp3")
        assertTrue(book.snapshot.items.isEmpty())
        book.openSong("现场版")
        assertFalse(book.snapshot.items.isEmpty())
    }

    @Test
    fun 换歌后不接收旧的命名结果和重复提交() {
        val book = open()
        val draft = book.snapshot.capture(RoomPlan(), 0L)
        book.openFile("新曲.mp3")
        book.add(draft, "不属于新曲")
        assertTrue(book.snapshot.items.isEmpty())
        val current = book.snapshot.capture(RoomPlan(), 0L)
        repeat(2) { book.add(current, "仅一次") }
        assertEquals(1, book.snapshot.items.size)
    }
    @Test fun savedEndpointsFollowBookmarksButDoNotLeakBetweenSongs() {
        val book = open()
        book.openFile("practice.mp3")
        book.mark(3000, "A")
        book.mark(6000, "B")
        val (a,b) = book.snapshot.items
        val range = requireNotNull(book.snapshot.range(a.id, b.id, Grid(), 10_000_000))
        book.rememberLoop(range)
        val again = open()
        again.openFile("another.mp3")
        assertEquals(null, again.rememberedLoop(Grid(), 0))
        again.openFile("practice.mp3")
        assertEquals(range, again.rememberedLoop(Grid(), 0))
        again.save("演出", Grid())
        again.edit(again.current(a), "主歌", 3_500)
        val saved = open()
        saved.select("演出")
        assertEquals(3_500_000L, saved.rememberedLoop(Grid(), 0)?.startUs)
        saved.remove(saved.current(b))
        assertEquals(null, saved.rememberedLoop(Grid(), 0))
    }
    @Test fun practiceEditsKeepTeamPolicyAndDraftGrid() {
        for (sample in com.isshoniband.v2.sync.TempoSamples.four) {
            val book = open()
            val team = sample.copy(active = false, countOnly = false, countInBars = 2)
            book.applyPreview(team)
            assertEquals(team, open().savedGrid)
            val key = "T" + team.tempoLabel
            book.save(key, team)
            val personal = team.forPractice().copy(beatsPerBar = 3)
            assertTrue(personal.active)
            book.applyPreview(personal, personal = true)
            val restored = open()
            restored.openSong(key)
            assertEquals(team.copy(beatsPerBar = 3), restored.savedGrid)
            val countOnly = team.copy(active = true, countOnly = true)
            restored.applyPreview(countOnly)
            restored.applyPreview(countOnly.forPractice().copy(countInBars = 1), personal = true)
            assertEquals(countOnly.copy(countInBars = 1), restored.savedGrid)
        }
    }

    @Test fun localBookmarkLimitsMatchExport() {
        val book = open()
        val valid = "字".repeat(256)
        book.mark(1500, valid)
        val first = book.snapshot.items.single()
        book.edit(book.current(first), valid + "字", 2000L)
        book.mark(3000L, valid + "字")
        assertEquals(first, book.snapshot.items.single())
    }
}
