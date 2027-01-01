package com.isshoniband.v2.ui

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.gp.*
import com.isshoniband.v2.rehearsal.RoomController
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.Session
import com.isshoniband.v2.sync.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun Grid.gpSummary() = tempoLabel.removeSuffix(".00") + " BPM · " + if (singleBeat) "连续拍" else "$beatsPerBar/4"

internal data class GpDocument(
    val source: GpSource, val chart: GpChart, val course: GpCourse, val alignment: GpAlignment?
)

internal class GpDesk(context: Context, val controller: RoomController?, private val songId: String) {
    private val store = com.isshoniband.v2.prefs.PresetStore(context)
    val files = store.gp
    var document by mutableStateOf<GpDocument?>(null)
        private set
    var showing by mutableStateOf<GpSource?>(null)
    var expanded by mutableStateOf<String?>(null)
    var picking by mutableStateOf(false)
    var revision by mutableIntStateOf(0)
    val scope get() = if (controller != null && Session.state.value.role == com.isshoniband.v2.sync.Role.HOST)
        Session.state.value.bookmarks.presetName else ""
    val current get() = controller == null ||
        Session.controller.value === controller && Session.state.value.bookmarks.songId == songId
    val isRoom get() = controller != null
    private val saved = controller?.gpChoice?.takeIf { it.first == songId }
    var selected by mutableStateOf(files.find(if (saved != null) saved.second else files.last(scope)))
        private set
    val lockedForPractice get() = controller != null && Session.state.value.personal &&
        !controller.loaded && selected != null && Session.plan.value.isPlaying
    fun canOpen(id: String) = !lockedForPractice || selected?.id == id

    fun choose(item: GpFile?): Boolean {
        if (!current || controller?.loading == true || isRoom && Session.plan.value.isPlaying) return false
        if (selected?.id != item?.id) {
            locateOnOpen = false
            document = null
            showing = null
            if (isRoom && Session.state.value.personal && controller?.loaded == false) Session.endLoop()
        }
        selected = item
        controller?.gpChoice = songId to item?.id
        if (item != null) files.attach(item.id, scope)
        refresh(Session.plan.value.grid)
        return true
    }

    fun saveTo(name: String, alignment: GpAlignment?) {
        val item = selected ?: return
        if (!current || name.isBlank() || scope != name) return
        files.bind(item.id, name, alignment)
    }

    fun accept(source: GpSource, chart: GpChart): GpDocument {
        check(current && canOpen(source.info.id))
        val course = chart.course()
        val stored = files.accept(source, chart)
        val id = stored.info.id
        val existing = document?.takeIf { it.source.info.id == id }
        val alignment = if (existing != null) existing.alignment else suggested(id)
        val doc = GpDocument(stored, chart, course, alignment?.takeIf { it.fits(Session.plan.value.grid, course) })
        selected = stored.info
        controller?.gpChoice = songId to id
        if (isRoom) files.attach(id, scope)
        document = doc
        revision++
        return doc
    }

    fun suggested(id: String) = if (isRoom && scope.isEmpty() && Session.isGpDraft(id))
        files.draftAlignment(id) else files.alignment(id, scope)

    fun align(alignment: GpAlignment?) {
        val doc = document ?: return
        if (!current) return
        document = doc.copy(alignment = alignment)
        val id = doc.source.info.id
        if (scope.isEmpty() && isRoom && Session.isGpDraft(id)) files.setDraftAlignment(id, alignment)
        else files.bind(id, scope, alignment)
        refresh(Session.plan.value.grid)
    }

    fun refresh(grid: Grid) {
        if (!current || controller == null) return
        val doc = document
        val item = selected
        val anchor = if (doc == null && item != null) suggested(item.id) else doc?.alignment
        val length = when {
            anchor == null || item == null || grid.effectiveBpm != anchor.tempo || grid.beatsPerBar != anchor.meter -> 0L
            doc != null && anchor.fits(grid, doc.course) -> doc.course.endUs(grid, anchor.offset)
            doc == null && item.matches(anchor) ->
                kotlin.math.ceil(grid.durationToBeat(item.beats - anchor.offset)).toLong()
            else -> 0L
        }
        controller.setPracticeScoreLength(length)
    }

    fun remove(item: GpFile): Boolean {
        if (!store.removeGp(item)) return false
        if (document?.source?.info?.id == item.id) document = null
        if (selected?.id == item.id) selected = null
        revision++
        return true
    }

    fun open(source: GpSource) {
        if (!current || !canOpen(source.info.id)) { source.discard(); return }
        picking = false
        showing = source
    }

    var locateOnOpen = false
    fun openSelected(context: Context, locate: Boolean = false) {
        locateOnOpen = locate
        val file = selected ?: return
        try { open(files.open(file)) }
        catch (_: Exception) { Toast.makeText(context, "本机副本缺失，请重新导入", Toast.LENGTH_SHORT).show() }
    }
}

internal class GpImportUi(val busy: Boolean, val message: MutableState<String>, val launch: () -> Unit)

@Composable
internal fun rememberGpImport(
    desk: GpDesk, enabled: Boolean, onPick: ((GpFile) -> Unit)? = null
): GpImportUi {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val message = remember { mutableStateOf("") }
    var error by message
    var validating by remember { mutableStateOf<GpSource?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && enabled && !busy && validating == null) scope.launch {
            busy = true
            error = ""
            try {
                validating = desk.files.stage(uri)
            } catch (e: CancellationException) { throw e }
            catch (e: IllegalArgumentException) { error = e.message.orEmpty().take(140).ifBlank { "文件格式无法识别" } }
            catch (_: Exception) { error = "文件无法读取，请检查文件、可用空间和访问权限" }
            finally { busy = false }
        }
    }
    validating?.let { source ->
        key(source) {
            ValidateGp(desk, source, { message -> error = message; validating = null }) { item ->
                validating = null
                desk.revision++
                if (enabled && onPick != null) onPick(item) else desk.expanded = item.id
            }
        }
    }
    return GpImportUi(busy || validating != null, message) {
        runCatching { picker.launch(arrayOf("*/*")) }.onFailure { error = "未能打开文件选择器" }
    }
}

@Composable
internal fun GpLibraryList(
    desk: GpDesk, enabled: Boolean, modifier: Modifier, partOf: String? = null,
    hideBound: Boolean = false,
    listState: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState(),
    importer: GpImportUi? = null, onPick: ((GpFile) -> Unit)? = null
) {
    val context = LocalContext.current
    val action = importer ?: rememberGpImport(desk, enabled, onPick)
    val busy = action.busy
    var error by action.message
    var deleting by remember { mutableStateOf<GpFile?>(null) }
    val linked = remember(desk, desk.revision, partOf) { desk.files.parts(partOf.orEmpty()).map { it.id }.toSet() }
    val entries = remember(desk, desk.revision, linked, hideBound) {
        val preferred = desk.files.last(partOf.orEmpty())
        desk.files.entries().filterNot { hideBound && it.id in linked }
            .sortedBy { if (it.id == preferred) 0 else if (it.id in linked) 1 else 2 }
    }
    LazyColumn(modifier, state = listState, contentPadding = PaddingValues(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        item {
            Button(enabled = enabled && !busy, modifier = Modifier.fillMaxWidth(), onClick = action.launch) {
                Text(if (busy) "正在读取…" else "导入 GP 乐谱")
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error.isNotEmpty()) Notice(error, true)
        }
        if (entries.isEmpty()) item {
            EmptyState(Symbol.Library, if (hideBound && linked.isNotEmpty()) "没有其他乐谱" else "还没有乐谱",
                "支持 .gp3、.gp4、.gp5、.gpx 和 .gp")
        }
        items(entries, key = { it.id }) { entry ->
            val duplicate = entries.count { it.name == entry.name } > 1
            Panel {
                val detail = listOfNotNull(
                    if (entry.id in linked) "本曲乐谱" else null,
                    entry.grid()?.gpSummary(),
                    sizeText(entry.bytes), if (duplicate) entry.id.take(6) else null
                ).joinToString(" · ")
                SettingRow(entry.name, Symbol.Library, detail = detail, enabled = enabled && !busy,
                    value = if (onPick != null) (if (hideBound) "加入" else "选用") else if (desk.expanded == entry.id) "收起" else "展开") {
                    if (runCatching { desk.files.open(entry) }.isFailure) {
                        error = "本机副本缺失，请重新导入"
                    } else if (onPick != null) onPick(entry)
                    else desk.expanded = if (desk.expanded == entry.id) null else entry.id
                }
                if (onPick == null && desk.expanded == entry.id) {
                    PanelDivider()
                    LibraryStartButtons(score = entry, enabled = enabled && !busy)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        ActionPill(enabled = enabled && !busy, onClick = {
                            try { desk.open(desk.files.open(entry)) }
                            catch (_: Exception) { error = "本机副本缺失，请重新导入" }
                        }) { Text("看谱") }
                        ActionPill(enabled = enabled && !busy, onClick = { deleting = entry }, danger = true) {
                            Text("移除", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
    deleting?.let { item ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("移除这份乐谱？") },
            text = { Text(item.name + "\n将移除本机曲库副本及其曲目关联、定位和书签。手机中的原文件会保留。") },
            confirmButton = {
                TextButton(enabled = enabled && !busy, onClick = {
                    if (!desk.remove(item)) Toast.makeText(context, "移除失败，请重试", Toast.LENGTH_SHORT).show()
                    deleting = null
                }) { Text("移除") }
            }, dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } })
    }
}
