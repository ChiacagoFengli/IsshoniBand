package com.isshoniband.v2.ui

import android.net.Uri
import android.content.Context
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import com.isshoniband.v2.gp.GpFile
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.prefs.PresetStore
import kotlinx.coroutines.*
import java.io.File

/** 协程跟随整个曲库，切换标签不会中断读写。只处理 CreateDocument 创建的目标。 */
internal class LibraryExchange(
    private val context: Context, private val store: PresetStore, private val scope: CoroutineScope
) {
    var busy by mutableStateOf(false)
        private set
    var notice by mutableStateOf("")
        private set
    var failed by mutableStateOf(false)
        private set
    var revision by mutableIntStateOf(0)
        private set
    private var job: Job? = null

    fun cancel() { job?.cancel() }

    fun run(uri: Uri, name: String? = null) {
        if (busy) return
        busy = true
        failed = false
        notice = if (name == null) "正在检查分轨…" else "正在导出《$name》…"
        job = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val dir = File(context.filesDir, "tracks")
                    val resolver = context.contentResolver
                    if (name == null) {
                        val title = checkNotNull(resolver.openInputStream(uri)).use { store.importSong(it, dir) { isActive } }
                        "已导入《$title》"
                    } else {
                        val priorBytes = runCatching {
                            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
                                if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
                            }
                        }.getOrNull()
                        check(priorBytes == null || priorBytes == 0L) { "目标已存在，请另选文件名。" }
                        try {
                            checkNotNull(resolver.openOutputStream(uri, "wt")).use {
                                store.exportSong(name, dir, it) { isActive }
                            }
                        } catch (e: Exception) {
                            val cleaned = runCatching {
                                DocumentsContract.isDocumentUri(context, uri) &&
                                    DocumentsContract.deleteDocument(resolver, uri)
                            }.getOrDefault(false)
                            if (!cleaned) throw java.io.IOException("保存位置未能清理未完成的曲目包，请检查目标文件。", e)
                            throw e
                        }
                        "已导出《$name》"
                    }
                }
                notice = result
            } catch (e: CancellationException) {
                notice = "已取消操作"
                throw e
            } catch (e: Exception) {
                failed = true
                notice = e.message?.takeIf { it.any { c -> c in '一'..'龥' } } ?:
                    if (name == null) "无法读取曲目，请检查文件是否完整、分轨能否在本机播放。" else "导出失败，请检查保存位置和剩余空间。"
            } finally {
                busy = false
                revision++
                job = null
            }
        }
    }
}

/** 选曲和曲库用同一份记录。练习时打开曲目即可，只有整理曲库时显示文件交换操作。 */
@Composable
internal fun SongShelf(
    store: PresetStore,
    choose: ((String) -> Unit)? = null,
    create: (() -> Unit)? = null,
    quick: (() -> Unit)? = null,
    transfer: LibraryExchange? = null
) {
    val busy = transfer?.busy == true
    var catalog by remember(transfer?.revision) { mutableStateOf(store.librarySnapshot()) }
    var gpRevision by remember { mutableIntStateOf(0) }
    var addingGp by remember { mutableStateOf(false) }
    var exporting by rememberSaveable { mutableStateOf("") }
    var pending by remember { mutableStateOf<String?>(null) }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var addingTo by remember { mutableStateOf<String?>(null) }
    var mismatch by remember { mutableStateOf<Pair<String, TempoMismatch>?>(null) }
    var naming by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) transfer?.run(uri)
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null && exporting.isNotEmpty()) transfer?.run(uri, exporting)
        exporting = ""
    }
    Column(Modifier.fillMaxSize()) {
        if (choose == null) {
            FilledTonalButton(elevation = null, onClick = { importer.launch(arrayOf("*/*")) }, enabled = !busy,
                modifier = Modifier.fillMaxWidth(), border = buttonEdge(secondary = true)) { Text("导入曲目包") }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(elevation = null, onClick = { create?.invoke() }, modifier = Modifier.weight(1f), border = buttonEdge(),
                    contentPadding = PaddingValues(8.dp)) { Text("新建曲目") }
                TextButton(onClick = { quick?.invoke() }, colors = textActionColors(),
                    modifier = Modifier.weight(1f), contentPadding = PaddingValues(8.dp)) { Text("先用节拍器") }
            }
        }
        ScrollColumn(Modifier.weight(1f).fillMaxWidth(), Modifier.padding(vertical = 10.dp), outer = ScrollGutter,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (catalog.tracks.isEmpty()) {
                EmptyState(Symbol.Library, "还没有曲目", if (choose == null)
                    "在练习或排练房里点「存为曲目」，也可以导入队友发来的曲目包。"
                    else "选伴奏、视频谱或 GP 谱就能开始，稍后还能添加其他分轨。")
            }
            catalog.tracks.asReversed().forEach { song ->
                key(song.name) {
                    val tracks = catalog.files.parts(song.name)
                    val scores = remember(catalog, gpRevision, song.name) { store.gp.parts(song.name) }
                    val count = tracks.size + scores.size
                    val open = expanded == song.name
                    val parts = if (count == 0) "纯节拍器" else listOfNotNull(
                        if (tracks.isNotEmpty()) "${tracks.size} 份分轨" else null,
                        if (scores.isNotEmpty()) "${scores.size} 份 GP 谱" else null
                    ).joinToString(" · ")
                    Panel {
                        SettingRow(song.name, if (count == 0) Symbol.Metronome else Symbol.Library,
                            detail = "${song.grid().tempoLabel} BPM · ${song.grid().meterLabel} · $parts · ${song.bookmarks.size} 个书签",
                            value = if (choose != null) "" else if (open) "收起" else "展开",
                            enabled = !busy,
                            onClick = when {
                                choose != null -> ({ choose(song.name) })
                                else -> ({ expanded = if (open) null else song.name })
                            })
                        if (choose == null) {
                            PanelDivider()
                            LibraryStartButtons(song = song.name, enabled = !busy)
                        }
                        if (choose == null && open) {
                            PanelDivider()
                            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                                TextButton(enabled = !busy, colors = textActionColors(), modifier = Modifier.weight(1f),
                                    onClick = { naming = song.name to true }) { Text("重命名") }
                                TextButton(enabled = !busy, colors = textActionColors(), modifier = Modifier.weight(1f),
                                    onClick = { naming = song.name to false }) { Text("另存为") }
                            }
                            PanelDivider()
                            for (track in tracks) {
                                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Text(track, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                    TextButton(enabled = !busy, colors = textActionColors(), onClick = {
                                        catalog = store.assignPart(song.name, track, false)
                                    }) { Text("移出") }
                                }
                            }
                            for (score in scores) {
                                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Text(score.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                    TextButton(enabled = !busy, colors = textActionColors(), onClick = {
                                        store.gp.detach(score.id, song.name)
                                        gpRevision++
                                    }) { Text("移出") }
                                }
                            }
                            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                                TextButton(enabled = !busy, colors = textActionColors(), modifier = Modifier.weight(1f),
                                    onClick = { addingGp = false; addingTo = song.name }) { Text("添加分轨") }
                                TextButton(enabled = !busy, colors = textActionColors(), modifier = Modifier.weight(1f),
                                    onClick = { addingGp = true; addingTo = song.name }) { Text("添加 GP 谱") }
                            }
                            if (scores.isNotEmpty()) SupportingText("GP 谱仅在本机，不随曲目包导出。", Modifier.padding(horizontal = 16.dp))
                            PanelDivider()
                            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), horizontalArrangement = Arrangement.End) {
                                TextButton(enabled = !busy, onClick = { pending = song.name }) {
                                    Text("移除", color = MaterialTheme.colorScheme.error)
                                }
                                TextButton(enabled = !busy, colors = textActionColors(), onClick = {
                                    exporting = song.name
                                    exporter.launch(song.name.replace('/', '_').replace('\\', '_') + ".isshoni.zip")
                                }) { Text("导出曲目包") }
                            }
                        }
                    }
                }
            }
        }
    }
    addingTo?.let { name ->
        TrackPicker(onPick = { file, _ ->
            val target = catalog.tracks.firstOrNull { it.name == name }
            val delta = target?.let { store.mismatch(file, it.grid()) }
            if (delta == null) catalog = store.assignPart(name, file.name, true)
            else mismatch = name to delta
            addingTo = null
        }, onDismiss = { addingTo = null }, allowPreview = false, hideBound = true, partOf = name, startGp = addingGp,
            onPickGp = { score ->
                store.gp.attach(score.id, name, select = false)
                gpRevision++
                addingTo = null
            })
    }
    mismatch?.let { (name, delta) ->
        TempoDecision(delta, { mismatch = null }) { follow ->
            catalog = store.assignPart(name, delta.file.name, true)
            store.setSpeed(delta.file, name, follow)
            mismatch = null
        }
    }
    naming?.let { (source, rename) ->
        LibraryNaming(
            title = if (rename) "重命名曲目" else "曲目另存为",
            initial = if (rename) source else catalog.unusedName(source.take(142) + "（副本）"),
            detail = if (rename) "" else "共用原文件和音视频定位。编排、书签、循环和 GP 首拍可分别调整。",
            onDismiss = { naming = null }
        ) { target ->
            when {
                catalog.tracks.any { it.name == target } -> "曲目名已存在，请换个名字。"
                !store.duplicateOrRename(source, target, rename) -> "未能保存，请检查曲目名。"
                else -> {
                    catalog = store.librarySnapshot()
                    expanded = target
                    naming = null
                    null
                }
            }
        }
    }
    pending?.let { name ->
        AlertDialog(onDismissRequest = { pending = null }, title = { Text("移除《$name》？") },
            text = { Text("编排和书签将一起移除，音视频和 GP 文件仍会留在本机。") },
            confirmButton = {
                TextButton(onClick = {
                    store.deleteTrack(name)
                    catalog = store.librarySnapshot()
                    pending = null
                }) { Text("移除", color = MaterialTheme.colorScheme.error) }
            }, dismissButton = { TextButton(onClick = { pending = null }) { Text("取消") } })
    }
}

internal data class NewSongTiming(val grid: com.isshoniband.v2.sync.Grid, val point: com.isshoniband.v2.sync.ScorePoint?)

@Composable
private fun NewSongPart(label: String, name: String?, pick: () -> Unit, remove: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = pick, colors = textActionColors(), modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 4.dp)) {
            Text((if (name == null) "选" else "换") + label)
            Spacer(Modifier.width(10.dp))
            Text(name.orEmpty(), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface)
        }
        if (name != null) IconButton(onClick = remove) {
            Icon(Icons.Filled.Close, "移除" + label, Modifier.size(18.dp))
        }
    }
}

@Composable
internal fun NewSongSheet(
    store: PresetStore, onDone: (String, File?, NewSongTiming?, GpFile?) -> Unit, onDismiss: () -> Unit
) {
    var title by rememberSaveable { mutableStateOf("") }
    var picked by rememberSaveable { mutableStateOf<File?>(null) }
    var score by remember { mutableStateOf<GpFile?>(null) }
    var draft by remember { mutableStateOf<NewSongTiming?>(null) }
    var step by remember { mutableStateOf("pick") }
    val file = picked
    when {
        step == "pick" || step == "media" || step == "gp" -> TrackPicker(onPick = { next, auto ->
            if (title.isBlank() || title == picked?.nameWithoutExtension?.take(120))
                title = next.nameWithoutExtension.take(120)
            if (next != picked) draft = null
            picked = next
            step = if (auto) "locate" else "name"
        }, onDismiss = { if (step == "pick") onDismiss() else step = "name" }, allowPreview = true,
            onMetronome = if (step == "pick") ({
                picked = null
                score = null
                draft = null
                step = "name"
            }) else null, onPickGp = { gp ->
                if (title.isBlank() || title == score?.name?.substringBeforeLast('.')?.take(120))
                    title = gp.name.substringBeforeLast('.').take(120)
                score = gp
                step = "name"
            }, startGp = step == "gp")
        step == "locate" && file != null -> {
            val book = remember(file) { store.previewBook(file.name) }
            BeatPreview(file, book.savedGrid ?: com.isshoniband.v2.sync.Grid(), store.point(file),
                book.snapshot.items, autoStart = true, scopeNote = store.positionNotice(file),
                onApply = { grid, point ->
                    draft = NewSongTiming(grid, point)
                    step = "name"
                }, onDismiss = { step = "media" })
        }
        else -> {
            val name = store.librarySnapshot().unusedName(title)
            AlertDialog(onDismissRequest = onDismiss, title = { Text("为曲目命名") },
                text = {
                    ScrollColumn(background = MaterialTheme.colorScheme.surface) {
                        OutlinedTextField(value = title, onValueChange = { title = it.take(120) }, colors = fieldColors(),
                            label = { Text("曲名") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(12.dp))
                        NewSongPart("分轨", file?.name, { step = "media" }) { picked = null; draft = null }
                        draft?.let { SupportingText("${it.grid.tempoLabel} BPM · ${it.grid.meterLabel} · ${stamp(it.point?.fileUs ?: 0L)}") }
                        NewSongPart(" GP 谱", score?.name, { step = "gp" }) { score = null }
                        if (file == null && score == null) SupportingText("纯节拍器")
                        if (title.isNotBlank() && name != title.trim()) SupportingText("将保存为 $name")
                    }
                }, confirmButton = {
                    Button(elevation = null, onClick = { onDone(name, file, draft, score) },
                        enabled = title.isNotBlank(), border = buttonEdge()) { Text("创建并打开") }
                }, dismissButton = { TextButton(onClick = onDismiss, colors = textActionColors()) { Text("取消") } })
        }
    }
}
