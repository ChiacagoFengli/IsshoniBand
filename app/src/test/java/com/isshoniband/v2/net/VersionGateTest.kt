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
        assertFalse(current.copy(appVersion = "3.2.2").canJoin)
        assertFalse(current.copy(appVersion = "").canJoin)
        assertFalse(current.copy(ver = 4).canJoin)
        assertTrue(FILE_REQUEST.contains(APP_VERSION))
        val accepted = handshake(MsgType.ACCEPTED, "host")
        assertNull(accepted.handshakeError())
        assertNotNull(accepted.copy(appVersion = "3.3.1-other").handshakeError())
        assertNotNull(Msg(MsgType.ACCEPTED).handshakeError())
        assertNotNull(Msg(MsgType.REJECTED, reason = "请使用 3.2.0").handshakeError())
        assertNotNull(handshake(MsgType.PLAN, "host").handshakeError())
    }

    @Test fun manualOrRepeatJoinAndPlansOverLoopback() {
        val current = handshake(MsgType.JOIN, "client", "voice")
        val host = InetAddress.getLoopbackAddress()
        val grid = Grid(countInBars = 1).withAutoTempo(11973)
        val play = PlanMath.planPlay(12_345_000, grid, 5_000_000, 3)
        val members = listOf(MemberInfo("host", "鼓", "drum", true, 200_000_000L, true),
            MemberInfo("c1", "唱", "voice", true, 211_000_000L, false))
        ServerSocket(0, 2, host).use { listener ->
            for (join in listOf(current, current.copy(ver = 4, appVersion = ""),
                current.copy(appVersion = "3.3.1-other"), current)) {
                Socket(host, listener.localPort).use { socket ->
                    listener.accept().use { peer ->
                        val client = JsonLineLink(socket, 2000)
                        val server = JsonLineLink(peer, 2000)
                        assertTrue(client.write(join))
                        val request = server.read()!!
                        val response = request.joinResponse("room", "c1")
                        assertTrue(server.write(response))
                        val answer = client.read()!!
                        if (join != current) {
                            assertEquals(MsgType.REJECTED, answer.type)
                            assertNotNull(answer.handshakeError())
                        } else {
                            assertNull(answer.handshakeError())
                            assertTrue(server.write(Msg(MsgType.PLAN, plan = play)))
                            assertTrue(server.write(Msg(MsgType.MEMBERS, members = members)))
                            assertEquals(play, client.read()!!.plan)
                            assertEquals(members, client.read()!!.members)
                        }
                    }
                }
            }
        }
    }
}
