package com.isshoniband.v2.net

import com.isshoniband.v2.sync.MAX_OUTPUT_LEAD_MS

import android.util.Log
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/**
 * 主机侧：TCP Server，一个客户端一条连接 + 一个读线程。
 *
 * 客户端每 500ms 发一次 clockPing，相当于心跳；
 * 读超时 [READ_TIMEOUT_MS] 内一条都没收到就判定掉线（WiFi 断了 TCP 不一定会报错）。
 */
class HostServer(
    private val hostName: String,
    roomName: String,
    private val listener: Listener,
    private val currentSongId: () -> String = { "" },
    private val info: (String) -> Unit = { text -> Log.i(TAG, text) }
) {

    @Volatile private var roomName = roomName

    fun rename(title: String) {
        roomName = title
        broadcastMembers()
    }

    interface Listener {
        fun onMembersChanged(members: List<MemberInfo>): Long
        fun onClientMessage(fromId: String, msg: Msg)
        fun onLog(text: String)
    }

    @Volatile private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    private val clients = ConcurrentHashMap<String, ClientConn>()

    @Volatile private var hostTrackName = ""
    @Volatile private var hostEndUs = 0L
    @Volatile private var hostLocated = false
    @Volatile private var hostReview = false
    @Volatile private var hostEditingCues = false
    private val roomId = java.util.UUID.randomUUID().toString()

    /** 新成员加入（或重连）时补发的当前状态，由 Session 提供 */
    @Volatile
    var initialMessages: (() -> List<Msg>)? = null

    var port: Int = 9090
        private set

    private inner class ClientConn(
        val id: String,
        val socket: Socket,
        val link: JsonLineLink,
        @Volatile var name: String,
        @Volatile var trackName: String,
        @Volatile var ready: Boolean = false,
        @Volatile var endUs: Long = 0L,
        @Volatile var located: Boolean = false,
        @Volatile var review: Boolean = false,
        @Volatile var songId: String = "",
        @Volatile var appliedEpoch: Long = -1,
        @Volatile var editingCues: Boolean = false,
        @Volatile var leadMs: Int = 0,
        @Volatile var features: Set<String> = emptySet()
    ) {
        fun readLoop() {
            while (true) {
                val msg = link.read() ?: break
                listener.onClientMessage(id, msg)
            }
            disconnect(id)
        }
    }

    fun start(preferredPort: Int = RoomAddress.DEFAULT_PORT): Boolean {
        stop()
        var socket: ServerSocket? = null
        for (candidate in preferredPort..(preferredPort + 9)) {
            try {
                socket = ServerSocket(candidate).apply { reuseAddress = true }
                break
            } catch (_: Exception) {
            }
        }
        val server = socket ?: return false
        serverSocket = server
        port = server.localPort
        info("监听 $port")

        acceptThread = Thread({
            while (true) {
                val s = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                runCatching { onAccepted(s, server) }.onFailure { runCatching { s.close() } }
            }
        }, "band-accept").apply { start() }

        return true
    }

    private fun onAccepted(socket: Socket, server: ServerSocket) {
        val id = "c" + System.nanoTime().toString(36)
        val link = JsonLineLink(socket, READ_TIMEOUT_MS)
        val conn = ClientConn(id, socket, link, "成员", "")

        Thread({
            // 第一条必须是 join
            val join = conn.link.read()
            if (join == null || join.type != MsgType.JOIN) {
                conn.link.close()
                return@Thread
            }
            val response = join.joinResponse(roomName, id).copy(roomId = roomId)
            conn.name = join.name.ifBlank { "成员" }
            conn.features = localFeatures intersect join.features
            conn.leadMs = join.outputLeadMs.coerceIn(0, MAX_OUTPUT_LEAD_MS)
            if (serverSocket !== server || !conn.link.write(response) || response.type != MsgType.ACCEPTED) {
                if (response.type == MsgType.REJECTED) listener.onLog("${conn.name} 的联机版本不兼容，已拒绝")
                conn.link.close()
                return@Thread
            }
            // 先送曲目标识和计划。并发广播只能排到初始快照之后。
            synchronized(conn.link) {
                clients[id] = conn
                if (serverSocket !== server || initialMessages?.invoke()?.any { !conn.link.write(it) } == true) {
                    clients.remove(id)
                    conn.link.close()
                    return@Thread
                }
            }
            listener.onLog("${conn.name} 加入了房间")
            info("客户端加入 ${conn.id}")
            broadcastMembers()
            conn.readLoop()
            info("客户端读循环结束 ${conn.id}")
        }, "band-client-$id").start()
    }

    /** 地址和身份只来自已通过联机兼容检查的连接。 */
    internal fun sharedBy(id: String, incoming: ShareListing): ShareListing? {
        val peer = clients[id] ?: return null
        if (incoming.song) return null
        return incoming.copy(owner = id, author = peer.name.take(60),
            address = peer.socket.inetAddress.hostAddress ?: return null).validated()
    }

    fun membersSnapshot(): List<MemberInfo> = buildList {
        add(
            MemberInfo(
                id = "host",
                name = hostName,
                trackName = hostTrackName,
                ready = true,
                endUs = hostEndUs, located = hostLocated, review = hostReview, features = localFeatures,
                editingCues = hostEditingCues
            )
        )
        val song = currentSongId()
        clients.values.forEach { c ->
            if (c.songId == song) add(MemberInfo(c.id, c.name, c.trackName, c.ready, c.endUs, c.located,
                c.review, c.features, c.appliedEpoch, c.editingCues))
            else add(MemberInfo(c.id, c.name, ready = c.ready, features = c.features))
        }
    }

    fun updateHostTrack(trackName: String, endUs: Long, located: Boolean, review: Boolean = false) {
        hostReview = review
        hostLocated = located
        hostTrackName = trackName
        hostEndUs = endUs
        broadcastMembers()
    }

    fun maxOutputLeadMs(): Int = clients.values.maxOfOrNull { it.leadMs } ?: 0

    fun updateHostEditing(active: Boolean) {
        if (hostEditingCues == active) return
        hostEditingCues = active
        broadcastMembers()
    }

    fun updateTrack(id: String, report: Msg) {
        val c = clients[id] ?: return
        c.leadMs = report.outputLeadMs.coerceIn(0, MAX_OUTPUT_LEAD_MS)
        if (report.songId != currentSongId()) return
        if (c.songId == report.songId && report.appliedEpoch < c.appliedEpoch) return
        if (c.appliedEpoch == report.appliedEpoch && c.songId == report.songId && c.trackName == report.trackName && c.endUs == report.endUs &&
            c.ready == report.ready && c.located == report.located && c.review == report.review &&
            c.editingCues == report.editingCues) return
        c.editingCues = report.editingCues
        c.appliedEpoch = report.appliedEpoch
        c.trackName = report.trackName
        c.endUs = report.endUs.coerceAtLeast(0)
        c.ready = report.ready
        c.located = report.located
        c.review = report.review
        c.songId = report.songId
        broadcastMembers()
    }

    @Synchronized
    fun broadcastMembers() {
        val members = membersSnapshot()
        val endUs = listener.onMembersChanged(members)
        // 先发完这一版快照，再处理失联成员，避免嵌套广播把旧名单送到最后。
        val message = Msg(type = MsgType.MEMBERS, from = "host", name = roomName, members = members,
            endUs = endUs, songId = currentSongId(), features = members.commonFeatures())
        val failed = clients.values.toList().filterNot { it.link.write(message) }
        failed.forEach { disconnect(it.id) }
    }

    fun broadcast(msg: Msg) {
        clients.values.toList().forEach { c ->
            if (!c.link.write(msg)) {
                Log.w(TAG, "广播失败，断开 ${c.id}（type=${msg.type}）")
                disconnect(c.id)
            }
        }
    }

    fun sendTo(id: String, msg: Msg) {
        clients[id]?.let { c ->
            if (!c.link.write(msg)) disconnect(id)
        }
    }

    private fun disconnect(id: String) {
        val c = clients.remove(id) ?: return
        info("客户端断开 $id")
        c.link.close()
        listener.onLog("${c.name} 离开了房间")
        broadcastMembers()
    }

    fun stop(announceEnd: Boolean = false) {
        info("关闭房间")
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        acceptThread?.let {
            try {
                it.join(300)
            } catch (_: InterruptedException) {
            }
        }
        acceptThread = null
        val peers = clients.values.toList()
        clients.clear()
        if (!announceEnd || peers.isEmpty()) {
            peers.forEach { it.link.close() }
            return
        }
        // 只在主机明确结束时通知成员。慢连接不能卡住主线程或拖住其他手机。
        val pending = java.util.concurrent.CountDownLatch(peers.size)
        peers.forEach { peer ->
            Thread({
                try {
                    peer.link.write(Msg(MsgType.ROOM_ENDED, from = "host"))
                } finally {
                    peer.link.close()
                    pending.countDown()
                }
            }, "band-end-${peer.id}").start()
        }
        Thread({
            if (!pending.await(1, java.util.concurrent.TimeUnit.SECONDS)) peers.forEach { it.link.close() }
        }, "band-end-timeout").start()
    }

    private companion object {
        const val TAG = "IsshoniHost"
        const val READ_TIMEOUT_MS = 8_000
    }
}
