package com.isshoniband.v2.net

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalTime
import java.io.File
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class RoomNamesTest {
    @Test fun namesFollowEntry() {
        val morning = LocalTime.of(7, 9)
        assertEquals("排练房 07:09", RoomNames.initial(time = morning))
        assertEquals("春日影.ver.2.0", RoomNames.initial(part = File("春日影.ver.2.0.mp4")))
        assertEquals("春日影.mp3", RoomNames.initial(" 春日影.mp3 "))
        assertEquals("鼓手", RoomNames.initial(part = File("鼓手")))
        assertEquals("排练房 07:09", RoomNames.initial(part = File(".mp3"), time = morning))
    }

    @Test fun renameReachesLiveAndReturningMemberWithoutChangingRoomClockId() {
        val gone = CountDownLatch(1)
        val server = HostServer("键盘", "春日影", object : HostServer.Listener {
            override fun onMembersChanged(members: List<MemberInfo>): Long {
                if (members.size == 1) gone.countDown()
                return 0
            }
            override fun onClientMessage(fromId: String, msg: Msg) = Unit
            override fun onLog(text: String) = Unit
        }, info = {})
        assertTrue(server.start(0))
        try {
            fun join(): Pair<JsonLineLink,Msg> {
                val link = JsonLineLink(Socket("127.0.0.1", server.port), 3000)
                assertTrue(link.write(handshake(MsgType.JOIN, "client", "鼓手")))
                val hello = checkNotNull(link.read())
                assertEquals(MsgType.ACCEPTED, hello.type)
                assertEquals(hello.name, link.read()!!.name)
                return link to hello
            }
            val (link, first) = join()
            assertEquals("春日影", first.name)
            server.rename("周五合排")
            val snapshot = link.read()!!
            assertEquals(MsgType.MEMBERS, snapshot.type)
            assertEquals("周五合排", snapshot.name)
            assertEquals(2, snapshot.members.size)
            assertNull(snapshot.plan)
            link.close()
            assertTrue(gone.await(3, TimeUnit.SECONDS))
            val (again, latest) = join()
            assertEquals(first.roomId, latest.roomId)
            assertEquals("周五合排", latest.name)
            again.close()
        } finally { server.stop() }
    }

    @Test fun titlesFitDiscoveryRecords() {
        val title = RoomNames.label(" 🎶".repeat(140))
        assertTrue(title.toByteArray().size <= 235)
        assertEquals(title, title.toByteArray().toString(Charsets.UTF_8))
        assertEquals("鼓手", RoomNames.label(" 鼓\r\n手 "))
        val a = DiscoveredRoom("同名", "1", 9090, serviceId = "a")
        val b = a.copy(serviceId = "b", host = "2")
        assertEquals(listOf(b), listOf(a,b).filterNot { it.serviceId == "a" })
    }
}
