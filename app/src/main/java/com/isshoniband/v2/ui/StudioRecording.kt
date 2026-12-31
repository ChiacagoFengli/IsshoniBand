package com.isshoniband.v2.ui

import android.Manifest
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.ui.platform.LocalDensity
import android.content.pm.PackageManager
import android.net.Uri
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.semantics.Role as ControlRole
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.audio.decodeVoice
import com.isshoniband.v2.rehearsal.CueEdit
import com.isshoniband.v2.rehearsal.CueStudio
import com.isshoniband.v2.sync.*
import kotlinx.coroutines.*
import java.io.File

private suspend fun readVoice(context: Context, uri: Uri) = withContext(Dispatchers.IO) {
    val temp = File.createTempFile("cue-import-", ".part", context.cacheDir)
    try {
        requireNotNull(context.contentResolver.openInputStream(uri)).use { src ->
            temp.outputStream().use { out ->
                val buffer = ByteArray(32 * 1024)
                var total = 0
                while (true) {
                    ensureActive()
                    val n = src.read(buffer)
                    if (n < 0) break
                    total += n
                    require(total <= 16 * 1024 * 1024)
                    out.write(buffer, 0, n)
                }
            }
        }
        decodeVoice(temp).also { require(it.isNotEmpty()) }
    } finally { temp.delete() }
}

@Composable
private fun HoldForCue(studio: CueStudio, enabled: Boolean) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        studio.issue = if (granted) "麦克风已就绪，请按住录音" else "请在系统设置中允许使用麦克风"
    }
    val capture = studio.capture
    var elapsed by remember { mutableIntStateOf(0) }
    LaunchedEffect(capture) {
        elapsed = 0
        if (capture != null) while (isActive) {
            elapsed = ((Clock.nowUs() - studio.recordingSince) / 1_000_000).toInt().coerceIn(0, 15)
            delay(100)
        }
    }
    val canBegin by rememberUpdatedState(enabled)
    fun start(): Boolean {
        if (!canBegin) return false
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.RECORD_AUDIO)
            return false
        }
        return studio.beginRecording()
    }
    val colors = MaterialTheme.colorScheme
    val fill = when {
        capture != null -> colors.error
        enabled -> colors.primaryContainer
        else -> colors.surfaceVariant
    }
    val ink = colors.legible(if (capture != null) colors.onError else colors.onSurface, fill)
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val title = when {
        capture != null && studio.busy -> "正在处理…"
        capture != null -> "松开结束 · $elapsed 秒"
        studio.edit?.hasSound == true -> "按住重录"
        else -> "按住录音"
    }
    // 手指按住期间只换内容，不换手势节点，避免按下即因重组丢失松手事件。
    Row(Modifier.fillMaxWidth().height(maxOf(54.dp, 34.dp * scale)).clip(CircleShape).background(fill)
        .semantics(mergeDescendants = true) {
            role = ControlRole.Button
            if (!enabled && capture == null) disabled()
            onClick(if (capture != null) "结束录音" else "开始录音") {
                if (studio.capture != null) { studio.finishRecording(); true } else start()
            }
        }
        .pointerInput(studio) {
            detectTapGestures(onPress = {
                if (start()) {
                    val active = studio.capture
                    var released = false
                    try { released = tryAwaitRelease() }
                    finally {
                        if (active != null && studio.capture === active && !studio.busy)
                            studio.finishRecording(cancel = !released)
                    }
                }
            })
        }.padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        BandIcon(Symbol.Microphone, Modifier.size(21.dp), tint = ink)
        Spacer(Modifier.width(8.dp))
        Text(title, color = ink, style = MaterialTheme.typography.titleSmall, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun StudioRecording(studio: CueStudio, importAudio: () -> Unit) {
    val draft = studio.edit
    val ready = studio.available
    val auditioning = studio.auditioning
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val undo = studio.discardedDraft
    val trackName = studio.ctrl.cueLanes.find { it.id == studio.destination }?.name
        ?: studio.ctrl.fileName.ifBlank { "本机提示轨" }
    HoldForCue(studio, ready && !auditioning)
    // 始终为标签信息和操作各留一行。切换选中、录音、试听和撤销状态不会撑高播放器。
    Row(Modifier.fillMaxWidth().height(maxOf(58.dp, 48.dp * scale)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val cue = draft?.cue
        val name = when {
            undo != null -> if (undo.original != null) "已恢复原标签" else "已放弃草稿"
            cue == null -> trackName
            else -> (if (draft.dirty) "草稿 · " else "") +
                cue.displayTitle(draft.hasSound)
        }
        val subtitle = when {
            undo != null -> undo.cue.mark.name.ifBlank { bookmarkTime(undo.cue.anchor(studio.grid) / 1000) }
            studio.importing -> "正在导入语音…"
            cue == null -> "最长 15 秒 · 松开暂停 · 仅本机"
            else -> {
                val anchor = cue.anchor(studio.grid)
                val offset = if (cue.offsetMs == 0 || (cue.text.isBlank() && !draft.hasSound)) "" else " · " +
                    (if (cue.offsetMs > 0) "+" else "") + cue.offsetMs + " ms"
                bookmarkTime(anchor / 1000L) + offset + " · " + scoreLabel(studio.grid, anchor)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (undo != null) {
            ActionPill(studio::undoDiscard, enabled = ready) { Text("撤销") }
        } else if (draft != null) {
            IconButton(onClick = studio::openEditor, enabled = ready, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.Edit, "编辑音轨标签", Modifier.size(18.dp))
            }
            if (draft.saved) IconButton(onClick = { studio.select(null) }, enabled = ready, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.Close, "取消选择", Modifier.size(20.dp))
            }
        }
    }
    val pad = PaddingValues(horizontal = 2.dp, vertical = 0.dp)
    val height = maxOf(48.dp, 32.dp * scale)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val cell = Modifier.weight(1f).height(height)
        if (draft == null) {
            FilledTonalButton(studio::openEditor, cell, enabled = ready, border = buttonEdge(secondary = true),
                elevation = null, contentPadding = pad) { StudioActionText("新建标签") }
            ActionPill(importAudio, cell, ready, contentPadding = pad) { StudioActionText("导入语音") }
        } else {
            if (draft.hasSound) FilledTonalButton(studio::audition, cell, enabled = ready,
                border = buttonEdge(secondary = true), elevation = null, contentPadding = pad) {
                StudioActionText(if (auditioning) "停止" else "试听")
            }
            if (draft.dirty) {
                Button(onClick = { studio.save() }, modifier = cell, enabled = ready,
                    border = buttonEdge(), elevation = null, contentPadding = pad) { StudioActionText("保存") }
                ActionPill(studio::discard, cell, ready, danger = true, contentPadding = pad) { StudioActionText("放弃") }
            } else {
                ActionPill(importAudio, cell, ready, contentPadding = pad) {
                    StudioActionText(if (draft.hasSound) "导入" else "导入语音")
                }
                ActionPill({ studio.pause(); studio.wholeLabelOnly = false; studio.deleting = draft }, cell, ready, danger = true,
                    contentPadding = pad) { StudioActionText(if (draft.hasSound) "删除…" else "删除标签") }
            }
        }
    }
}

@Composable
private fun StudioActionText(label: String) {
    BoxWithConstraints(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale
        val size = minOf(15f * scale, (maxWidth.value - 2f).coerceAtLeast(1f) / label.length)
        val font = with(LocalDensity.current) { size.dp.toSp() }
        Text(label, fontSize = font, lineHeight = font * 1.35f, maxLines = 1, softWrap = false)
    }
}

/** 编辑和导入由工作区持有。滚出播放器或横竖屏切换都不会销毁正在编辑的标签。 */
@Composable
internal fun StudioLabelDialogs(studio: CueStudio, state: SessionState, leave: () -> Unit) {
    val ctx = LocalContext.current
    val undo = studio.discardedDraft
    LaunchedEffect(undo) {
        if (undo != null) {
            delay(6000)
            if (studio.discardedDraft === undo) studio.forgetDiscard()
        }
    }
    val changing = studio.changing
    if (changing != null) key(changing.cue.mark.id) {
        val isDraft = changing === studio.edit && changing.dirty
        val lane = studio.ctrl.cueLanes.find { it.id == (changing.original?.lane?.id ?: changing.destination) }
        val request = remember(changing) {
            LabelRequest(BookmarkDraft(state.bookmarks.revision, changing.cue.mark.resolve(studio.grid),
                changing.original == null), changing.original, studio.positionFirst)
        }
        BookmarkEditor(request, studio.grid, studio.end, source = changing.cue,
            allowSong = state.role == Role.HOST && changing.original != null && !isDraft,
            draftOnly = isDraft, hasVoice = changing.hasSound, inStudio = true,
            trackName = lane?.name ?: studio.ctrl.fileName.ifBlank { "本机提示轨" },
            save = { change ->
                if (change.cue == null) {
                    val error = if (!studio.compatible() || !studio.available || studio.changing !== changing)
                        "标签已变化，请重新打开"
                    else Session.moveLabel(request.draft, changing.original, change.mark, null)
                    if (error != null) Toast.makeText(ctx, error, Toast.LENGTH_SHORT).show() else {
                        studio.select(null)
                        leave()
                    }
                    error == null
                } else {
                    val ok = studio.applyLabel(changing, change.cue, change.audio, change.openRecorder)
                    if (!ok && studio.issue.isBlank()) Toast.makeText(ctx, "标签已变化，请重新打开", Toast.LENGTH_SHORT).show()
                    ok
                }
            }, onDismiss = { studio.changing = null })
    }
    studio.deleting?.let { target ->
        val label = target.cue.displayTitle() + " · " + bookmarkTime(target.cue.anchor(studio.grid) / 1000L)
        fun finish(onlyVoice: Boolean) {
            val ok = studio.edit === target && (if (onlyVoice) studio.removeVoice() else studio.deleteLabel())
            if (ok) studio.changing = null
            studio.deleting = null
            val feedback = when {
                !ok -> studio.issue.ifBlank { "标签已变化，请重新打开" }
                onlyVoice -> "已移除语音，保留音轨标签"
                else -> "已删除音轨标签"
            }
            if (ok || studio.issue.isBlank()) Toast.makeText(ctx, feedback, Toast.LENGTH_SHORT).show()
        }
        if (!target.hasSound || studio.wholeLabelOnly) {
            ConfirmDeletion("音轨标签", label, onDismiss = { studio.deleting = null }) { finish(false) }
        } else {
            AlertDialog(onDismissRequest = { studio.deleting = null },
                title = { Text("删除哪些内容？") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        SupportingText("仅移除语音会保留音轨标签的位置和名称。删除整个标签会同时删除这条语音。")
                        ActionPill({ finish(true) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("仅移除语音") }
                        ActionPill({ finish(false) }, Modifier.fillMaxWidth().heightIn(min = 48.dp), danger = true) {
                            Text("删除整个标签")
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { studio.deleting = null }, colors = textActionColors()) { Text("取消") }
                })
        }
    }
}

@Composable
internal fun rememberVoiceImport(studio: CueStudio): () -> Unit {
    val context = LocalContext.current.applicationContext
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) studio.importVoice { readVoice(context, uri) }
    }
    return { studio.pause(); picker.launch(arrayOf("audio/*")) }
}
