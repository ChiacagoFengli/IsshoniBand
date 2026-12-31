package com.isshoniband.v2.ui

import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.isshoniband.v2.rehearsal.DraftKey
import com.isshoniband.v2.rehearsal.RoomController
import com.isshoniband.v2.sync.*

internal data class LabelChange(
    val mark: SongBookmark, val cue: Cue? = null, val audio: Boolean = false,
    val openRecorder: Boolean = false
)

private fun RoomController.draftConflict(row: CueRow?, recorder: Boolean): Boolean {
    val key = DraftKey(Session.state.value.bookmarks.songId, trackFile?.name.orEmpty(), cueSong)
    val pending = cueDrafts[key] ?: return false
    return recorder || (row != null && pending.original?.key == row.key)
}

internal fun changeLocalLabel(ctrl: RoomController, row: CueRow?, next: Cue?): String? {
    if (ctrl.loading || Session.controller.value !== ctrl) return "请重新打开当前分轨"
    if (ctrl.draftConflict(row, false)) return "请先在音频提示工作区保存或放弃这条录音草稿"
    if (next != null && !next.singleFunction()) return "每个标签只能选一种功能"
    val lanes = ctrl.cueLanes.editCue(row, next, ctrl.trackFile?.name.orEmpty())
        ?: return "音轨标签已变化，请重新打开"
    return if (Session.setLanes(lanes)) null else "未保存，请检查提示数量和语音容量"
}

/** 在房间直接编辑两种标签，只有主动录音或试听才进入本机工作区。 */
@Composable
internal fun RoomLabelEditor(ctrl: RoomController, state: SessionState, grid: Grid, request: LabelRequest,
                             close: () -> Unit, record: (CueRow) -> Unit) {
    val context = LocalContext.current
    val draft = request.draft
    val row = request.row
    val file = remember { ctrl.trackFile }
    val target = remember { ctrl.cueSong }
    val songId = remember { state.bookmarks.songId }
    val host = state.role == Role.HOST
    fun report(error: String): Boolean {
        Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
        return false
    }
    if (row == null && !host) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val end = maxOf(state.roomEndUs, ctrl.trackTiming.endUs(ctrl.trackDurationUs))
    BookmarkEditor(request, grid, state.roomEndUs, source = row?.cue, allowSong = host,
        trackEndUs = end, trackName = row?.lane?.name ?: ctrl.fileName.ifBlank { "本机提示轨" },
        save = save@{ change ->
            if (Session.controller.value !== ctrl || ctrl.loading || Session.state.value.bookmarks.songId != songId ||
                ctrl.trackFile != file || target != ctrl.cueSong) return@save report("曲目或分轨已变化，请重新打开")
            val local = change.cue
            val moving = !draft.creating && (row != null) != (local != null)
            if (ctrl.draftConflict(row, change.openRecorder)) {
                return@save report("请先在音频提示工作区保存或放弃录音草稿")
            }
            val before = ctrl.cueLanes
            val error = when {
                moving -> Session.moveLabel(draft, row, change.mark.takeIf { local == null }, local)
                local != null -> changeLocalLabel(ctrl, row, local)
                else -> Session.saveLabel(draft, change.mark)
            }
            if (error != null) return@save report(error)
            if (local != null && change.openRecorder) {
                val destination = row?.lane?.id ?: before.firstOrNull { it.enabled && it.media == file?.name.orEmpty() }?.id
                val lane = ctrl.cueLanes.find { it.id == destination } ?: ctrl.cueLanes.lastOrNull()
                val saved = if (row != null) lane?.cues?.find { it.mark.id == local.mark.id } else lane?.cues?.lastOrNull()
                if (lane != null && saved != null) record(CueRow(lane, saved))
            }
            true
        }, onDismiss = close)
}
