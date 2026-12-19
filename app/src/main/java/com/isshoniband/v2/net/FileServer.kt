package com.isshoniband.v2.net

import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** 只允许本轮手动发布的文件。停止共享和中断下载都不拥有源文件的删除权。 */
internal class FileServer(private val paused: () -> Boolean = { false }) {
    internal data class Offer(val token: String, val files: List<File>, val song: Boolean = false) {
        fun request(index: Int) = (if (song) SONG_REQUEST else FILE_REQUEST) + token + "/" + index
    }
    @Volatile private var listener: ServerSocket? = null
    private val offers = ConcurrentHashMap<Boolean, Offer>()
    private val clients = ConcurrentHashMap<Socket, String>()
    private val generation = AtomicLong()

    @Synchronized
    fun publish(item: Offer, current: () -> Boolean = { true }): Int {
        check(current() && !paused())
        val server = listener ?: ServerSocket(0).also {
            listener = it
            Thread({ acceptLoop(it) }, "band-shares").start()
        }
        val old = offers.put(item.song, item)
        if (old != null) closeToken(old.token)
        return server.localPort
    }

    private fun closeToken(token: String) {
        clients.forEach { (socket, key) -> if (key == token) runCatching { socket.close() } }
    }

    /** 计划开始时双方都打断 I/O。即使马上暂停，旧连接也不能继续。 */
    fun interrupt() {
        generation.incrementAndGet()
        clients.keys.forEach { socket -> runCatching { socket.close() } }
    }

    @Synchronized
    fun withdraw(song: Boolean? = null, token: String? = null) {
        if (song == null) offers.clear()
        else {
            val old = offers[song] ?: return
            if (token != null && old.token != token) return
            offers.remove(song)
            closeToken(old.token)
        }
        if (offers.isEmpty()) {
            val server = listener
            listener = null
            runCatching { server?.close() }
            interrupt()
        }
    }

    private fun acceptLoop(server: ServerSocket) {
        while (listener === server) {
            val socket = try { server.accept() } catch (_: Exception) { return }
            val epoch = generation.get()
            fun open() = generation.get() == epoch && listener === server && !paused()
            if (clients.size >= 16 || !open()) {
                runCatching { socket.close() }
                continue
            }
            clients[socket] = ""
            Thread({
                try {
                    socket.use { link ->
                        link.soTimeout = 8000
                        if (!open()) return@use
                        val command = readFileRequest(link) ?: return@use
                        val item = offers[command.startsWith(SONG_REQUEST)] ?: return@use
                        clients[socket] = item.token
                        serveOffer(link, item, command) { open() && offers[item.song] === item }
                    }
                } catch (_: Exception) {
                    // 接收方退出或开始排练会关闭连接。
                } finally { clients.remove(socket) }
            }, "band-file-conn").start()
        }
    }
}
