package com.isshoniband.v2.net

/** 主机显示完整的 IPv4:端口。手动输入 IP 时仍使用原来的默认端口。 */
internal data class RoomAddress(val host: String, val port: Int) {
    companion object {
        const val DEFAULT_PORT = 9090

        fun parse(input: String): RoomAddress? {
            val raw = input.trim().replace('：', ':')
            if (raw.isEmpty() || raw.any(Char::isWhitespace)) return null
            val host = raw.substringBefore(':')
            if (host.isEmpty() || host.any { it == '/' || it == '?' || it == '#' }) return null
            if (':' !in raw) return RoomAddress(host, DEFAULT_PORT)
            val port = raw.substringAfter(':').takeIf { it.all(Char::isDigit) }?.toIntOrNull()
                ?.takeIf { it in 1..65535 } ?: return null
            return RoomAddress(host, port)
        }
    }
}
