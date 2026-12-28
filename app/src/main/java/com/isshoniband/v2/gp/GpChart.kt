package com.isshoniband.v2.gp

import com.isshoniband.v2.sync.Grid
import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.floor

@Serializable
internal data class GpTrack(
    val name: String, val detail: String, val canTab: Boolean, val active: List<Int>,
    val tuning: String = ""
)

@Serializable
internal data class GpChart(
    val bpm: Double, val tempoChange: Boolean, val bars: List<List<Int>>, val tracks: List<GpTrack>
) {
    // Each entry is [numerator, denominator, opens repeat, play count, irregular timing].
    fun course(): GpCourse {
        require(bars.size in 1..2400 && tracks.size in 1..64 && bars.size * tracks.size <= 24000)
        require(bars.all { it.size == 5 && it[0] in 1..255 && it[1] in 1..256 })
        require(tracks.all { t -> t.name.length <= 80 && t.tuning.length <= 80 &&
            t.detail.length <= 120 && t.active.all { it in bars.indices } })
        val meter = bars.first()[0]
        fun manual(why: String) = GpCourse(meter, bars.indices.toList(), why)
        if (tempoChange) return manual("谱中有速度变化")
        if (bars.any { it[0] != meter || it[1] != bars.first()[1] }) return manual("谱中有拍号变化")
        if (meter !in 2..4 || bars.first()[1] != 4) return manual("暂不自动跟随 " + meter + "/" + bars.first()[1] + " 拍")
        if (bars.any { it[4] != 0 }) return manual("含不规则小节、弱起、延长、不同结尾或特殊跳转")
        if (!bpm.isFinite() || bpm !in 30.0..325.0) return manual("无法确定谱速")
        val order = ArrayList<Int>()
        var start = -1
        var implicitStart = 0
        for ((i, m) in bars.withIndex()) {
            if (m[2] == 1) {
                if (start >= 0) return manual("有嵌套反复")
                start = i
            }
            order.add(i)
            if (m[3] != 0) {
                val from = if (start >= 0) start else implicitStart
                if (m[3] !in 2..32 || from > i || order.size + (i - from + 1) * (m[3] - 1) > 8192)
                    return manual("反复次数或范围异常")
                repeat(m[3] - 1) { for (j in from..i) order.add(j) }
                start = -1
                implicitStart = i + 1
            }
            if (order.size > 8192) return manual("反复段过长")
        }
        if (start >= 0) return manual("反复记号未闭合")
        return GpCourse(meter, order)
    }
}

internal data class GpPlace(val bar: Int, val pass: Int, val passes: Int, val beat: Double, val visit: Int) {
    fun label(): String = buildString {
        append(bar + 1).append(" 小节 · ").append(beat.toInt() + 1).append(" 拍")
        if (passes > 1) append(" · 第 ").append(pass).append(" 遍")
    }
}

/** A visit is a performed measure. Repeats can have several visits to the same printed bar. */
internal class GpCourse(val meter: Int, val order: List<Int>, val warning: String? = null) {
    val length = order.size * meter
    val visits = order.indices.groupBy { order[it] }
    private val passNumbers = IntArray(order.size).also { a ->
        visits.values.forEach { v -> v.forEachIndexed { i, x -> a[x] = i + 1 } }
    }

    fun at(position: Double): GpPlace? {
        if (position < 0.0 || position >= length || !position.isFinite()) return null
        val v = floor(position / meter).toInt()
        val bar = order[v]
        return GpPlace(bar, passNumbers[v], visits.getValue(bar).size, position - v * meter, v)
    }

    fun nextActive(track: GpTrack): IntArray {
        val active = track.active.toHashSet()
        var next = -1
        return IntArray(order.size).also { map ->
            for (v in order.indices.reversed()) {
                if (order[v] in active) next = v
                map[v] = next
            }
        }
    }

    fun anchor(visit: Int, beat: Int, roomBar: Int, roomBeat: Int): Int? {
        if (visit !in order.indices || beat !in 0 until meter || roomBar !in 1..9999 || roomBeat !in 1..meter) return null
        return visit * meter + beat - ((roomBar - 1) * meter + roomBeat - 1)
    }

    fun endUs(grid: Grid, offset: Int): Long =
        if (warning == null && meter == grid.beatsPerBar && offset < length)
            ceil((length - offset) * grid.beatUs).toLong() else 0L
}

// Room boundaries use floor(microseconds), including at a decimal tempo.
internal fun gpBeat(us: Double, grid: Grid): Double {
    val n = grid.beatIndexAtOrBefore(us + .999999)
    return if (floor(grid.beatTimeUs(n)) <= us) n + ((us - grid.beatTimeUs(n)) / grid.beatUs).coerceAtLeast(0.0)
    else (us - grid.anchorUs) / grid.beatUs
}

@Serializable
internal data class GpAlignment(val offset: Int, val meter: Int, val tempo: Double, val visit: Int, val beat: Int) {
    fun fits(grid: Grid, course: GpCourse) = course.warning == null && meter == grid.beatsPerBar &&
        meter == course.meter && tempo == grid.effectiveBpm && visit in course.order.indices &&
        beat in 0 until meter && offset in (-9999 * meter) until course.length
}
