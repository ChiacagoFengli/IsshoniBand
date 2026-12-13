package com.isshoniband.v2.sync

import kotlinx.serialization.Serializable
import java.util.UUID

/** 位置只用房间时间，绝不叠加本机的分轨或耳机偏移。相同位置也可以有不同名称。 */
@Serializable
data class SongBookmark(val id: String, val positionMs: Long, val name: String = "")

/** 列表的修订号独立于播放计划。添加、编辑和删除都不改变播放起点、预备拍或音频线程的 epoch。 */
@Serializable
data class RoomBookmarks(
    val revision: Long = 0,
    val presetName: String = "",
    val items: List<SongBookmark> = emptyList()
) {
    fun receive(next: RoomBookmarks): RoomBookmarks = if (next.revision > revision) next else this
}

// 房间计划使用微秒，编辑时先保证乘回微秒不会溢出。
internal const val MaxBookmarkMs = Long.MAX_VALUE / 1000L

/** 携带歌曲快照的版本，换歌后丢弃旧面板的编辑和删除请求。 */
internal data class BookmarkDraft(val revision: Long, val mark: SongBookmark)

internal fun RoomBookmarks.capture(plan: RoomPlan, hostNowUs: Long): BookmarkDraft {
    val ms = plan.timelineAtHostUs(hostNowUs.toDouble()).toLong().coerceAtLeast(0L) / 1000L
    return BookmarkDraft(revision, SongBookmark(UUID.randomUUID().toString(), ms))
}
