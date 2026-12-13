package com.isshoniband.v2.sync

import com.isshoniband.v2.net.Msg
import com.isshoniband.v2.net.MsgType
import com.isshoniband.v2.prefs.HostSongBook
import com.isshoniband.v2.prefs.SongLibrary
import com.isshoniband.v2.prefs.TrackPreset
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class TempoTest {
    @Test
    fun 速度按钮越过滑条上限后仍可逐档调整() {
        val grid = Grid(bpm = 300, beatsPerBar = 3, anchorUs = -50_000, countInBars = 2)
        assertEquals(grid.copy(bpm = 301), grid.stepTempo(1))
        assertEquals(grid.copy(bpm = 310), grid.stepTempo(10))
        assertEquals(grid.copy(bpm = 325), grid.copy(bpm = 320).stepTempo(10))
        assertEquals(grid.copy(bpm = 325), grid.copy(bpm = 325).stepTempo(1))
        assertEquals(grid.copy(bpm = 324), grid.copy(bpm = 325).stepTempo(-1))
        assertEquals(grid.copy(bpm = 315), grid.copy(bpm = 325).stepTempo(-10))
        assertEquals(grid.copy(bpm = 30), grid.copy(bpm = 30).stepTempo(-10))
    }

    @Test
    fun 速度按步长调整不会溢出() {
        assertEquals(325, Grid(bpm = Int.MAX_VALUE).stepTempo(10).bpm)
        assertEquals(30, Grid(bpm = Int.MIN_VALUE).stepTempo(-10).bpm)
    }

    @Test
    fun 曲目预设重载后仍保留完整速度() {
        val serializer = ListSerializer(TrackPreset.serializer())
        var savedTracks = "[]"
        val book = HostSongBook(SongLibrary()) { library, _ ->
            savedTracks = Json.encodeToString(serializer, library.tracks)
        }
        book.save("练习曲", Grid(bpm = 325))

        val restored = HostSongBook(SongLibrary(Json.decodeFromString(serializer, savedTracks))) { _, _ -> }
        assertEquals(325, requireNotNull(restored.select("练习曲")).bpm)
    }

    @Test
    fun 房间消息恢复真实速度和拍间隔() {
        val grid = Grid(bpm = 325)
        val hostPlan = PlanMath.planPlay(0L, grid, startAtHostUs = 100_000L, epoch = 1)
        val update = Msg(type = MsgType.PLAN, from = "host", plan = hostPlan)
        val json = Json.encodeToString(Msg.serializer(), update)
        val memberPlan = requireNotNull(Json.decodeFromString(Msg.serializer(), json).plan)

        assertEquals(325, memberPlan.grid.bpm)
        assertEquals(60_000_000.0, memberPlan.grid.beatTimeUs(325), 0.001)
        assertEquals(hostPlan, memberPlan)
    }
}
