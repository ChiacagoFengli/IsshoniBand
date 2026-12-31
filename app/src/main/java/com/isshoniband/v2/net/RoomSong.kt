package com.isshoniband.v2.net

import com.isshoniband.v2.prefs.SongPackage
import java.io.OutputStream
import java.net.Socket
import java.util.UUID
import kotlinx.serialization.Serializable

/** 主机只转发经确认的清单，音视频按勾选的序号从发布者直取。 */
@Serializable
data class ShareListing(
    val owner: String, val author: String, val address: String, val port: Int,
    val token: String, val song: Boolean, val data: SongPackage
) {
    internal fun validated(): ShareListing? = runCatching {
        require(owner.isNotBlank() && author.length <= 60 && port in 1024..65535)
        require(owner == "host" || !song)
        require(UUID.fromString(token).toString() == token)
        require(address.isEmpty() && owner == "host" ||
            address.isNotEmpty() && address.length <= 80 &&
                address.substringBefore('%').all { it in "0123456789.abcdefABCDEF:" } &&
                (address.contains(':') || address.count { it == '.' } == 3))
        data.checked()
        require(data.tracks.all { it.sha256 != null })
        require(song || ((data.tracks.isNotEmpty() || data.song.lanes.isNotEmpty()) && data.song.bookmarks.isEmpty() && data.loop.isEmpty()))
        this
    }.getOrNull()

    internal fun message(songId: String) = shareMessage(owner, song, songId, this)

    internal fun subset(indices: List<Int>): SongPackage {
        require(indices == indices.distinct().sorted() && indices.all { it in data.tracks.indices })
        val selected = data.chosen?.let { indices.indexOf(it).takeIf { i -> i >= 0 } }
        val files = indices.map { data.tracks[it] }
        val lanes = data.song.lanes.filter { lane -> lane.media.isEmpty() || files.any { it.name == lane.media } }
        return data.copy(song = data.song.copy(lanes = lanes), tracks = files, chosen = selected).checked()
    }

    internal fun request(index: Int) = (if (song) SONG_REQUEST else FILE_REQUEST) + token + "/" + index
}

internal fun shareMessage(owner: String, song: Boolean, songId: String, item: ShareListing? = null) =
    handshake(MsgType.SONG_OFFER, owner, reason = if (song) "song" else "parts")
        .copy(songId = songId, share = item)

internal fun List<ShareListing>.replacing(owner: String, song: Boolean, item: ShareListing?) =
    filterNot { it.owner == owner && it.song == song } + listOfNotNull(item)

internal fun readFileRequest(socket: Socket): String? {
    val input = socket.getInputStream()
    val request = StringBuilder()
    while (true) {
        val b = input.read()
        if (b == 10) return request.toString()
        if (b !in 32..126 || request.length >= 128) return null
        request.append(b.toChar())
    }
}

internal fun serveOffer(socket: Socket, item: FileServer.Offer, command: String, valid: () -> Boolean) {
    val index = command.substringAfterLast('/').toIntOrNull() ?: return
    if (command != item.request(index) || !valid()) return
    val file = item.files.getOrNull(index) ?: return
    file.inputStream().use { source ->
        val output = socket.getOutputStream()
        output.write("OK ${file.length()}\n".toByteArray())
        val buffer = ByteArray(64 * 1024)
        while (valid()) {
            val n = source.read(buffer)
            if (n < 0) break
            if (!valid()) return
            output.write(buffer, 0, n)
        }
        output.flush()
    }
}

internal fun transferOffer(socket: Socket, request: String, expected: Long, target: OutputStream,
    valid: () -> Boolean, progress: (Int) -> Unit) {
    val output = socket.getOutputStream()
    output.write("$request\n".toByteArray())
    output.flush()
    val input = socket.getInputStream().buffered()
    val header = "OK $expected\n".toByteArray()
    require(header.all { input.read() == it.toInt() }) { "分享已结束，请对方重新共享。" }
    val buffer = ByteArray(65536)
    var left = expected
    var last = -1
    while (left > 0) {
        check(valid()) { "接收已取消。" }
        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
        require(n > 0) { "传输中断，请暂停后重试。" }
        target.write(buffer, 0, n)
        left -= n
        val percent = ((expected - left) * 100 / expected).toInt()
        if (last != percent) { last = percent; progress(percent) }
    }
    check(valid()) { "分享已结束。" }
}
