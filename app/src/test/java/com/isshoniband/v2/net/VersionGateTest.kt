package com.isshoniband.v2.net

import com.isshoniband.v2.sync.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import org.junit.Assert.*
import org.junit.Test

class VersionGateTest {
    @Test fun discoveryRequiresBothVersions() {
        val current = DiscoveredRoom("Band", "127.0.0.1", 9090, PROTOCOL_VERSION, APP_VERSION)
        assertTrue(current.canJoin)
        assertEquals("3.5.0", APP_VERSION)
        assertFalse(current.copy(appVersion = "3.4.9").canJoin)
        assertFalse(current.copy(appVersion = "3.4.8").canJoin)
        assertFalse(current.copy(ver = 10).canJoin)
        assertFalse(current.copy(appVersion = "3.4.7").canJoin)
        assertFalse(current.copy(appVersion = "3.4.6").canJoin)
        assertFalse(current.copy(appVersion = "3.4.4").canJoin)
        assertFalse(current.copy(appVersion = "3.4.5").canJoin)
        assertFalse(current.copy(ver = 9).canJoin)
        assertFalse(current.copy(appVersion = "3.4.3").canJoin)
        assertFalse(current.copy(appVersion = "3.4.2").canJoin)
        assertFalse(current.copy(ver = 7, appVersion = "3.4.1").canJoin)
        assertFalse(current.copy(appVersion = "3.4.1").canJoin)
        assertFalse(current.copy(ver = 6, appVersion = "3.4.0").canJoin)
        assertFalse(current.copy(ver = 5, appVersion = "3.3.0").canJoin)
        assertTrue(SONG_REQUEST.contains(APP_VERSION))
        assertFalse(current.copy(appVersion = "3.2.2").canJoin)
        assertFalse(current.copy(appVersion = "").canJoin)
        assertFalse(current.copy(ver = 4).canJoin)
        assertTrue(FILE_REQUEST.contains(APP_VERSION))
        val accepted = handshake(MsgType.ACCEPTED, "host")
        assertNull(accepted.handshakeError())
        assertNotNull(accepted.copy(ver = 5, appVersion = "3.3.0").handshakeError())
        assertNotNull(accepted.copy(appVersion = "3.3.1-other").handshakeError())
        assertNotNull(Msg(MsgType.ACCEPTED).handshakeError())
        assertNotNull(Msg(MsgType.REJECTED, reason = "请使用 3.2.0").handshakeError())
        assertNotNull(handshake(MsgType.PLAN, "host").handshakeError())
    }

    @Test fun manualOrRepeatJoinAndPlansOverLoopback() {
        val current = handshake(MsgType.JOIN, "client", "voice").copy(outputLeadMs = 800)
        val host = InetAddress.getLoopbackAddress()
        val grid = Grid(countInBars = 1).withAutoTempo(11973)
        val play = PlanMath.planPlay(12_345_000, grid, 5_000_000, 3)
        val members = listOf(MemberInfo("host", "鼓", "drum", true, 200_000_000L, true),
            MemberInfo("c1", "唱", "voice", true, 211_000_000L, false, review = true))
        ServerSocket(0, 2, host).use { listener ->
            for (join in listOf(current, current.copy(appVersion = "3.4.9"), current.copy(appVersion = "3.4.8"), current.copy(appVersion = "3.4.7"), current.copy(appVersion = "3.4.6"), current.copy(appVersion = "3.4.4"), current.copy(ver = 9), current.copy(appVersion = "3.4.5"), current.copy(appVersion = "3.4.3"), current.copy(appVersion = "3.4.2"), current.copy(ver = 5, appVersion = "3.3.0"), current.copy(ver = 4, appVersion = ""),
                current.copy(appVersion = "3.3.1-other"), current)) {
                Socket(host, listener.localPort).use { socket ->
                    listener.accept().use { peer ->
                        val client = JsonLineLink(socket, 2000)
                        val server = JsonLineLink(peer, 2000)
                        assertTrue(client.write(join))
                        val request = server.read()!!
                        assertEquals(800, request.outputLeadMs)
                        val response = request.joinResponse("room", "c1").copy(roomId = "new-room")
                        assertTrue(server.write(response))
                        val answer = client.read()!!
                        if (join != current) {
                            assertEquals(MsgType.REJECTED, answer.type)
                            assertNotNull(answer.handshakeError())
                        } else {
                            assertNull(answer.handshakeError())
                            assertEquals("new-room", answer.roomId)
                            assertTrue(server.write(Msg(MsgType.PLAN, plan = play)))
                            assertTrue(server.write(Msg(MsgType.MEMBERS, members = members)))
                            assertEquals(play, client.read()!!.plan)
                            assertEquals(members, client.read()!!.members)
                            assertTrue(server.write(Msg(MsgType.ROOM_ENDED, from = "host")))
                            assertEquals(MsgType.ROOM_ENDED, client.read()!!.type)
                        }
                    }
                }
            }
        }
    }
}
