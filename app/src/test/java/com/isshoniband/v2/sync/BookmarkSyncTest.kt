package com.isshoniband.v2.sync

import com.isshoniband.v2.audio.trackFrameAt
import com.isshoniband.v2.net.JsonLineLink
import com.isshoniband.v2.net.Msg
import com.isshoniband.v2.net.MsgType
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

class BookmarkSyncTest {
    private val mark = SongBookmark("b", 42_123L, "副歌")
    private val grid = Grid(bpm = 120, countInBars = 1, anchorUs = 0)
    private val playing = PlanMath.planPlay(0, grid, 2_000_000, 8)

    @Test
    fun 播放中一次暂停定位_恢复从所在小节提前进音乐_保留预备拍() {
        val paused = PlanMath.planBookmark(playing, mark, 9)
        assertEquals(9L, paused.epoch)
        assertEquals(PlanState.PAUSED, paused.state)
        assertEquals(42_123_000L, paused.positionUs)
        assertEquals(42_123_000.0, paused.timelineAtHostUs(1.0e12), 0.0)
        assertEquals(grid, paused.grid)
        val resumed = PlanMath.planPlay(paused.positionUs, paused.grid, 900_000_000, 10)
        assertEquals(42_000_000L, resumed.targetUs)
        assertEquals(40_000_000L, resumed.positionUs)
        assertEquals(40_000_000L, resumed.musicFromUs)
    }

    @Test
    fun 负首拍和起播提前量中的书签停在零点_停止态跳到零点也是暂停() {
        val zero = RoomBookmarks().capture(playing, 0L).mark
        assertEquals(0L, zero.positionMs)
        assertEquals(PlanState.PAUSED, PlanMath.planBookmark(RoomPlan(), zero, 1).state)
    }

    @Test
    fun 新旧协议可读取_迟到的快照不覆盖新列表() {
        val legacy = Json.decodeFromString(Msg.serializer(), """{"type":"plan","plan":{"epoch":4}}""")
        assertNull(legacy.bookmarks)
        assertEquals(4L, legacy.plan?.epoch)
        val first = RoomBookmarks(1, "A", listOf(mark))
        val second = RoomBookmarks(2, "B", emptyList())
        assertEquals(second, RoomBookmarks().receive(first).receive(second).receive(first))
        assertEquals(first, RoomBookmarks().receive(first))
    }

    @Test
    fun 两条真实本机连接收到同一暂停位置_分轨偏移和采样率独立() {
        val book = RoomBookmarks(7, "序曲", listOf(mark))
        val snapshot = Msg(type = MsgType.BOOKMARKS, from = "host", bookmarks = book)
        val jump = Msg(type = MsgType.PLAN, from = "host", plan = PlanMath.planBookmark(playing, mark, 9))
        val loop = InetAddress.getLoopbackAddress()
        val peers = listOf(125 to 48_000, -230 to 44_100)
        ServerSocket(0, 2, loop).use { server ->
            val clients = peers.map { Socket(loop, server.localPort) }
            val senders = clients.map { server.accept() }
            try {
                val hosts = senders.map { JsonLineLink(it, 2000) }
                val members = clients.map { JsonLineLink(it, 2000) }
                hosts.forEach {
                    assertTrue(it.write(snapshot))
                    assertTrue(it.write(jump))
                }
                members.forEachIndexed { i, link ->
                    assertEquals(book, link.read()!!.bookmarks)
                    val msg = link.read()!!
                    assertEquals(jump, msg)
                    val plan = msg.plan!!
                    assertEquals(PlanState.PAUSED, plan.state)
                    val timeline = plan.timelineAtHostUs(120_000_000.0 + i * 300_000.0)
                    assertEquals(42_123_000.0, timeline, 0.0)
                    val (offset, rate) = peers[i]
                    val frame = trackFrameAt(timeline, offset * 1000L, rate)
                    assertEquals(42_123.0 + offset, frame * 1000 / rate, 1e-6)
                }
            } finally {
                (clients + senders).forEach { it.close() }
            }
        }
    }
}
