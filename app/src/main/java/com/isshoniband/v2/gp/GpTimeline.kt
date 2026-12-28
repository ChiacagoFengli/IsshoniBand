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

    fun detach(plan: RoomPlan, now: Long, latency: Double): IndependentVideo {
        val here = fileUs(plan.videoTimeUs(now - latency), plan.grid)
        return IndependentVideo(RoomPlan(grid = grid), durationUs).seek(here)
    }

    fun projected(mark: SongBookmark, room: Grid): Long =
        fileUs(mark.exactUs(room).toDouble(), room)
}
