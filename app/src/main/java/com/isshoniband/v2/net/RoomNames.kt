package com.isshoniband.v2.net

import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 房名只在创建时取一次。截到 DNS-SD TXT 单项限制以内，不截断 Unicode 字符。 */
internal object RoomNames {
    private val clock = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    fun label(raw: String): String {
        var value = raw.filterNot { it.isISOControl() }.trim().take(180)
        while (value.toByteArray().size > 235) value = value.dropLast(1)
        return value.trimEnd { it.isHighSurrogate() || it.isWhitespace() }
    }

    fun initial(song: String = "", part: File? = null, time: LocalTime = LocalTime.now()): String =
        label(part?.nameWithoutExtension ?: song).ifBlank { "排练房 ${time.format(clock)}" }
}
