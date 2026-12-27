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

internal data class GpDocument(
    val source: GpSource, val chart: GpChart, val course: GpCourse, val alignment: GpAlignment?
)

internal class GpDesk(context: Context, val controller: RoomController?, private val songId: String) {
    val files = GpFiles(context)
    var document by mutableStateOf<GpDocument?>(null)
        private set
    var showing by mutableStateOf<GpSource?>(null)
    var picking by mutableStateOf(false)
    var revision by mutableIntStateOf(0)
    private val scope get() = if (controller == null) "" else Session.state.value.bookmarks.presetName
    val current get() = controller == null ||
        Session.controller.value === controller && Session.state.value.bookmarks.songId == songId
    val isRoom get() = controller != null
    // This score supplies the running solo clock. Replacing it would discard its stop time.
    val lockedForPractice get() = controller != null && Session.state.value.personal &&
        !controller.loaded && document?.alignment != null && Session.plan.value.isPlaying
    fun canOpen(id: String) = !lockedForPractice || document?.source?.info?.id == id
    fun preferred() = files.last(scope)

    fun accept(source: GpSource, chart: GpChart): GpDocument {
        check(current && canOpen(source.info.id))
        val course = chart.course()
        val stored = files.accept(source)
        val existing = document?.takeIf { it.source.info.id == stored.info.id }
        // A recalled file can suggest a location. Only an alignment verified in this session starts following.
        val doc = GpDocument(stored, chart, course, existing?.alignment)
        document = doc
        revision++
        return doc
    }

    fun suggested(id: String) = files.alignment(id, scope)

    fun align(alignment: GpAlignment?) {
        val doc = document ?: return
        if (!current) return
        document = doc.copy(alignment = alignment)
        files.bind(doc.source.info.id, scope, alignment)
    }

    fun refresh(grid: Grid) {
        if (!current) return
        val doc = document
        val alignment = doc?.alignment
        val matches = alignment != null && alignment.fits(grid, doc.course)
        if (alignment != null && !matches) document = doc.copy(alignment = null)
        if (matches && scope.isNotEmpty() && files.last(scope) != doc.source.info.id)
            files.bind(doc.source.info.id, scope, alignment)
        controller?.setPracticeScoreLength(if (matches) doc.course.endUs(grid, alignment.offset) else 0L)
    }

    fun remove(item: GpFile): Boolean {
        if (!files.remove(item)) return false
        if (document?.source?.info?.id == item.id) document = null
        revision++
        return true
    }

    fun open(source: GpSource) {
        if (!current || !canOpen(source.info.id)) { source.discard(); return }
        picking = false
        showing = source
    }
}

@Composable
internal fun GpLibraryPage(enabled: Boolean) {
    val context = LocalContext.current
    val desk = remember { GpDesk(context, null, "") }
    GpLibraryList(desk, enabled, Modifier.fillMaxSize())
    GpWindows(desk, null)
}

@Composable
internal fun GpRoomButton(desk: GpDesk) {
    val name = desk.document?.source?.info?.name.orEmpty()
    Panel {
        SettingRow("打开乐谱", Symbol.Library, value = "GP", detail = name,
            enabled = desk.controller?.loading != true) {
            val source = desk.document?.source
            if (source == null) desk.picking = true else desk.open(source)
        }
    }
}

@Composable
internal fun GpWindows(desk: GpDesk, state: SessionState?) {
    val plan by Session.plan.collectAsState()
    val doc = desk.document
    if (state != null) {
        LaunchedEffect(desk, doc, plan.grid, state.bookmarks.presetName) { desk.refresh(plan.grid) }
    }
    CompositionLocalProvider(LocalHomeSide provides null) {
        val source = desk.showing
        if (source != null) key(desk, source) {
            GpReader(desk, source, state, plan, onClose = { desk.showing = null })
        }
        if (desk.picking) SheetFrame("GP 乐谱", { desk.picking = false }, closeLabel = "返回") {
            GpLibraryList(desk, !plan.isPlaying, Modifier.weight(1f).fillMaxWidth())
        }
    }
}

@Composable
private fun GpLibraryList(desk: GpDesk, enabled: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val entries = remember(desk, desk.revision) {
        val preferred = desk.preferred()
        desk.files.entries().sortedByDescending { it.id == preferred }
    }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<GpFile?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && desk.current && !busy) scope.launch {
            busy = true
            error = ""
            try {
                val source = desk.files.stage(uri)
                if (desk.isRoom && Session.plan.value.isPlaying) {
                    source.discard()
                    error = "请暂停后再导入乐谱"
                } else desk.open(source)
            } catch (e: CancellationException) { throw e }
            catch (e: IllegalArgumentException) { error = e.message.orEmpty().take(100).ifBlank { "文件格式无法识别" } }
            catch (_: Exception) { error = "文件无法读取，请检查文件、可用空间和访问权限" }
            finally { busy = false }
        }
    }
    LazyColumn(modifier, contentPadding = PaddingValues(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        item {
            Button(enabled = enabled && !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                runCatching { picker.launch(arrayOf("*/*")) }.onFailure { error = "未能打开文件选择器" }
            }) { Text(if (busy) "正在读取…" else "导入 GP 乐谱") }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error.isNotEmpty()) Notice(error, true)
            if (!enabled && desk.isRoom) SupportingText(if (desk.lockedForPractice) "请先暂停再换谱" else "暂停后可以导入和移除乐谱")
        }
        if (entries.isEmpty()) item { EmptyState(Symbol.Library, "还没有乐谱", "支持 .gp3、.gp4、.gp5、.gpx 和 .gp") }
        items(entries, key = { it.id }) { entry ->
            val duplicate = entries.count { it.name == entry.name } > 1
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        val size = "${(entry.bytes + 1023) / 1024} KB"
                        val detail = listOfNotNull(
                            if (entry.id == desk.preferred()) "上次选用" else null,
                            size, if (duplicate) entry.id.take(6) else null
                        ).joinToString(" · ")
                        SettingRow(entry.name, detail = detail, enabled = !busy && (enabled || desk.canOpen(entry.id))) {
                            try { desk.open(desk.files.open(entry)) }
                            catch (_: Exception) { error = "本机副本缺失，请重新导入" }
                        }
                    }
                    TextButton(onClick = { deleting = entry }, enabled = enabled && !busy) { Text("移除") }
                }
            }
        }
    }
    deleting?.let { item ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("移除这份乐谱？") },
            text = { Text(item.name + "\n将移除本机曲库副本及其定位。手机中的原文件会保留。") },
            confirmButton = {
                TextButton(enabled = enabled, onClick = {
                    if (desk.remove(item)) {
                        if (desk.showing?.info?.id == item.id) desk.showing = null
                    } else Toast.makeText(context, "移除失败，请重试", Toast.LENGTH_SHORT).show()
                    deleting = null
                }) { Text("移除") }
            }, dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } })
    }
}
