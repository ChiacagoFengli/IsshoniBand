package com.isshoniband.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.platform.LocalDensity
import com.isshoniband.v2.rehearsal.RoomController
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.sync.BookmarkDraft
import com.isshoniband.v2.sync.CueRow
import com.isshoniband.v2.sync.SongBookmark
import com.isshoniband.v2.sync.rows
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.issue
import com.isshoniband.v2.sync.insideSong
import androidx.compose.ui.platform.LocalContext
import android.widget.Toast
import com.isshoniband.v2.sync.RoomBookmarks
import com.isshoniband.v2.sync.Session
import java.util.Locale

internal fun bookmarkTime(ms: Long): String =
    String.format(Locale.US, "%d:%02d.%03d", ms / 60_000, ms / 1000 % 60, ms % 1000)

/** 合并展示时只替换本机项的显示 ID，保存、循环选择及房间跳转仍用各自的原 ID。 */
internal class VisibleLabels(room: List<SongBookmark>, own: List<CueRow>, grid: Grid) {
    val local = mutableMapOf<String, CueRow>()
    val anchors = mutableMapOf<String, Long>()
    val all: List<SongBookmark>
    init {
        val occupied = room.mapTo(hashSetOf()) { it.id }
        val marks = own.map { row ->
            var id = "cue:" + row.key
            while (!occupied.add(id)) id = "_" + id
            local[id] = row
            anchors[id] = row.cue.anchor(grid)
            row.cue.mark.copy(id = id, name = "音轨 · " + row.title)
        }
        all = if (marks.isEmpty()) room else (room + marks).sortedBy { anchors[it.id] ?: it.exactUs(grid) }
    }
}

internal data class LabelRequest(val draft: BookmarkDraft, val row: CueRow? = null,
                                 val positionFirst: Boolean = false)

@Composable
private fun LabelTools(owner: String, title: String, time: String, enabled: Boolean,
                       edit: (Boolean) -> Unit, delete: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val what = "$owner $title $time"
    Row(verticalAlignment = Alignment.CenterVertically) {
        @Composable fun Tool(label: String, danger: Boolean = false, click: () -> Unit,
                              icon: @Composable () -> Unit) {
            val tint = if (danger) colors.error else colors.onSurface
            IconButton(onClick = click, enabled = enabled, modifier = Modifier.size(48.dp)) {
                androidx.compose.foundation.layout.Box(Modifier.size(36.dp)
                    .background(tint.copy(alpha = if (danger) .10f else .065f), CircleShape)
                    .semantics { contentDescription = label + what }, contentAlignment = Alignment.Center) {
                    icon()
                }
            }
        }
        Tool("定位", click = { edit(true) }) { Icon(Icons.Default.Place, null, Modifier.size(20.dp)) }
        Tool("编辑", click = { edit(false) }) { Icon(Icons.Default.Edit, null, Modifier.size(19.dp)) }
        Tool("删除", true, delete) {
            Icon(Icons.Outlined.Delete, null, Modifier.size(20.dp),
                tint = colors.error.copy(alpha = if (enabled) 1f else .38f))
        }
    }
}

/** 时间和归属共用一个居中列。窄屏下把拍位和编排放到同一条信息行，三个操作始终对齐。 */
@Composable
private fun LabelRow(time: String, title: String, detail: String, owner: String, personal: Boolean,
                     action: Modifier, edit: ((Boolean) -> Unit)?, delete: () -> Unit,
                     enabled: Boolean = true, badge: String? = null, extra: String? = null,
                     warning: String? = null, selected: Boolean = false, voice: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val width = remember(measurer, type.labelMedium, density) {
        with(density) { measurer.measure("888:88.888", type.labelMedium).size.width.toDp() + 10.dp }
    }
    val fill = when {
        personal && voice -> colors.secondaryContainer
        personal -> colors.secondary.copy(alpha = .16f).compositeOver(colors.surface)
        edit != null -> colors.primaryContainer
        else -> colors.surfaceVariant
    }
    val ink = inkFor(fill)
    val summary = listOfNotNull(detail, extra?.takeIf { it.isNotBlank() }).joinToString(" · ")
    val clock: @Composable () -> Unit = {
        Column(Modifier.width(width), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(time, style = type.labelMedium, color = ink, textAlign = TextAlign.Center,
                maxLines = 1, softWrap = false, modifier = Modifier.fillMaxWidth().background(fill, CircleShape)
                    .colorEdge(fill, CircleShape).padding(vertical = 3.dp))
            Spacer(Modifier.height(2.dp))
            Text(owner, style = type.labelSmall, color = colors.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
    val heading: @Composable (Modifier) -> Unit = { mod ->
        Row(mod, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            if (badge != null) Text(badge, style = type.labelMedium, color = colors.onPrimary,
                modifier = Modifier.background(colors.primary, CircleShape).padding(horizontal = 5.dp, vertical = 1.dp))
            if (voice) BandIcon(Symbol.Microphone, Modifier.size(15.dp), tint = colors.onSurfaceVariant)
            Text(title, modifier = Modifier.weight(1f), style = type.bodyMedium, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
    val tools: @Composable () -> Unit = {
        if (edit != null) LabelTools(owner, title, time, enabled, edit, delete)
    }
    val notes: @Composable (String) -> Unit = { label ->
        Text(label, style = type.bodySmall, color = colors.onSurfaceVariant, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
    BoxWithConstraints(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
        .then(if (selected) Modifier.background(colors.secondaryContainer.copy(alpha = .13f)) else Modifier)) {
        val scale = density.fontScale.coerceAtLeast(1f)
        val space = maxWidth - width - 8.dp - if (edit != null) 144.dp else 0.dp
        val wide = space >= 122.dp * scale
        val tight = space < 67.dp * scale
        Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).then(action).heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    clock()
                    Column(Modifier.weight(1f)) {
                        heading(Modifier.fillMaxWidth())
                        if (wide || tight) {
                            notes(detail)
                            if (!extra.isNullOrBlank()) notes(extra)
                        }
                    }
                }
                if (!tight) tools()
            }
            if (tight) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { tools() }
            } else if (!wide) {
                Text(summary, style = type.bodySmall, color = colors.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (warning != null) Text(warning, color = colors.error, style = type.bodySmall)
        }
    }
}

@Composable
internal fun LocalLabelRow(row: CueRow, grid: Grid, enabled: Boolean, selected: Boolean = false,
                           edit: (Boolean) -> Unit, delete: () -> Unit, select: () -> Unit) {
    val cue = row.cue
    val anchor = cue.anchor(grid)
    val time = bookmarkTime(anchor / 1000L)
    val voice = cue.audio.isNotEmpty()
    val title = cue.mark.name.ifBlank { cue.text.ifBlank { if (voice) "音频标记" else "普通标签" } }
    val detail = when {
        cue.time(grid) == null -> "定位无效"
        !row.lane.enabled -> "已关闭"
        else -> scoreLabel(grid, anchor)
    }
    val extra = if (cue.text.isNotBlank()) "显示 " + cue.captionLength + if (cue.captionBeats) " 拍" else " 秒" else null
    LabelRow(time, title, detail, "音轨标签", true,
        Modifier.clip(MaterialTheme.shapes.small).clickable(enabled = enabled, role = Role.Button,
            onClickLabel = "定位到本机音轨标签", onClick = select),
        edit, delete, enabled, selected = selected, voice = voice, extra = extra)
}

@Composable
internal fun BookmarkSection(
    book: RoomBookmarks,
    host: Boolean,
    file: String,
    grid: Grid,
    solo: Boolean,
    picker: PracticePicker,
    endUs: Long,
    edit: (LabelRequest) -> Unit,
    local: LocalScoreBookmarks? = null,
    cueController: RoomController? = null,
    onWorkspace: ((CueRow?, Boolean) -> Unit)? = null
) {
    val lanes = if (local == null && onWorkspace != null) cueController?.cueLanes.orEmpty() else emptyList()
    val labels = remember(book.items, lanes, grid) { VisibleLabels(book.items, lanes.rows(grid), grid) }
    val count = labels.all.size
    if (!host && count == 0 && endUs <= 0) return
    var timeline by remember(book.songId) { mutableStateOf(false) }
    val problems = remember(book.items, grid) { book.items.mapNotNull { m -> m.issue(grid)?.let { m to it } } }
    var showProblems by remember(book.songId) { mutableStateOf(false) }
    var expanded by remember(file, book.presetName) { mutableStateOf(true) }
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    fun feedback(message: String?) {
        if (message != null) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
    var removing by remember(book.songId, cueController?.trackFile, cueController?.cueSong) { mutableStateOf<LabelRequest?>(null) }
    removing?.let { request ->
        val mark = request.draft.mark
        val row = request.row
        val scope = if (row != null) "音轨标签" else if (local != null) local.title + "书签" else "曲目标签"
        val label = listOfNotNull((row?.title ?: mark.name).takeIf { it.isNotBlank() },
            bookmarkTime(row?.cue?.anchor(grid)?.div(1000) ?: mark.positionMs)).joinToString(" · ")
        ConfirmDeletion(scope, label, onDismiss = { removing = null }) {
            removing = null
            when {
                row != null && cueController != null -> feedback(changeLocalLabel(cueController, row, null))
                local != null -> local.finish(request.draft, null)
                host -> feedback(Session.deleteBookmark(request.draft))
            }
        }
    }
    val toggle = if (count == 0) Modifier else Modifier.clickable(
        role = Role.Button, onClickLabel = if (expanded) "收起书签" else "展开书签"
    ) { expanded = !expanded }
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            Modifier.weight(1f).then(toggle).heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val title = if (local != null) local.title + "书签" else "标签"
            Text(if (count == 0) title else "$title · $count", style = MaterialTheme.typography.titleSmall)
            if (count > 0) {
                Icon(
                    Icons.Default.KeyboardArrowDown, null, Modifier.size(20.dp).rotate(if (expanded) 180f else 0f),
                    tint = colors.onSurfaceVariant
                )
            }
            if (book.presetName.isNotBlank()) {
                Text(
                    book.presetName, modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (local == null && (count > 0 || endUs > 0)) {
            ActionPill({ timeline = !timeline; expanded = true }) { Text(if (timeline) "列表" else "时间轴") }
        }
    }
    if (host) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val slot = (maxWidth - 6.dp) / 2
            val style = labelButtonStyle(slot.value, LocalDensity.current.fontScale)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.FilledTonalButton(
                    onClick = { edit(LabelRequest(local?.newLabel() ?: Session.newLabel())) },
                    enabled = book.items.size < com.isshoniband.v2.sync.BookmarkCountLimit,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    border = buttonEdge(secondary = true), elevation = null,
                    contentPadding = PaddingValues(horizontal = 2.dp)
                ) { LabelButtonText("新建标签", style) }
                Button(modifier = Modifier.weight(1f).heightIn(min = 48.dp), border = buttonEdge(), elevation = null,
                    contentPadding = PaddingValues(horizontal = 2.dp),
                    onClick = { feedback(if (local != null) local.add() else Session.addBookmark()) }
                ) { LabelButtonText("在此处添加", style) }
            }
        }
    }
    if (local == null && (expanded || count == 0)) {
        if (problems.isNotEmpty()) {
            val blocking = problems.count { it.first.structural }
            ActionPill({ showProblems = !showProblems }) {
                Text("$blocking 个错误 · "+(problems.size - blocking)+" 个警告  ›", color = colors.error)
            }
            if (showProblems) problems.forEach { (m, why) ->
                ActionPill({ edit(LabelRequest(BookmarkDraft(book.revision, m), positionFirst = true)) }, enabled = host) {
                    Text(m.name.ifBlank { bookmarkTime(m.positionMs) } + " · " + why)
                }
            }
        }
    }
    if (solo && book.items.isNotEmpty()) PracticeControls(picker, book) { expanded = true }
    if (!expanded) return
    if (timeline && local == null && (count > 0 || endUs > 0) && picker.picking == null) {
        LabelTimeline(labels.all, grid, endUs, edit = { mark ->
            val row = labels.local[mark.id]
            if (row != null) onWorkspace?.invoke(row, false) else if (host) edit(LabelRequest(BookmarkDraft(book.revision, mark)))
        }, cueAnchors = labels.anchors, canEdit = { host || it.id in labels.local })
        return
    }
    val display = if (solo && picker.picking != null) book.items else labels.all
    display.forEach { mark ->
        key(mark.id) {
            val personal = labels.local[mark.id]
            if (personal != null) {
                val request = LabelRequest(BookmarkDraft(book.revision, personal.cue.mark.resolve(grid)), personal)
                LocalLabelRow(personal, grid, cueController?.loading == false,
                    edit = { edit(request.copy(positionFirst = it)) }, delete = { removing = request }) {
                    onWorkspace?.invoke(personal, false)
                }
            } else {
                val fileUs = local?.target(mark)
                val time = if (fileUs != null && fileUs < 0L) "片头前" else bookmarkTime(mark.positionMs)
                val badge = when (mark.id) {
                    picker.a -> "A"
                    picker.b -> "B"
                    else -> null
                }
                val selecting = solo && picker.picking != null
                val problem = mark.issue(grid)
                val jump = if (!host || problem != null) Modifier else Modifier
                    .clip(MaterialTheme.shapes.small)
                    .clickable(role = Role.Button, onClickLabel = if (selecting) "选为 ${picker.picking}" else "暂停并跳到 $time") {
                        when {
                            selecting -> picker.pick(mark.id, book, grid, endUs)
                            local != null -> feedback(local.jump(mark))
                            else -> feedback(Session.jumpToBookmark(mark.id))
                        }
                    }
                val at = fileUs ?: mark.exactUs(grid)
                val detail = when {
                    !at.insideSong(endUs) -> "超出当前时长"
                    mark.offsetMs != 0 -> "${mark.bar} 小节 · ${mark.beat} 拍 · " +
                        (if (mark.offsetMs > 0) "+" else "") + "${mark.offsetMs} ms"
                    local != null && !mark.followsGrid -> "时间固定"
                    else -> scoreLabel(grid, at)
                }
                val request = LabelRequest(BookmarkDraft(book.revision, mark))
                val title = mark.name.ifBlank { when {
                    mark.meterChange != null -> "变拍"
                    mark.tempoChange != null -> "变速"
                    else -> "普通标签"
                } }
                LabelRow(time, title, detail, if (local == null) "曲目标签" else local.title + "书签",
                    personal = false, action = jump,
                    edit = if (host) ({ location -> edit(request.copy(positionFirst = location)) }) else null,
                    delete = { removing = request }, badge = badge,
                    extra = if (mark.structural) mark.summary() else null, warning = problem)
            }
        }
    }
}

/** 两个文字键平分标签栏的宽度。先让出加号，再按最长的五字标题适配字号。 */
internal data class LabelButtonStyle(val plus: Boolean, val size: Float)

internal fun labelButtonStyle(width: Float, scale: Float): LabelButtonStyle {
    val ideal = 14f * scale.coerceIn(.95f, 1.3f)
    val plus = width >= 5 * ideal + 25f
    return LabelButtonStyle(plus, minOf(ideal, (width - if (plus) 25f else 7f) / 5f).coerceAtLeast(1f))
}

@Composable
private fun LabelButtonText(title: String, style: LabelButtonStyle) {
    val font = with(LocalDensity.current) { style.size.dp.toSp() }
    if (style.plus) Icon(Icons.Default.Add, null, Modifier.size(17.dp))
    Text(title, maxLines = 1, softWrap = false, fontSize = font, lineHeight = font * 1.35f,
        letterSpacing = with(LocalDensity.current) { 0.dp.toSp() })
}
