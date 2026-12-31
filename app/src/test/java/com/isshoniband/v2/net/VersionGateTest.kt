package com.isshoniband.v2.net

import com.isshoniband.v2.sync.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import org.junit.Assert.*
import org.junit.Test

class VersionGateTest {
    private val compatibleApps = setOf("3.5.6", "3.5.7", "3.5.8", APP_VERSION, "3.5.10", "3.6.0", "3.10.0", "4.0.0")
    private val unsupported = listOf("3.5.1", "3.5.2", "3.5.3", "3.5.4", "3.5.5", "3.5.0", "3.4.9", "3.4.8", "3.4.7", "3.4.6", "3.4.5", "3.4.4",
        "3.4.3", "3.4.2", "3.4.1", "3.4.0", "3.3.0", "3.2.2", "2.99.9", "", "3.3.1-other",
        "3.5.1-beta", "3.5", "3.5.1.0", "3.-5.1", "3.5.+1", "03.5.1", "3.5.2147483648", "3.5.1 ")

    @Test fun discoveryHandshakeAndRoomSharesUseTheSameFloorAndProtocol() {
        val room = DiscoveredRoom("Band", "127.0.0.1", 9090, PROTOCOL_VERSION, APP_VERSION)
        assertTrue(room.canJoin)
        assertEquals(13, PROTOCOL_VERSION)
        assertEquals("SONG/13 ", SONG_REQUEST)
        assertEquals("GET/13 ", FILE_REQUEST)
        for (protocol in listOf(0, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13)) {
            for (app in compatibleApps + unsupported) {
                val want = protocol == 13 && app in compatibleApps
                val peer = room.copy(ver = protocol, appVersion = app)
                assertEquals("$protocol $app", want, peer.canJoin)
                val request = handshake(MsgType.JOIN, "client").copy(ver = protocol, appVersion = app)
                assertEquals(want, request.joinResponse("鼓", "c1").type == MsgType.ACCEPTED)
                val answer = handshake(MsgType.ACCEPTED, "host").copy(ver = protocol, appVersion = app)
                assertEquals(want, answer.handshakeError() == null)
                val offer = shareMessage("host", true, "song").copy(ver = protocol, appVersion = app)
                assertEquals(want, compatible(offer.ver, offer.appVersion))
            }
        }
        assertNotNull(Msg(MsgType.ACCEPTED).handshakeError())
        assertNotNull(Msg(MsgType.REJECTED, reason = "请使用 3.2.0").handshakeError())
        assertNotNull(handshake(MsgType.PLAN, "host").handshakeError())
        assertEquals("请稍候", handshake(MsgType.REJECTED, "host", reason = "请稍候").handshakeError())
    }

    @Test fun onlyFeaturesSupportedByEveryoneCanBeUsed() {
        val host = MemberInfo("host", "鼓", features = setOf("a", "b"))
        val next = MemberInfo("c1", "琴", features = setOf("b", "x"))
        val base = MemberInfo("c2", "唱")
        assertEquals(setOf("b"), listOf(host, next).commonFeatures())
        assertTrue(listOf(host, next, base).commonFeatures().isEmpty())
        assertTrue(emptyList<MemberInfo>().commonFeatures().isEmpty())
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val older = json.decodeFromString(Msg.serializer(), """{"type":"join","appVersion":"3.5.1","ver":12}""")
        assertTrue(older.features.isEmpty())
        val newer = json.decodeFromString(Msg.serializer(),
            """{"type":"join","appVersion":"3.6.0","ver":13,"features":["x"],"optional":true}""")
        assertEquals(setOf("x"), newer.features)
        assertEquals(MsgType.ACCEPTED, newer.joinResponse("鼓", "c1").type)
    }

    @Test fun manualOrRepeatJoinAndPlansOverLoopback() {
        val current = handshake(MsgType.JOIN, "client", "voice").copy(outputLeadMs = 800)
        val host = InetAddress.getLoopbackAddress()
        val grid = Grid(countInBars = 1).withAutoTempo(11973)
        val play = PlanMath.planPlay(12_345_000, grid, 5_000_000, 3)
        val members = listOf(MemberInfo("host", "鼓", "drum", true, 200_000_000L, true),
            MemberInfo("c1", "唱", "voice", true, 211_000_000L, false, review = true))
        ServerSocket(0, 2, host).use { listener ->
            val joins = listOf(current, current.copy(appVersion = "3.5.6"), current.copy(appVersion = "3.5.7"),
                current.copy(appVersion = "3.5.2"), current.copy(appVersion = "3.6.0"),
                current.copy(appVersion = "3.5.0", ver = 11), current.copy(appVersion = "3.5.0"),
                current.copy(ver = 12), current.copy(ver = 0, appVersion = ""), current.copy(appVersion = "3.5.2"))
            for (join in joins) {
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
                        if (join.ver != 13 || join.appVersion !in compatibleApps) {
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
