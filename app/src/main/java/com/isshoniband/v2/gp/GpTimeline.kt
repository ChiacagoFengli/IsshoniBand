package com.isshoniband.v2.gp

import com.isshoniband.v2.sync.*
import kotlin.math.roundToLong

/**
 * 谱的文件位置沿展开后的演奏顺序计时。以指定的首拍为本机时钟原点，
 * 这样两种谱能共用 IndependentVideo 的步进、吸附、等待进场和暂停逻辑。
 * 只读它的时钟，不把 GP 接到音频输出或房间分轨上。
 */
internal class GpTimeline(val source: Grid, val course: GpCourse, val offset: Double) {
    val durationUs = course.endUs(source, 0.0)
    val grid = source.copy(anchorUs = (offset * source.beatUs).roundToLong(), active = false)
    fun position(roomUs: Double, room: Grid, shift: Long = 0) = gpBeat(roomUs, room) + offset + shift
    fun filePosition(us: Double) = gpBeat(us, source)
    fun fileUs(roomUs: Double, room: Grid) = (position(roomUs, room) * source.beatUs).roundToLong()

    // Use the same loop re-entry (including audible count-in) as the room.
    // Coordinates here are performed quarter notes, never printed bar numbers.
    fun cycle(plan: RoomPlan, shift: Long = 0L): GpCycle? {
        val loop = plan.loop ?: return null
        val grid = plan.grid
        val end = position(loop.endUs.toDouble(), grid, shift)
        val a = position(loop.startUs.toDouble(), grid, shift)
        val reentry = position(plan.musicEntry(1).toDouble(), grid, shift)
        if (a >= course.length || end <= 0.0 || end <= reentry) return null
        return GpCycle(reentry.coerceAtLeast(0.0), end, a.coerceAtLeast(0.0))
    }

    fun detach(plan: RoomPlan, now: Long, latency: Double): IndependentVideo {
        val here = fileUs(plan.videoTimeUs(now - latency), plan.grid)
        return IndependentVideo(RoomPlan(grid = grid), durationUs).seek(here)
    }

    fun projected(mark: SongBookmark, room: Grid): Long =
        fileUs(mark.exactUs(room).toDouble(), room)
}

internal data class GpCycle(val from: Double, val end: Double, val target: Double)
