package com.isshoniband.v2.ui

import android.net.Uri
import android.content.Context
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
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
                    else "选一份伴奏或视频谱就能开始，稍后还能添加其他分轨。")
            }
            catalog.tracks.asReversed().forEach { song ->
                key(song.name) {
                    val tracks = catalog.files.parts(song.name)
                    val count = tracks.size
                    val open = expanded == song.name
                    val parts = if (count == 0) "纯节拍器" else "$count 份分轨"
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
                            TextButton(enabled = !busy, colors = textActionColors(), modifier = Modifier.fillMaxWidth(),
                                onClick = { addingTo = song.name }) { Text("添加分轨") }
                            if (count != 0) SupportingText("移出后文件仍保留在本机分轨中。", Modifier.padding(horizontal = 16.dp))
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
        }, onDismiss = { addingTo = null }, allowPreview = false, hideBound = true, partOf = name)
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
            detail = if (rename) "保留编排、书签和所有分轨。" else "共用分轨、乐谱定位和画面。编排、书签和循环可分别调整。",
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
            text = { Text("编排和书签将一起移除，原音视频仍会留在本机。") },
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
internal fun NewSongSheet(store: PresetStore, onDone: (String, File?, NewSongTiming?) -> Unit, onDismiss: () -> Unit) {
    var title by rememberSaveable { mutableStateOf("") }
    var picked by rememberSaveable { mutableStateOf<File?>(null) }
    var draft by remember { mutableStateOf<NewSongTiming?>(null) }
    var step by remember { mutableStateOf("pick") }
    val file = picked
    when {
        step == "pick" -> TrackPicker(onPick = { next, auto ->
            if (title.isBlank() || title == picked?.nameWithoutExtension?.take(120))
                title = next.nameWithoutExtension.take(120)
            if (next != picked) draft = null
            picked = next
            step = if (auto) "locate" else "name"
        }, onDismiss = onDismiss, allowPreview = true, onMetronome = {
            picked = null
            draft = null
            step = "name"
        })
        step == "locate" && file != null -> {
            val book = remember(file) { store.previewBook(file.name) }
            BeatPreview(file, book.savedGrid ?: com.isshoniband.v2.sync.Grid(), store.point(file),
                book.snapshot.items, autoStart = true, scopeNote = store.positionNotice(file),
                onApply = { grid, point ->
                    draft = NewSongTiming(grid, point)
                    step = "name"
                }, onDismiss = { step = "pick" })
        }
        else -> {
            val name = store.librarySnapshot().unusedName(title)
            val back = { step = "pick" }
            AlertDialog(onDismissRequest = back, title = { Text("为曲目命名") },
                text = {
                    ScrollColumn(background = MaterialTheme.colorScheme.surface) {
                        OutlinedTextField(value = title, onValueChange = { title = it.take(120) }, colors = fieldColors(),
                            label = { Text("曲名") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(12.dp))
                        SupportingText(file?.name ?: "纯节拍器")
                        draft?.let { SupportingText("${it.grid.tempoLabel} BPM · ${it.grid.meterLabel} · ${stamp(it.point?.fileUs ?: 0L)}") }
                        if (title.isNotBlank() && name != title.trim()) SupportingText("将保存为 $name")
                    }
                }, confirmButton = {
                    Button(elevation = null, onClick = { onDone(name, file, draft) },
                        enabled = title.isNotBlank(), border = buttonEdge()) { Text("创建并打开") }
                }, dismissButton = { TextButton(onClick = back) { Text("返回选分轨") } })
        }
    }
}
