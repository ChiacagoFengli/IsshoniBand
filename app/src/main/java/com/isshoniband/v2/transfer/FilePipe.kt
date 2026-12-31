package com.isshoniband.v2.transfer

import com.isshoniband.v2.net.APP_VERSION
import com.isshoniband.v2.net.TRANSFER_VERSION
import com.isshoniband.v2.net.RoomNames
import com.isshoniband.v2.net.canTransfer
import com.isshoniband.v2.net.versionNotice
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.*
import java.net.Socket
import java.security.MessageDigest

@Serializable
internal data class Offer(
    val sender: String,
    val files: List<FileInfo>,
    val target: String,
    val version: String,
    val protocol: Int
) {
    val bytes: Long get() = files.sumOf { it.size }

    fun checked(receiver: String): Offer {
        require(canTransfer(protocol, version)) { versionNotice(version) }
        require(target == receiver) { "对方已重新打开文件传输，请重新选择。" }
        require(sender.isNotBlank() && RoomNames.label(sender) == sender)
        require(files.size in 1..MAX_BATCH && files.all { it.valid() } && bytes <= MAX_FILE_BYTES)
        return this
    }
}

internal data class SourceFile(val info: FileInfo, val open: () -> InputStream)
internal data class Receipt(val total: Int, val reused: Int)

internal fun interface Progress {
    fun update(index: Int, bytes: Long)
}

/** 一条连接只推送这一批文件。只提供名称和长度，收到明确同意才打开源文件。 */
internal object FilePipe {
    private val json = Json { ignoreUnknownKeys = true }
    private const val HEADER_LIMIT = 64 * 1024
    private const val MAGIC = 0x49424631 // IBF1
    private const val ACCEPT = 1
    private const val DENY = 2
    private const val BUSY = 3
    private const val NO_SPACE = 4
    private const val BAD_VERSION = 5
    private const val STALE = 6
    private const val SAVED = 7
    private const val REUSED = 8
    private const val INVALID = 9
    private const val IO_TIMEOUT = 30_000

    fun send(socket: Socket, target: String, sender: String, sources: List<SourceFile>,
             progress: Progress): Receipt {
        val offer = Offer(RoomNames.label(sender).ifBlank { "队友" }, sources.map { it.info },
            target, APP_VERSION, TRANSFER_VERSION).checked(target)
        val meta = json.encodeToString(Offer.serializer(), offer).toByteArray()
        require(meta.size <= HEADER_LIMIT)
        val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 65536))
        val input = DataInputStream(socket.getInputStream())
        socket.soTimeout = 75_000
        out.writeInt(MAGIC)
        out.writeInt(meta.size)
        out.write(meta)
        out.flush()
        when (input.readUnsignedByte()) {
            ACCEPT -> Unit
            DENY -> error("对方未接收或等待超时。")
            BUSY -> error("对方正在处理其他文件，请稍后再试。")
            NO_SPACE -> error("对方收件箱空间不足。")
            BAD_VERSION -> error("文件传输版本不兼容，请检查更新。")
            STALE -> error("对方已重新打开文件传输，请重新选择。")
            else -> error("对方无法接收这批文件。")
        }
        socket.soTimeout = IO_TIMEOUT
        var done = 0L
        var repeats = 0
        sources.forEachIndexed { index, source ->
            val hash = source.open().buffered().use { stream ->
                val digest = copyExact(stream, out, source.info.size) { progress.update(index, done + it) }
                check(stream.read() == -1) { "源文件长度已变化，请重新发送。" }
                digest
            }
            out.write(hash)
            out.flush()
            when (input.readUnsignedByte()) {
                SAVED -> Unit
                REUSED -> repeats++
                else -> error("对方校验或保存失败。")
            }
            done += source.info.size
            progress.update(index, done)
        }
        return Receipt(sources.size, repeats)
    }

    fun receive(socket: Socket, receiver: String, inbox: Inbox,
                accept: (Offer) -> Boolean?, progress: Progress): Receipt? {
        socket.soTimeout = 8_000
        val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 65536))
        val out = DataOutputStream(socket.getOutputStream())
        if (input.readInt() != MAGIC) return null
        val length = input.readInt()
        if (length !in 1..HEADER_LIMIT) return null
        val header = ByteArray(length).also { input.readFully(it) }
        val offer = json.decodeFromString(Offer.serializer(), header.toString(Charsets.UTF_8))
        val result = when {
            !canTransfer(offer.protocol, offer.version) -> BAD_VERSION
            offer.target != receiver -> STALE
            runCatching { offer.checked(receiver) }.isFailure -> INVALID
            offer.bytes > inbox.space() -> NO_SPACE
            else -> when (accept(offer)) {
                true -> ACCEPT
                false -> DENY
                null -> BUSY
            }
        }
        out.writeByte(result)
        out.flush()
        if (result != ACCEPT) return null
        socket.soTimeout = IO_TIMEOUT
        var done = 0L
        var repeats = 0
        offer.files.forEachIndexed { index, file ->
            progress.update(index, done)
            val temp = inbox.stage()
            try {
                val digest = temp.outputStream().buffered().use { sink ->
                    copyExact(input, sink, file.size) { progress.update(index, done + it) }
                }
                val expected = ByteArray(32).also { input.readFully(it) }
                if (!MessageDigest.isEqual(digest, expected)) {
                    out.writeByte(INVALID)
                    error("文件校验失败，请重新发送。")
                }
                check(!socket.isClosed) { "接收已取消。" }
                val added = inbox.commit(temp, file, offer.sender, digest.toHex())
                if (!added) repeats++
                out.writeByte(if (added) SAVED else REUSED)
                out.flush()
                done += file.size
                progress.update(index, done)
            } finally {
                inbox.discard(temp)
            }
        }
        return Receipt(offer.files.size, repeats)
    }

    private inline fun copyExact(input: InputStream, output: OutputStream, length: Long,
                                 progress: (Long) -> Unit): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var count = 0L
        while (count < length) {
            val size = input.read(buffer, 0, minOf(length - count, buffer.size.toLong()).toInt())
            if (size < 1) throw EOFException("文件未传完，连接或源文件已中断。")
            output.write(buffer, 0, size)
            sha.update(buffer, 0, size)
            count += size
            progress(count)
        }
        return sha.digest()
    }
}
