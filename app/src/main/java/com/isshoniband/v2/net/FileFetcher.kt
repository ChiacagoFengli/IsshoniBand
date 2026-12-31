package com.isshoniband.v2.net
import com.isshoniband.v2.sync.*

import android.content.Context
import com.isshoniband.v2.audio.*
import com.isshoniband.v2.prefs.*
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files

internal enum class ReceiveAs { SAVE, USE, COLLECT, SONG }

/** 临时文件全部校验后才移入曲库。放弃本轮接收不删除原有文件。 */
internal class IncomingParts(private val target: File, private val waves: WaveCache) {
    constructor(app: Context) : this(File(app.filesDir, "tracks"), waveformCache(app))
    @Volatile private var active: Socket? = null
    @Volatile private var cancelled = false
    private val voices = linkedMapOf<File,File>()
    private val temps = mutableListOf<File>()
    private val prepared = mutableListOf<File>()
    private val hashes = mutableListOf<String>()

    fun cancel() {
        cancelled = true
        runCatching { active?.close() }
    }

    fun discard() {
        cancel()
        temps.forEach { it.delete() }
    }

    fun fetch(
        listing: ShareListing, address: String, indices: List<Int>, reuse: (File, PackedTrack) -> Boolean,
        current: () -> Boolean, validate: (File) -> Unit = { AudioDecoder.validate(it) }, withVoices: Boolean = true,
        progress: (Int, Int) -> Unit
    ) {
        fun valid() = !cancelled && current()
        require(listing.validated() != null)
        check(target.isDirectory || target.mkdirs()) { "无法打开曲库。" }
        val data = listing.subset(indices)
        data.tracks.forEachIndexed { order, item ->
            check(valid())
            val hash = checkNotNull(item.sha256)
            val found = waves.matching(target, item.bytes, hash, ::valid) {
                it !in prepared && reuse(it, item)
            }
            check(valid())
            hashes += hash
            if (found != null) {
                prepared += found
                progress(order, 100)
                return@forEachIndexed
            }
            require(target.usableSpace > item.bytes + 4_194_304L) { "手机剩余空间不足。" }
            val temp = File.createTempFile("room-", ".part", target)
            temps += temp
            // 内容相同但本机定位有差异时，保留本机版本，避免覆盖或再次联网下载。
            val local = waves.matching(target, item.bytes, hash, ::valid)
                ?: prepared.getOrNull(hashes.dropLast(1).indexOf(hash))
            val actual = writeHashed(temp) { output ->
                check(valid())
                if (local != null) {
                    local.inputStream().use { src ->
                        val buffer = ByteArray(65536)
                        while (valid()) {
                            val count = src.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                } else Socket().use { socket ->
                    active = socket
                    check(valid())
                    socket.soTimeout = 15000
                    socket.connect(InetSocketAddress(address, listing.port), 4000)
                    transferOffer(socket, listing.request(indices[order]), item.bytes, output, ::valid) {
                        progress(order, it)
                    }
                    active = null
                }
            }
            check(valid())
            require(actual == hash && temp.length() == item.bytes) { "分轨内容校验失败，请对方重新共享。" }
            if (local == null) validate(temp)
            check(valid())
            prepared += temp
        }
        if (!withVoices) return
        val keys = listing.data.song.lanes.voices().keys.toList()
        data.song.lanes.voices().forEach { (hash,size) ->
            check(valid())
            val file = target.voice(hash)
            val temp = File.createTempFile("cue-", ".part", target)
            temps += temp
            val actual = writeHashed(temp) { output ->
                Socket().use { socket ->
                    active = socket
                    socket.soTimeout = 15000
                    socket.connect(InetSocketAddress(address, listing.port), 4000)
                    transferOffer(socket, listing.request(listing.data.tracks.size + keys.indexOf(hash)), size, output, ::valid) {}
                    active = null
                }
            }
            require(actual == hash && temp.length() == size) { "提示语音校验失败" }
            if (file.exists()) require(file.readBytes().contentEquals(temp.readBytes()))
            else voices[temp] = file
        }
    }

    /** 只在本机房间状态仍有效的情况下调用，不跨线程修改正在使用的曲目。 */
    fun commit(data: SongPackage, current: () -> Boolean, save: (List<File>, Set<File>) -> Unit): List<File> {
        require(prepared.size == data.tracks.size)
        val added = mutableSetOf<File>()
        val installed = mutableListOf<File>()
        val files = try {
            voices.forEach { (temp,file) ->
                check(!cancelled && current())
                file.parentFile!!.mkdirs()
                Files.move(temp.toPath(), file.toPath())
                installed += file
            }
            val files = prepared.mapIndexed { i, source ->
                check(!cancelled && current() && source.isFile && source.length() == data.tracks[i].bytes)
                if (source !in temps) source else {
                    val file = uniqueMediaFile(target, data.tracks[i].name)
                    Files.move(source.toPath(), file.toPath())
                    added += file
                    file
                }
            }
            check(!cancelled && current())
            save(files, added)
            files
        } catch (failure: Throwable) {
            installed.forEach { it.delete() }
            added.forEach { it.delete() }
            throw failure
        }
        return files
    }

    fun index(files: List<File>) {
        files.forEachIndexed { i, file -> if (file.isFile) waves.register(file, hashes[i]) }
    }
}
