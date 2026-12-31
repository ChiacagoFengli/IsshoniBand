package com.isshoniband.v2.sync

import android.content.Context
import com.isshoniband.v2.net.*
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.prefs.SongLibrary
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** 每间房独立的收发任务。音频计划不等待下载、摘要计算或清理完成。 */
internal class RoomExchange(
    private val app: Context, private val state: MutableStateFlow<SessionState>,
    private val scope: CoroutineScope, private val outgoing: (Msg) -> Unit,
    private val reload: (SongLibrary) -> Unit
) {
    private fun playbackBusy() = Session.isRehearsing || Session.plan.value.isPlaying ||
        Session.controller.value?.independentPlan()?.isPlaying == true
    private val server = FileServer { playbackBusy() || !state.value.connected }
    private val sequence = AtomicLong()
    private val store = PresetStore(app)
    @Volatile private var incoming: IncomingParts? = null
    @Volatile private var receiving: String? = null
    @Volatile private var preparing: Boolean? = null

    fun interrupt(reason: String = "已取消传输。") {
        sequence.incrementAndGet()
        server.interrupt()
        incoming?.cancel()
        incoming = null
        receiving = null
        preparing = null
        state.update { if (it.transferring) it.copy(transferring = false, exchangeStatus = reason) else it }
    }

    fun clear() {
        interrupt("")
        server.withdraw()
        state.update { it.copy(shares = emptyList(), exchangeStatus = "") }
    }

    fun prune() {
        val key = receiving ?: return
        if (state.value.shares.none { it.token == key }) interrupt("对方已撤回共享或离开。")
    }

    fun invalidate(file: File) {
        if (preparing != null) interrupt("分轨已更新，请重新共享。")
        val st = state.value
        st.shares.filter { it.owner == st.selfId && it.data.tracks.any { p -> p.name == file.name } }
            .forEach { withdraw(it.song) }
    }

    fun withdraw(song: Boolean) {
        if (preparing == song) interrupt("已取消共享。")
        val st = state.value
        val item = st.shares.firstOrNull { it.owner == st.selfId && it.song == song } ?: return
        server.withdraw(song, item.token)
        val msg = shareMessage(st.selfId, song, st.bookmarks.songId)
        state.update { it.copy(shares = it.shares.replacing(st.selfId, song, null), exchangeStatus = "") }
        outgoing(msg)
    }

    /** 对方不能自己指定来源地址、冒用主机或改动另一位成员的共享。 */
    fun receiveDirectory(msg: Msg, via: HostServer? = null, peer: String = msg.from) {
        val st = state.value
        if (!compatible(msg.ver, msg.appVersion) || st.bookmarks.songId != msg.songId ||
            msg.reason !in setOf("song", "parts") || st.personal) return
        val song = msg.reason == "song"
        if (song && peer != "host") return
        if (via != null && st.members.none { it.id == peer }) return
        val item = msg.share?.let { raw ->
            if (raw.song != song) return
            if (via != null) via.sharedBy(peer, raw) ?: return
            else raw.takeIf { it.owner == peer }?.validated() ?: return
        }
        state.update { it.copy(shares = it.shares.replacing(peer, song, item)) }
        prune()
        if (via != null) outgoing(shareMessage(peer, song, st.bookmarks.songId, item))
    }

    private fun available(st: SessionState) =
        st.connected && !st.personal && !st.transferring && !playbackBusy()

    private fun active(ticket: Long, st: SessionState) = ticket == sequence.get() &&
        scope.isActive && !playbackBusy() &&
        state.value.let { it.connected && it.selfId == st.selfId && it.bookmarks.songId == st.bookmarks.songId }

    private fun report(ticket: Long, status: String, done: Boolean = false) {
        state.update { if (ticket == sequence.get()) it.copy(exchangeStatus = status, transferring = !done) else it }
    }

    private fun errorText(e: Exception) = e.message?.takeIf { s -> s.any { it in '一'..'龥' } }
        ?: "共享中断，请检查两台设备的 Wi-Fi 和剩余空间。"

    fun publish(song: Boolean, files: List<File>, lanes: List<CueLane> = emptyList()) {
        val st = state.value
        val title = if (song) st.bookmarks.presetName else ""
        if (!available(st) || (song && (title.isBlank() || st.role != Role.HOST)) || (!song && files.isEmpty() && lanes.isEmpty())) return
        val ticket = sequence.incrementAndGet()
        preparing = song
        report(ticket, "正在核对分轨…")
        scope.launch(Dispatchers.Main.immediate) {
            val token = UUID.randomUUID().toString()
            var sent = false
            try {
                val ready = withContext(Dispatchers.IO) {
                    val data = store.sharing(title, files, lanes) { active(ticket, st) }
                    val voices = data.song.lanes.voices().map { (key,size) ->
                        File(app.filesDir, "tracks").voice(key).also { require(it.isFile && it.length() == size) { "缺少提示语音" } }
                    }
                    val port = server.publish(FileServer.Offer(token, files + voices, song)) { active(ticket, st) }
                    ShareListing(st.selfId, st.selfName.take(60), "", port, token, song, data)
                }
                if (!active(ticket, st)) return@launch
                state.update { it.copy(shares = it.shares.replacing(st.selfId, song, ready)) }
                outgoing(ready.message(st.bookmarks.songId))
                sent = true
                report(ticket, "已共享 · ${files.size} 条分轨", true)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { report(ticket, errorText(e), true) }
            finally {
                if (!sent) server.withdraw(song, token)
                if (ticket == sequence.get()) preparing = null
            }
        }
    }

    fun accept(listing: ShareListing, indices: List<Int>, mode: ReceiveAs, follow: Boolean? = null) {
        val st = state.value
        val ctrl = Session.controller.value ?: return
        if (!available(st) || listing.owner == st.selfId || listing !in st.shares || ctrl.loading) return
        if (mode == ReceiveAs.SONG && !listing.song && listing.data.song.lanes.isEmpty() || mode != ReceiveAs.SONG && indices.isEmpty()) return
        if ((mode == ReceiveAs.COLLECT || mode == ReceiveAs.USE) && indices.size != 1) return
        val collect = if (mode == ReceiveAs.COLLECT) st.bookmarks.presetName else ""
        if (mode == ReceiveAs.COLLECT && (st.role != Role.HOST || collect.isBlank())) return
        val ticket = sequence.incrementAndGet()
        val client = IncomingParts(app)
        incoming = client
        receiving = listing.token
        val address = if (listing.owner == "host") st.lastIp else listing.address
        fun current() = active(ticket, st) && Session.controller.value === ctrl && listing in state.value.shares
        report(ticket, "正在核对本机分轨…")
        scope.launch(Dispatchers.Main.immediate) {
            try {
                val selected = listing.subset(indices)
                val data = if (mode == ReceiveAs.SONG) selected else selected.copy(song = selected.song.copy(lanes = emptyList()))
                withContext(Dispatchers.IO) {
                    client.fetch(listing, address, indices, store::canReuse, ::current, withVoices = mode == ReceiveAs.SONG) { i, percent ->
                        report(ticket, "正在接收 ${i + 1}/${indices.size} · $percent%")
                    }
                }
                check(current())
                var name = ""
                val saved = client.commit(data, ::current) { files, added ->
                    val (library, result) = store.receiveParts(data, files, added, mode == ReceiveAs.SONG, collect, follow)
                    reload(library)
                    name = result
                }
                scope.launch(Dispatchers.IO) { client.index(saved) }
                if (mode == ReceiveAs.COLLECT) withdraw(true)
                if (mode == ReceiveAs.USE && current()) ctrl.loadTrack(saved.single(), "", follow)
                report(ticket, when (mode) {
                    ReceiveAs.COLLECT -> "已收录到「$name」"
                    ReceiveAs.SONG -> "已保存曲目「$name」"
                    ReceiveAs.USE -> "已存到本机，正在打开分轨"
                    ReceiveAs.SAVE -> "已存到本机分轨 · ${saved.size} 条"
                }, true)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { report(ticket, errorText(e), true) }
            finally {
                if (ticket == sequence.get()) { incoming = null; receiving = null }
                withContext(NonCancellable + Dispatchers.IO) { client.discard() }
            }
        }
    }
}
