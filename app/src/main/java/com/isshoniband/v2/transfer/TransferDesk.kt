package com.isshoniband.v2.transfer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.isshoniband.v2.audio.AudioDecoder
import com.isshoniband.v2.audio.matching
import com.isshoniband.v2.audio.waveformCache
import com.isshoniband.v2.net.DiscoveredRoom
import com.isshoniband.v2.net.Discovery
import com.isshoniband.v2.net.RoomNames
import com.isshoniband.v2.prefs.PresetStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.*
import java.net.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal fun fileInbox(app: Context) = Inbox(File(app.noBackupFilesDir, "inbox"))

internal data class DeskState(
    val peers: List<DiscoveredRoom> = emptyList(),
    val mail: List<Mail> = emptyList(),
    val pending: Offer? = null,
    val running: Boolean = false,
    val discoveryError: String = "",
    val status: String = "",
    val error: Boolean = false,
    val progress: Float? = null
)

private class Operation(val socket: Socket? = null) {
    @Volatile var cancelled = false
    val decision = CountDownLatch(1)
    @Volatile var accepted = false
    fun checkActive() {
        if (cancelled) throw CancellationException("已取消")
    }
    fun cancel() {
        cancelled = true
        decision.countDown()
        runCatching { socket?.close() }
    }
}

/** 生命周期只跟随文件传输页。没有房间连接，也不轮询曲库。 */
internal class TransferDesk(private val app: Context, private val store: PresetStore, self: String) {
    val state = MutableStateFlow(DeskState())
    private val inbox = fileInbox(app)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val identity = UUID.randomUUID().toString()
    private val service = "isshoni-$identity"
    val device = RoomNames.label(self).ifBlank { "我的设备" }
    val code = identity.take(4).uppercase()
    private val directory = File(app.filesDir, "tracks")
    private var discovery: Discovery? = null
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var active: Operation? = null
    private val requests = ConcurrentHashMap.newKeySet<Socket>()
    val busy get() = active != null

    init {
        scope.launch {
            inbox.recover()
            refreshMail()
        }
    }

    private fun refreshMail() {
        val entries = inbox.list()
        state.update { it.copy(mail = entries) }
    }

    fun start() {
        if (discovery != null) return
        val nsd = Discovery(app, Discovery.TRANSFER_TYPE)
        discovery = nsd
        state.update { it.copy(discoveryError = "") }
        val server = runCatching { ServerSocket(0, 4) }.getOrNull()
        if (server == null) {
            state.update { it.copy(discoveryError = "无法启动接收，请返回后重试。") }
            return
        }
        listener = server
        fun failed() {
            if (listener === server) state.update { it.copy(discoveryError = "发现服务不可用，请检查局域网后刷新。") }
        }
        nsd.register(device, server.localPort, identity = identity, onFailure = ::failed)
        nsd.startDiscovery(onRoom = { peer ->
            if (listener === server && peer.serviceId != service && peer.serviceId.startsWith("isshoni-")) {
                state.update { view ->
                    view.copy(peers = (view.peers.filterNot { it.serviceId == peer.serviceId } + peer)
                        .sortedBy { it.name })
                }
            }
        }, onLost = { id ->
            if (listener === server) state.update { view -> view.copy(peers = view.peers.filterNot { it.serviceId == id }) }
        }, onFailure = ::failed)
        scope.launch {
            while (listener === server && isActive) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                requests.add(socket)
                if (listener !== server || requests.size > 4 || !socket.inetAddress.localOnly()) {
                    requests.remove(socket)
                    socket.close()
                } else launch { incoming(socket, server) }
            }
        }
    }

    fun stop() {
        val previous = listener
        listener = null
        discovery?.release()
        discovery = null
        runCatching { previous?.close() }
        // 已接受的任务可在切换文件选择器等短暂离开时完成。空闲时立即停止广播和监听。
        requests.toTypedArray().filter { it !== active?.socket }.forEach { runCatching { it.close() } }
        if (state.value.pending != null) respond(false)
        state.update { it.copy(peers = emptyList()) }
    }

    fun close() {
        stop()
        cancel()
        scope.cancel()
    }

    fun cancel() {
        active?.cancel()
    }

    fun respond(yes: Boolean) {
        val op = active ?: return
        if (state.value.pending == null) return
        op.accepted = yes
        op.decision.countDown()
        state.update { it.copy(pending = null) }
    }

    @Synchronized private fun begin(op: Operation, label: String): Boolean {
        if (busy || !scope.isActive) return false
        active = op
        state.update { it.copy(running = true, status = label, error = false, progress = null) }
        return true
    }

    @Synchronized private fun finish(op: Operation, message: String, failed: Boolean) {
        if (active !== op) return
        active = null
        state.update { it.copy(running = false, pending = null, progress = null,
            error = failed && !op.cancelled, status = if (op.cancelled) "已取消，传完的文件已保留。" else message) }
    }

    private fun issue(e: Exception): String = when (e) {
        is SocketTimeoutException -> "等待超时，请确认双方都在文件传输页。"
        is SocketException -> "连接已中断，已收好的文件会保留。"
        else -> e.message?.takeIf { it.any { c -> c in '一'..'龥' } }?.take(120)
            ?: "操作未完成，请检查文件、网络和剩余空间。"
    }

    private fun progress(op: Operation, verb: String, files: List<FileInfo>): Progress {
        val total = files.sumOf { it.size }.coerceAtLeast(1)
        var tick = -1
        var lastIndex = -1
        return Progress { index, bytes ->
            op.checkActive()
            val percent = (bytes * 100 / total).toInt().coerceIn(0, 100)
            if (tick != percent || index != lastIndex) {
                tick = percent
                lastIndex = index
                state.update { it.copy(status = "$verb ${index+1}/${files.size} · $percent%", progress = percent / 100f) }
            }
        }
    }

    private fun summary(receipt: Receipt, verb: String) =
        "$verb ${receipt.total} 份文件" + if (receipt.reused > 0) "，其中 ${receipt.reused} 份已在收件箱。" else "。"

    private fun incoming(socket: Socket, server: ServerSocket) {
        val op = Operation(socket)
        try {
            var report: Progress? = null
            val result = FilePipe.receive(socket, service, inbox, accept = { offer ->
                if (listener !== server || !begin(op, "收到文件请求")) null
                else {
                    state.update { it.copy(pending = offer) }
                    val approved = listener === server && op.decision.await(60, TimeUnit.SECONDS) && op.accepted
                    state.update { it.copy(pending = null) }
                    if (approved) {
                        report = progress(op, "正在接收", offer.files)
                        state.update { it.copy(status = "正在接收…", progress = 0f) }
                    }
                    approved
                }
            }, progress = Progress { i, n -> report?.update(i, n) })
            finish(op, result?.let { summary(it, "已收到") } ?: "未接收文件。", false)
        } catch (e: Exception) {
            finish(op, issue(e), true)
        } finally {
            requests.remove(socket)
            runCatching { socket.close() }
            if (op.accepted) refreshMail()
        }
    }

    private fun run(label: String, socket: Socket? = null, block: (Operation) -> String) {
        val op = Operation(socket)
        if (!begin(op, label)) {
            socket?.close()
            return
        }
        scope.launch {
            try {
                op.checkActive()
                finish(op, block(op), false)
            } catch (e: Exception) {
                finish(op, issue(e), true)
            } finally {
                runCatching { socket?.close() }
                refreshMail()
            }
        }
    }

    private fun send(peer: DiscoveredRoom, prepare: (Operation, MutableList<File>) -> List<SourceFile>) {
        val socket = Socket()
        run("正在准备文件…", socket) { op ->
            val cleanup = mutableListOf<File>()
            try {
                val sources = prepare(op, cleanup)
                op.checkActive()
                check(sources.all { it.info.valid() } && sources.sumOf { it.info.size } <= MAX_FILE_BYTES) {
                    "文件名无效或总大小超过 17 GiB。"
                }
                val address = InetAddress.getByName(peer.host)
                check(peer.canJoin) { com.isshoniband.v2.net.versionNotice(peer.appVersion) }
                check(address.localOnly()) { "请连接同一局域网。" }
                socket.connect(InetSocketAddress(address, peer.port), 6_000)
                state.update { it.copy(status = "等待 ${peer.name} 接收…") }
                val result = FilePipe.send(socket, peer.serviceId, device, sources,
                    progress(op, "正在发送", sources.map { it.info }))
                summary(result, "已发送")
            } finally {
                cleanup.forEach { it.delete() }
            }
        }
    }

    fun sendTrack(peer: DiscoveredRoom, file: File) = send(peer) { _, _ ->
        check(file.parentFile == directory && file.isFile) { "这份分轨已移除。" }
        listOf(SourceFile(FileInfo(file.name, file.length())) { file.inputStream() })
    }

    fun sendSong(peer: DiscoveredRoom, name: String) = send(peer) { op, cleanup ->
        val temp = File.createTempFile("song-", ".part", app.cacheDir)
        cleanup.add(temp)
        temp.outputStream().use { store.exportSong(name, directory, it) { !op.cancelled } }
        val title = RoomNames.label(name.replace('/', '_').replace('\\', '_')).ifBlank { "曲目" }
        listOf(SourceFile(FileInfo("$title.isshoni.zip", temp.length())) { temp.inputStream() })
    }

    fun sendDocuments(peer: DiscoveredRoom, uris: List<Uri>) = send(peer) { op, cleanup ->
        require(uris.size in 1..MAX_BATCH) { "一次最多选择 $MAX_BATCH 份文件。" }
        val resolver = app.contentResolver
        uris.map { uri ->
            op.checkActive()
            require(uri.scheme == "content")
            var name = "文件"
            var length = -1L
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) {
                    name = it.getString(0) ?: name
                    if (!it.isNull(1)) length = it.getLong(1)
                }
            }
            check(simpleFileName(name)) { "文件名无效，请重命名后再发送。" }
            if (length >= 0) SourceFile(FileInfo(name, length)) { checkNotNull(resolver.openInputStream(uri)) }
            else {
                // 云端提供者可能没有长度。只为这类文件暂存一份，任务结束即清理。
                val tmp = File.createTempFile("offer-", ".part", app.cacheDir)
                cleanup.add(tmp)
                val limit = minOf(MAX_FILE_BYTES, inbox.space())
                checkNotNull(resolver.openInputStream(uri)).use { input ->
                    tmp.outputStream().use { output -> copy(input, output, op, limit) }
                }
                SourceFile(FileInfo(name, tmp.length())) { tmp.inputStream() }
            }
        }
    }

    fun delete(mail: Mail) = run("正在删除…") {
        inbox.delete(mail)
        "已从收件箱删除。"
    }

    fun save(mail: Mail, uri: Uri) = run("正在另存…") { op ->
        val resolver = app.contentResolver
        val length = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
        }
        check(length == null || length == 0L) { "请另选一个空白文件位置。" }
        try {
            inbox.content(mail).inputStream().use { input ->
                checkNotNull(resolver.openOutputStream(uri, "wt")).use { output ->
                    check(copy(input, output, op, mail.file.size) == mail.file.size)
                }
            }
        } catch (e: Exception) {
            // 此 URI 只能来自本次 CreateDocument；绝不改动发送源或收件箱原件。
            runCatching {
                if (android.provider.DocumentsContract.isDocumentUri(app, uri))
                    android.provider.DocumentsContract.deleteDocument(resolver, uri)
            }
            throw e
        }
        "已另存到手机，收件箱原件保留。"
    }

    fun importMail(mail: Mail) = run("正在检查文件…") { op ->
        val file = inbox.content(mail)
        if (mail.file.isSong) {
            val name = file.inputStream().use { store.importSong(it, directory) { !op.cancelled } }
            "已导入《$name》，原包留在收件箱。"
        } else {
            require(mail.file.isMedia)
            val audioOnly = try { AudioDecoder.validate(file) } catch (_: Exception) {
                error("本机无法解码这份分轨，仍可另存到手机。")
            }
            val waves = waveformCache(app)
            val same = waves.matching(directory, mail.file.size, mail.hash, valid = { !op.cancelled })
            op.checkActive()
            val saved = inbox.moveToTracks(mail, directory, same)
            waves.register(saved, mail.hash)
            when {
                same != null -> "本机已有相同分轨，已复用「${saved.name}」。"
                audioOnly -> "已移入本机分轨。本机只能播放音轨。"
                else -> "已移入本机分轨。"
            }
        }
    }

    private fun copy(input: InputStream, output: OutputStream, op: Operation, limit: Long): Long {
        val buffer = ByteArray(64 * 1024)
        var count = 0L
        while (true) {
            op.checkActive()
            val n = input.read(buffer)
            if (n < 0) return count
            count += n
            check(count <= limit) { "文件过大或可用空间不足。" }
            output.write(buffer, 0, n)
        }
    }
}

private fun InetAddress.localOnly() = isSiteLocalAddress || isLinkLocalAddress ||
    (this is Inet6Address && (address[0].toInt() and 0xfe) == 0xfc)
