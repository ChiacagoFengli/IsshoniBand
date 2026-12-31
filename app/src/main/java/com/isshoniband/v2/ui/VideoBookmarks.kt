package com.isshoniband.v2.ui
import com.isshoniband.v2.sync.issue

import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.rehearsal.RoomController
import com.isshoniband.v2.sync.*
import java.io.File
import java.util.UUID

/** 按文件保存独立书签。对拍、自由模式点击房间书签也只操作本机。 */
internal class LocalScoreBookmarks(
    val title: String, private val grid: Grid, private val durationUs: Long,
    initial: List<SongBookmark>, private val position: () -> Long?,
    private val seek: (Long) -> Unit, private val persist: (List<SongBookmark>) -> Boolean
) {
    var book by mutableStateOf(RoomBookmarks(items = initial.sortedBy { target(it) }))
        private set
    var draft by mutableStateOf<LabelRequest?>(null)
    val picker = PracticePicker(null)
    fun target(mark: SongBookmark) = mark.fileUs(grid)
    private fun save(next: List<SongBookmark>) {
        val ordered = next.sortedBy { target(it) }
        if (persist(ordered)) book = book.copy(revision = book.revision + 1, items = ordered)
    }
    fun newLabel() = BookmarkDraft(book.revision, SongBookmark(UUID.randomUUID().toString(),
        ((position() ?: 0L) / 1000L).coerceIn(0L, BookmarkArchiveLimitMs)), creating = true)
    fun add(): String? {
        val ms = (position() ?: return null) / 1000L
        if (book.items.size >= BookmarkCountLimit) return title + "书签已满"
        if (ms > BookmarkArchiveLimitMs) return "书签位置不能超过 24 小时"
        save(book.items + SongBookmark(UUID.randomUUID().toString(), ms))
        return null
    }
    fun jump(mark: SongBookmark): String? {
        val pos = target(mark)
        if (pos !in 0L..durationUs) return "书签在" + title + "范围外"
        seek(pos)
        return null
    }
    fun finish(request: BookmarkDraft, result: SongBookmark?) {
        if (request.revision != book.revision) return
        if (request.creating) {
            if (result != null && book.items.size < BookmarkCountLimit) save(book.items + result)
            return
        }
        save(book.items.mapNotNull {
            if (it.id == request.mark.id) result else it
        })
    }

}

internal data class ProjectedMark(val original: SongBookmark, val fileUs: Long)

@Composable
internal fun ScoreMarkList(
    local: LocalScoreBookmarks, grid: Grid, durationUs: Long, shared: List<ProjectedMark>,
    following: Boolean, cueController: RoomController? = null, onJump: (Long) -> Unit
) {
    BookmarkSection(local.book, true, "", grid, false, local.picker, durationUs,
        edit = { local.draft = it }, local = local, cueController = cueController)
    SupportingText(if (following) "点书签只调整本机到最近的整拍，保持跟随。"
        else local.title + "书签保存在本机。点书签仅暂停并定位本机" + local.title + "。")
    if (shared.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        Text("房间书签", style = MaterialTheme.typography.titleSmall)
        for (item in shared) key(item.original.id) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onJump(item.fileUs) },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(bookmarkTime(item.fileUs / 1000L), style = MaterialTheme.typography.labelMedium)
                Column(Modifier.weight(1f)) {
                    if (item.original.name.isNotEmpty()) Text(item.original.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    SupportingText(scoreLabel(grid, item.fileUs))
                }
            }
        }
    }
}

internal class ScorePanel(
    val playback: ScorePlayback,
    val marks: (@Composable () -> Unit)?
)

@Composable
internal fun independentControls(
    video: IndependentVideo, ctrl: RoomController, room: ScoreRoom, shared: RoomBookmarks,
    store: PresetStore, file: File, changeMode: (VideoMode) -> Unit
): ScorePanel {
    val plan = room.plan
    val grid = video.grid
    val end = video.durationUs
    val local = remember(ctrl, file, grid, end) {
        LocalScoreBookmarks("视频", grid, end, store.videoMarks(file, grid),
            { ctrl.videoPlayback.value?.let(ctrl::currentFilePosition) }, ctrl::seekVideo) { marks ->
            if (ctrl.trackFile != file || ctrl.independentPlan()?.grid != grid) false
            else { store.setVideoMarks(file, grid, marks); true }
        }
    }
    val linkedTiming = ctrl.trackTiming
    val projected = remember(shared, plan.grid, linkedTiming, grid, end) {
        shared.items.mapNotNull {
            if (it.issue(plan.grid) != null) return@mapNotNull null
            val us = it.videoUs(plan.grid, grid, linkedTiming)
            if (us in 0L..end) ProjectedMark(it, us) else null
        }.sortedBy { it.fileUs }
    }
    val markers = remember(projected, local.book) {
        val items = local.book.items.filter { local.target(it) in 0L..end } +
            projected.map { SongBookmark(it.original.id, it.fileUs / 1000) }
        local.book.copy(items = items, songId = shared.songId)
    }
    val context = LocalContext.current
    val current = remember(video) { mutableDoubleStateOf(ctrl.currentFilePosition(video).toDouble()) }
    LaunchedEffect(video) {
        while (video.playing) {
            current.doubleValue = ctrl.currentFilePosition(video).toDouble()
            kotlinx.coroutines.delay(33)
        }
    }
    val scrub = remember(ctrl, video) {
        RoomScrub(allowed = { ctrl.videoPlayback.value === video && video.mode == VideoMode.FREE }, submit = ctrl::scrubVideo)
    }
    val controls = ScorePlayback(true, current, end, markers, null, scrub, {
        ctrl.toggleVideo()?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }, ctrl::moveVideo, changeMode, room, mode = video.mode, grid = grid, diff = video.diff,
        trackStartUs = video.timing?.scoreAt(0L) ?: 0.0)
    local.draft?.let { request ->
        BookmarkEditor(request, grid, end, scoreOnly = true, save = {
            local.finish(request.draft, it.mark)
            true
        }) { local.draft = null }
    }
    return ScorePanel(controls) { ScoreMarkList(local, grid, end, projected, video.following, ctrl, ctrl::seekVideo) }
}
