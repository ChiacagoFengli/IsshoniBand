package com.isshoniband.v2.gp

import com.isshoniband.v2.sync.BeatsPerBarRange
import com.isshoniband.v2.sync.Grid
import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.floor

// alphaTab uses 960 ticks per quarter note, regardless of the printed meter.
private const val QUARTER = 960
internal data class GpMeasure(val ticks: Int, val unitTicks: Int = QUARTER)

@Serializable
internal data class GpTrack(
    val name: String, val detail: String, val canTab: Boolean, val active: List<Int>,
    val tuning: String = ""
)

@Serializable
internal data class GpChart(
    val bpm: Double, val tempoChange: Boolean, val bars: List<List<Int>>, val tracks: List<GpTrack>,
    val ticks: List<Int> = emptyList(), val tempoBar: Int = 0, val numbers: List<String> = emptyList()
) {
    // Each entry is [numerator, denominator, opens repeat, play count, timing issue or ending marker from reader.js].
    fun course(): GpCourse {
        require(bars.size in 1..2400 && tracks.size in 1..64 && bars.size * tracks.size <= 24000)
        require(bars.all { it.size == 5 && it[0] in 1..255 && it[1] in 1..256 })
        require(tracks.all { t -> t.name.length <= 80 && t.tuning.length <= 80 &&
            t.detail.length <= 120 && t.active.all { it in bars.indices } })
        require(ticks.isEmpty() || ticks.size == bars.size)
        require(numbers.isEmpty() || numbers.size == bars.size && numbers.all { it.length in 1..16 })
        fun title(index: Int) = printedBar(numbers.getOrNull(index) ?: (index + 1).toString())
        fun manual(why: String) = GpCourse(1, bars.indices.toList(), why, numbers = numbers)
        if (tempoChange) return manual(if (tempoBar in 1..bars.size) "${title(tempoBar - 1)}有速度变化" else "谱中有速度变化")
        if (!bpm.isFinite() || bpm !in 30.0..325.0) return manual("无法确定谱速")
        val measures = bars.mapIndexed { i, bar ->
            val (n, d, _, _, issue) = bar
            val reason = when (issue) {
                0, 7, 8 -> null
                2 -> "是自由时值"
                3 -> "有延长记号"
                4 -> "有特殊跳转"
                5 -> "有不同结尾"
                6 -> "的声部超出小节线"
                else -> "的时值不明确"
            }
            if (reason != null) return manual("${title(i)}$reason")
            if (d.countOneBits() != 1) return manual("${title(i)}的拍号无法换算")
            val unit = QUARTER * 4 / d
            val span = ticks.getOrNull(i) ?: (n * unit)
            if (span !in 1..(n * unit)) return manual("${title(i)}的时值与拍号冲突")
            GpMeasure(span, unit)
        }
        // Use a single local pulse for nonuniform scores. The room keeps its own meter.
        val first = bars.first()[0]
        val meter = if (first in 2..4 && bars.indices.all { i ->
                bars[i][0] == first && bars[i][1] == 4 && measures[i].ticks == first * QUARTER
            }) first else 1
        val order = ArrayList<Int>()
        var start = -1
        var implicitStart = 0
        var firstEnding = -1
        var secondAt = -1
        for ((i, m) in bars.withIndex()) {
            if (m[2] == 1) {
                if (start >= 0) return manual("${title(i)}有嵌套反复")
                start = i
            }
            if (m[4] == 7) {
                if (start < 0 || i <= start || (firstEnding >= 0 && bars[i - 1][4] != 7))
                    return manual("${title(i)}的一房标记不明确")
                if (firstEnding < 0) firstEnding = i
            } else if (m[4] == 8) {
                if (secondAt != i || start >= 0 || m[3] != 0)
                    return manual("${title(i)}的二房标记不明确")
                secondAt = i + 1
                implicitStart = i + 1
            }
            order.add(i)
            if (m[3] != 0) {
                val from = if (start >= 0) start else implicitStart
                if (firstEnding >= 0 && (m[3] != 2 || bars.getOrNull(i + 1)?.get(4) != 8))
                    return manual("${title(i)}的反复结尾未配对")
                val repeatEnd = if (firstEnding >= 0) firstEnding else i + 1
                if (m[3] !in 2..32 || from >= repeatEnd || order.size + (repeatEnd - from) * (m[3] - 1) > 8192)
                    return manual("${title(i)}反复次数或范围异常")
                repeat(m[3] - 1) { for (j in from until repeatEnd) order.add(j) }
                if (firstEnding >= 0) secondAt = i + 1
                firstEnding = -1
                start = -1
                implicitStart = i + 1
            }
            if (order.size > 8192) return manual("${title(i)}反复段过长")
        }
        if (start >= 0) return manual("${title(start)}的反复记号未闭合")
        return GpCourse(meter, order, measures = measures, numbers = numbers)
    }
}

private fun printedBar(number: String) = if (number == "弱起") number else "第 $number 小节"

internal data class GpPlace(
    val bar: Int, val pass: Int, val passes: Int, val beat: Double, val visit: Int,
    val unitTicks: Int = QUARTER, val number: String = (bar + 1).toString()
) {
    val printedBeat get() = floor((beat * QUARTER + 1e-7) / unitTicks).toInt()
    fun label(): String = buildString {
        append(number).append(if (number == "弱起") " · " else " 小节 · ").append(printedBeat + 1).append(" 拍")
        if (passes > 1) append(" · 第 ").append(pass).append(" 遍")
    }
}

/** A visit is a performed measure. Repeats can have several visits to the same printed bar. */
internal class GpCourse(
    val meter: Int, val order: List<Int>, val warning: String? = null,
    private val measures: List<GpMeasure> = List(order.size) { GpMeasure(meter * QUARTER) },
    private val numbers: List<String> = emptyList()
) {
    fun number(bar: Int) = numbers.getOrNull(bar) ?: (bar + 1).toString()
    fun title(bar: Int) = printedBar(number(bar))
    val continuous get() = meter == 1
    fun accepts(roomMeter: Int) = roomMeter in BeatsPerBarRange && (continuous || meter == roomMeter)
    // Prefix sums stay in integral ticks through repeats, pickups and changes of meter.
    private val starts = LongArray(order.size + 1).also { a ->
        for (v in order.indices) a[v + 1] = a[v] + measures[order[v]].ticks
    }
    val length = starts.last().toDouble() / QUARTER
    fun start(visit: Int) = starts[visit].toDouble() / QUARTER
    fun hasBeat(bar: Int, beat: Int): Boolean {
        val m = measures.getOrNull(bar) ?: return false
        return beat >= 0 && beat.toLong() * m.unitTicks < m.ticks
    }

    /** Beat selection is in printed units, transport positions in quarter notes. */
    fun point(visit: Int, beat: Int): Double? {
        val bar = order.getOrNull(visit) ?: return null
        if (!hasBeat(bar, beat)) return null
        return (starts[visit] + beat * measures[bar].unitTicks).toDouble() / QUARTER
    }

    val visits = order.indices.groupBy { order[it] }
    private val passNumbers = IntArray(order.size).also { a ->
        visits.values.forEach { v -> v.forEachIndexed { i, x -> a[x] = i + 1 } }
    }

    fun at(position: Double): GpPlace? {
        if (position < 0.0 || position >= length || !position.isFinite()) return null
        val tick = floor(position * QUARTER + 1e-7).toLong()
        val index = starts.binarySearch(tick)
        val v = if (index < 0) -index - 2 else index
        val bar = order.getOrNull(v) ?: return null
        return GpPlace(bar, passNumbers[v], visits.getValue(bar).size, (position - start(v)).coerceAtLeast(0.0),
            v, measures[bar].unitTicks, number(bar))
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

    fun anchor(visit: Int, beat: Int, roomBar: Int, roomBeat: Int, roomMeter: Int = meter): Double? {
        if (!accepts(roomMeter) || roomBar !in 1..9999 || roomBeat !in 1..roomMeter) return null
        val here = point(visit, beat) ?: return null
        return here - ((roomBar - 1) * roomMeter + roomBeat - 1)
    }

    fun endUs(grid: Grid, offset: Double): Long =
        if (warning == null && accepts(grid.beatsPerBar) && offset.isFinite() && offset < length)
            ceil(grid.durationToBeat(length - offset)).toLong() else 0L
}

// The room and score both round down to whole microseconds. Snap to the exact
// tick at that boundary so a tap on a fractional pickup never lands one bar early.
internal fun gpBeat(us: Double, grid: Grid): Double {
    val raw = grid.fractionalBeat(us)
    val next = ceil(raw * QUARTER) / QUARTER
    return if (floor(grid.anchorUs + grid.durationToBeat(next)) <= us) next else raw
}

@Serializable
internal data class GpAlignment(val offset: Double, val meter: Int, val tempo: Double, val visit: Int, val beat: Int) {
    fun fits(grid: Grid, course: GpCourse) = course.warning == null && meter == grid.beatsPerBar &&
        course.accepts(meter) && tempo == grid.effectiveBpm && course.point(visit, beat) != null &&
        offset >= -9999 * meter && offset < course.length
}
