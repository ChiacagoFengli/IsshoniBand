package com.isshoniband.v2.transfer

import com.isshoniband.v2.audio.uniqueMediaFile
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal const val MAX_FILE_BYTES = 17L * 1024 * 1024 * 1024
internal const val MAX_BATCH = 32
internal const val HEADROOM = 16L * 1024 * 1024

internal fun simpleFileName(name: String): Boolean =
    name.isNotBlank() && name != "." && name != ".." && name.toByteArray().size <= 255 &&
        name.none { it == '/' || it == '\\' || it.isISOControl() ||
            it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }

@Serializable
internal data class FileInfo(val name: String, val size: Long) {
    fun valid() = simpleFileName(name) && size in 0..MAX_FILE_BYTES
    val isSong get() = name.endsWith(".isshoni.zip", true)
    val isMedia get() = name.substringAfterLast('.', "").lowercase() in
        setOf("mp3", "mp4", "m4a", "flac", "wav", "ogg", "opus", "aac", "webm", "mkv", "mov", "m4v")
}

@Serializable
internal data class Mail(
    val id: String, val file: FileInfo, val sender: String, val received: Long, val hash: String
)

internal fun ByteArray.toHex() = joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }

/**
 * 远端文件名只用于展示。原件固定存为随机目录下的 data，资料与文件一起提交。
 * 未完成的写入只有在校验和确认全部成功后才可见。已收到的文件由用户逐份管理。
 */
internal class Inbox(private val root: File) {
    private val entry = Regex("[a-f0-9-]{36}")
    private val stage = Regex("pending-[a-f0-9-]{36}")

    private fun folder(mail: Mail): File {
        require(entry.matches(mail.id))
        return File(root, mail.id)
    }

    fun content(mail: Mail): File = File(folder(mail), "data")
    private fun erase(dir: File) {
        File(dir, "data").delete()
        File(dir, "info").delete()
        dir.delete()
    }

    fun delete(mail: Mail) {
        val dir = folder(mail)
        erase(dir)
        check(!dir.exists()) { "无法删除收件，请重试。" }
    }

    /** 打开收件箱时清理因进程退出而残留的暂存。 */
    fun recover() = synchronized(active) {
        root.listFiles().orEmpty().filter {
            stage.matches(it.name) && it !in active && !Files.isSymbolicLink(it.toPath())
        }.forEach { erase(it) }
    }

    fun list(): List<Mail> = root.listFiles().orEmpty().mapNotNull { dir ->
        if (!entry.matches(dir.name) || Files.isSymbolicLink(dir.toPath())) return@mapNotNull null
        runCatching {
            val mail = Json.decodeFromString(Mail.serializer(), File(dir, "info").readText())
            val data = File(dir, "data")
            mail.takeIf {
                it.id == dir.name && it.file.valid() && data.isFile &&
                    !Files.isSymbolicLink(data.toPath()) && data.length() == it.file.size
            }
        }.getOrNull()
    }.sortedByDescending { it.received }

    fun stage(): File = synchronized(active) {
        check(root.isDirectory || root.mkdirs()) { "无法打开收件箱。" }
        val dir = File(root, "pending-${UUID.randomUUID()}")
        check(dir.mkdir()) { "无法暂存文件，请检查剩余空间。" }
        active.add(dir)
        File(dir, "data")
    }

    fun discard(temp: File) = synchronized(active) {
        val dir = requireNotNull(temp.parentFile)
        if (dir.parentFile == root && stage.matches(dir.name) && active.remove(dir)) erase(dir)
    }

    /** 同名不同内容自动编号。同一内容只保留一份，不覆盖已有文件。 */
    fun commit(temp: File, file: FileInfo, sender: String, hash: String): Boolean = synchronized(active) {
        val dir = requireNotNull(temp.parentFile)
        require(dir in active && dir.parentFile == root && file.valid() && temp.length() == file.size)
        val prior = list()
        if (prior.any { it.file.size == file.size && it.hash == hash }) return false
        var name = file.name
        var n = 1
        val ending = when {
            file.isSong -> file.name.takeLast(".isshoni.zip".length)
            file.name.lastIndexOf('.') > 0 -> "." + file.name.substringAfterLast('.').take(32)
            else -> ""
        }
        while (prior.any { it.file.name == name }) {
            val suffix = " (${++n})$ending"
            var stem = file.name.removeSuffix(ending)
            while ((stem + suffix).toByteArray().size > 255) stem = stem.dropLast(1)
            name = stem.trimEnd { it.isHighSurrogate() } + suffix
        }
        val mail = Mail(UUID.randomUUID().toString(), file.copy(name = name), sender, System.currentTimeMillis(), hash)
        File(dir, "info").writeText(Json.encodeToString(Mail.serializer(), mail))
        Files.move(dir.toPath(), folder(mail).toPath())
        active.remove(dir)
        true
    }

    fun space(): Long {
        if (!root.isDirectory && !root.mkdirs()) throw IOException("无法创建收件箱。")
        return (root.usableSpace - HEADROOM).coerceAtLeast(0)
    }

    /** 同一应用目录内移动。保留分轨原名和已有定位，成功后才移除收件记录。 */
    fun moveToTracks(mail: Mail, dir: File, same: File?): File {
        val source = content(mail)
        require(source.isFile && mail.file.isMedia)
        if (same != null) {
            require(same.isFile && same.parentFile == dir && same.length() == source.length())
            delete(mail)
            return same
        }
        check(dir.isDirectory || dir.mkdirs())
        val destination = uniqueMediaFile(dir, mail.file.name)
        Files.move(source.toPath(), destination.toPath())
        delete(mail)
        return destination
    }

    private companion object {
        val active = mutableSetOf<File>()
    }
}
