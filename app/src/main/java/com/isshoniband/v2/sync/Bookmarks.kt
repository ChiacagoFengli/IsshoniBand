package com.isshoniband.v2.sync

import kotlinx.serialization.Serializable
import java.util.UUID

internal const val BookmarkNameLimit = 256
internal const val BookmarkCountLimit = 4096
internal const val BookmarkArchiveLimitMs = 86_400_000L

internal fun Long.insideSong(endUs: Long) = this >= 0 && (endUs <= 0 || this <= endUs)

/** 位置只用房间时间，绝不叠加本机的分轨或耳机偏移。相同位置也可以有不同名称。 */
@Serializable
data class SongBookmark(
    val id: String,
    val positionMs: Long,
    val name: String = "",
    val bar: Int? = null,
    val beat: Int? = null,
    val meterChange: Int? = null,
    val oneBar: Boolean = false,
    val tempoChange: Int? = null,
    val rampBeats: Int = 0,
    val offsetMs: Int = 0
) {
    val validOffset get() = offsetMs == 0 || (followsGrid && !structural && offsetMs in -60000..60000)
    internal val shiftUs get() = if (validOffset) offsetMs * 1000L else 0L
    val structural get() = meterChange != null || tempoChange != null
    val followsGrid: Boolean get() = bar != null && beat != null
    fun gridIndex(grid: Grid): Long? {
        val b = bar ?: return null
        val n = beat ?: return null
        if (b < 1 || n < 1 || grid.beatsPerBar < 1) return null
        if (grid.coordinateIssue(b, n) != null) return null
        return grid.firstOf(b.toLong()) + n - 1
    }

    /** 绝对时间书签保留毫秒。拍号书签从网格直接求微秒，避免二次舍入错过拍头。 */
    fun exactUs(grid: Grid): Long = gridIndex(grid)?.let { grid.anchorUs + grid.scoreTimeUs(it) + shiftUs }
        ?: positionMs.coerceIn(0L, MaxBookmarkMs) * 1000L

    fun resolve(grid: Grid, from: Grid = grid): SongBookmark {
        if (!followsGrid) return this
        // 单拍没有小节，切入或退出时按累计拍序换算。其他情况仍按原乐谱小节定位，
        // 无效坐标保留原值，供修复后恢复。
        val mapped = if (!structural && from.singleBeat != grid.singleBeat && grid.changes.isEmpty() && from.changes.isEmpty()) {
            val k = gridIndex(from) ?: return this
            copy(bar = grid.barOf(k).toInt(), beat = grid.posInBar(k) + 1)
        } else this
        return mapped.copy(positionMs = mapped.exactUs(grid).coerceAtLeast(0L) / 1000L)
    }
}

@Serializable
data class PracticeLoop(val a: String, val b: String, val startUs: Long, val endUs: Long) {
    operator fun contains(us: Long) = us in startUs until endUs
    fun constrain(us: Long) = us.coerceIn(startUs, endUs - 1)
    fun periodUs(origin: Long): Long = (endUs - origin).coerceAtLeast(1)
    companion object {
        fun between(a: SongBookmark, b: SongBookmark, grid: Grid, durationUs: Long): PracticeLoop? {
            if (a.issue(grid) != null || b.issue(grid) != null) return null
            val start = a.exactUs(grid)
            val end = b.exactUs(grid)
            // 避免将完全重合或小于一个音频块的端点当成有效段落。
            if (a.id == b.id || start < 0 || end - start < 5_000 || (durationUs > 0 && end > durationUs)) return null
            return PracticeLoop(a.id, b.id, start, end)
        }
    }
}

/** 列表的修订号独立于播放计划。添加、编辑和删除都不改变播放起点、预备拍或音频线程的 epoch。 */
@Serializable
data class RoomBookmarks(
    val revision: Long = 0,
    val presetName: String = "",
    val items: List<SongBookmark> = emptyList(),
    // 单次开曲的标识。修改编排、给草稿命名和换同一曲的分轨均保留它。
    val songId: String = ""
) {
    fun range(aId: String, bId: String, grid: Grid, durationUs: Long): PracticeLoop? {
        val a = items.find { it.id == aId } ?: return null
        val b = items.find { it.id == bId } ?: return null
        return PracticeLoop.between(a, b, grid, durationUs)
    }

    fun receive(next: RoomBookmarks, reconnected: Boolean = false): RoomBookmarks =
        if (reconnected || next.revision > revision) next else this

    fun changedSong(next: RoomBookmarks) = songId.isNotEmpty() && next.songId.isNotEmpty() && songId != next.songId
}

// 房间计划使用微秒，编辑时先保证乘回微秒不会溢出。
internal const val MaxBookmarkMs = Long.MAX_VALUE / 1000L

/** 携带歌曲快照的版本，换歌后丢弃旧面板的编辑和删除请求。 */
internal data class BookmarkDraft(val revision: Long, val mark: SongBookmark, val creating: Boolean = false)

internal fun RoomBookmarks.capture(plan: RoomPlan, hostNowUs: Long): BookmarkDraft {
    val ms = plan.videoTimeUs(hostNowUs.toDouble()).toLong().coerceAtLeast(0L) / 1000L
    return BookmarkDraft(revision, SongBookmark(UUID.randomUUID().toString(), ms))
}
