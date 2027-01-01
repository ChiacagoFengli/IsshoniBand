package com.isshoniband.v2.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.audio.AudioDecoder
import com.isshoniband.v2.audio.waveformCache
import com.isshoniband.v2.audio.writeHashed
import com.isshoniband.v2.audio.matching
import com.isshoniband.v2.audio.uniqueMediaFile
import kotlinx.coroutines.isActive
import kotlinx.coroutines.currentCoroutineContext
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Locale

internal fun localTracks(context: Context): List<File> =
    File(context.filesDir, "tracks").listFiles()
        ?.filter { it.isFile && !it.name.endsWith(".part") }
        ?.sortedBy { it.name.lowercase() }
        ?: emptyList()

internal fun sizeText(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
    bytes >= 1024 -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

private fun queryName(context: Context, uri: Uri): String? = try {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
} catch (_: Exception) {
    null
}

/** 文件选择器可能来自网盘。完整写入后再加入曲库，同名分轨自动编号，保留旧文件。 */
private data class ImportedTrack(val file: File, val audioOnlyFallback: Boolean)

private suspend fun importFile(
    context: Context, uri: Uri, reuse: suspend (File) -> Boolean?
): ImportedTrack? {
    val job = currentCoroutineContext()
    val displayName = queryName(context, uri)?.substringAfterLast('/')?.substringAfterLast('\\')
    val name = displayName?.takeUnless { it.isBlank() || it == "." || it == ".." || it.endsWith(".part", true) || it.any(Char::isISOControl) }
        ?: "track_${System.currentTimeMillis()}.media"
    val dir = File(context.filesDir, "tracks").apply { mkdirs() }
    val temp = File.createTempFile("import-", ".part", dir)
    try {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException()
        val hash = input.use { source -> writeHashed(temp) { target ->
            val buffer = ByteArray(128 * 1024)
            while (job.isActive) {
                val length = source.read(buffer)
                if (length < 0) break
                target.write(buffer, 0, length)
            }
        } }
        if (!job.isActive) return null
        if (temp.length() == 0L) throw IOException("文件是空的")
        val audioOnly = AudioDecoder.validate(temp)
        val previous = waveformCache(context).matching(dir, temp.length(), hash, valid = { job.isActive })
        if (previous != null) when (reuse(previous)) {
            true -> if (previous.isFile) return ImportedTrack(previous, audioOnly)
            false -> Unit
            null -> return null
        }
        if (!job.isActive) return null
        val target = uniqueMediaFile(dir, name)
        val saved = Files.move(temp.toPath(), target.toPath()).toFile()
        waveformCache(context).register(saved, hash)
        return ImportedTrack(saved, audioOnly)
    } finally {
        if (temp.exists()) temp.delete()
    }
}

internal class LibraryView(
    val desk: GpDesk,
    val list: androidx.compose.foundation.lazy.LazyListState,
    val currentTab: androidx.compose.runtime.MutableIntState,
    val gpImport: GpImportUi?
)

@Composable
internal fun rememberLibraryView(startWithFiles: Boolean, enabled: Boolean): LibraryView {
    val context = LocalContext.current.applicationContext
    val desk = remember { GpDesk(context, null, "") }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val tab = rememberSaveable {
        mutableIntStateOf(if (startWithFiles || (PresetStore(context).tracks().isEmpty() &&
            localTracks(context).isNotEmpty())) 1 else 0)
    }
    // 选文件时屏幕可能旋转。回调、读取和首屏校验跟随曲库页，独立于右栏和底部面板的切换。
    val importer = if (tab.intValue == 2) rememberGpImport(desk, enabled) else null
    return LibraryView(desk, list, tab, importer)
}

@Composable
internal fun LibraryScreen(transfer: LibraryExchange, view: LibraryView, onDismiss: () -> Unit) {
    val androidContext = LocalContext.current.applicationContext
    val store = remember { PresetStore(androidContext) }
    var tab by view.currentTab
    var confirmCancel by remember { mutableStateOf(false) }
    if (confirmCancel && transfer.busy) {
        AlertDialog(onDismissRequest = { confirmCancel = false },
            title = { Text("曲目包还在处理") },
            text = { Text("可以切换到「本机分轨」浏览，处理完成后再离开曲库。") },
            confirmButton = { TextButton(onClick = { confirmCancel = false }) { Text("继续处理") } },
            dismissButton = { TextButton(onClick = { confirmCancel = false; transfer.cancel() }) { Text("取消操作") } })
    }
    androidx.compose.runtime.LaunchedEffect(transfer.busy) { if (!transfer.busy) confirmCancel = false }
    SheetFrame("本地曲库", onDismiss = {
        if (transfer.busy) confirmCancel = true else onDismiss()
    }, closeLabel = "返回") {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.padding(vertical = 6.dp)) {
                Choices(listOf("曲目", "本机分轨", "GP 乐谱"), tab) { tab = it }
            }
            StableLoadingLine(transfer.busy)
            if (transfer.notice.isNotEmpty()) Notice(transfer.notice, error = transfer.failed)
            Box(Modifier.fillMaxWidth().weight(1f)) {
                if (tab == 0) SongShelf(store, transfer = transfer)
                else if (tab == 2) GpLibraryList(view.desk, !transfer.busy, Modifier.fillMaxSize(),
                    listState = view.list, importer = view.gpImport)
                else androidx.compose.runtime.key(transfer.revision) { TrackBrowser(readOnly = transfer.busy) }
            }
        }
    }
}

@Composable
internal fun TrackPicker(
    onPick: (File, Boolean) -> Unit, onDismiss: () -> Unit, allowPreview: Boolean, reference: Boolean = false, practice: Boolean = false,
    hideBound: Boolean = false, partOf: String? = null, onlyBound: Boolean = false,
    onMetronome: (() -> Unit)? = null,
    onPickGp: ((com.isshoniband.v2.gp.GpFile) -> Unit)? = null, startGp: Boolean = false
) {
    var gp by rememberSaveable(startGp) { mutableStateOf(startGp && onPickGp != null) }
    SheetFrame(if (onMetronome != null) "新建曲目" else if (practice) "个人练习 · 选择分轨" else if (reference) "选择参考音轨" else if (onlyBound) "选用分轨 · $partOf" else "我的分轨",
        onDismiss, closeLabel = "返回") {
        if (onMetronome != null) ActionPill(onClick = onMetronome,
            modifier = Modifier.fillMaxWidth()) { Text("只用节拍器创建") }
        if (onPickGp != null) {
            Choices(listOf("音视频", "GP 乐谱"), if (gp) 1 else 0) { gp = it == 1 }
            Spacer(Modifier.height(8.dp))
        }
        Box(Modifier.weight(1f)) {
            if (gp && onPickGp != null) {
                val context = LocalContext.current.applicationContext
                val desk = remember { GpDesk(context, null, "") }
                GpLibraryList(desk, true, Modifier.fillMaxSize(), partOf, hideBound, onPick = onPickGp)
            } else TrackBrowser(onPick, allowPreview, hideBound, partOf, onlyBound)
        }
    }
}

@Composable
private fun TrackBrowser(onPick: ((File, Boolean) -> Unit)? = null, allowPreview: Boolean = true,
    hideBound: Boolean = false, partOf: String? = null, onlyBound: Boolean = false, readOnly: Boolean = false) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { PresetStore(context) }
    var allFiles by remember { mutableStateOf(localTracks(context)) }
    var catalog by remember { mutableStateOf(store.librarySnapshot()) }
    val links = catalog.files
    fun refresh() {
        allFiles = localTracks(context)
        catalog = store.librarySnapshot()
    }
    val files = remember(allFiles, links, partOf, onlyBound, hideBound) {
        allFiles.filter {
            val here = partOf != null && links.containsPart(partOf, it.name)
            when {
                onlyBound -> here
                hideBound -> !here
                else -> true
            }
        }.sortedBy { if (partOf != null && links.containsPart(partOf, it.name)) 0 else 1 }
    }
    val attaching = partOf != null && !onlyBound && !hideBound
    val firstFree = if (attaching) files.indexOfFirst { !links.containsPart(partOf.orEmpty(), it.name) } else -1
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var associating by remember { mutableStateOf<File?>(null) }
    var linking by remember { mutableStateOf<Pair<String, TempoMismatch>?>(null) }
    var duplicate by remember { mutableStateOf<Pair<File, kotlinx.coroutines.CompletableDeferred<Boolean?>>?>(null) }
    var renaming by remember { mutableStateOf<File?>(null) }
    var pendingDelete by remember { mutableStateOf<File?>(null) }
    var ask by remember { mutableStateOf<File?>(null) }
    var preview by remember { mutableStateOf<TrackPreview?>(null) }
    var listening by remember { mutableStateOf<File?>(null) }
    var importing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importing = true
            error = ""
            scope.launch {
                try {
                    val imported = withContext(Dispatchers.IO) {
                        importFile(context, uri) { match ->
                            withContext(Dispatchers.Main) {
                                val answer = kotlinx.coroutines.CompletableDeferred<Boolean?>()
                                duplicate = match to answer
                                try { answer.await() } finally { duplicate = null }
                            }
                        }
                    } ?: return@launch
                    refresh()
                    if (imported.audioOnlyFallback) error = "本机无法显示这个视频，仍可播放音轨。"
                    if (allowPreview && SoftwarePrefs.askAfterImport) ask = imported.file
                    else onPick?.invoke(imported.file, false) ?: run { expanded = imported.file.name }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = if (e is IllegalArgumentException) e.message ?: "无法解码音轨"
                        else "导入失败，请检查文件和手机剩余空间。"
                } finally {
                    importing = false
                }
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().then(Modifier)
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val totalSize = remember(files) { files.sumOf { it.length() } }
            Column(Modifier.weight(1f)) {
                Text("${files.size} 条分轨", style = MaterialTheme.typography.titleMedium)
                if (files.isNotEmpty()) SupportingText(sizeText(totalSize))
            }
            if (!onlyBound) Button(
                elevation = null, border = buttonEdge(),
                onClick = { listening = null; importer.launch(arrayOf("audio/*", "video/mp4", "application/mp4", "application/x-flac")) }, enabled = !importing && !readOnly,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (importing) "导入中…" else if (onPick == null) "导入音视频" else if (attaching) "导入并加入本曲" else "导入并选用")
            }
        }
        StableLoadingLine(importing)
        ScrollList(
            Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp), outer = ScrollGutter
        ) {
            if (error.isNotEmpty()) {
                item {
                    Notice(error, error = true)
                    Spacer(Modifier.height(12.dp))
                }
            }
            if (files.isEmpty()) {
                item {
                    when {
                        onlyBound -> EmptyState(Symbol.Library, "本曲没有可选分轨", "请在本地曲库为这首曲目添加分轨。")
                        allFiles.isEmpty() -> EmptyState(Symbol.Library, "还没有文件",
                            if (onPick != null) "从手机里选一份伴奏或视频谱。" else "导入 MP3、M4A、FLAC 或带声音的 MP4，排练时就能选用。")
                        else -> EmptyState(Symbol.Library, "本曲已包含所有本机分轨", "可以导入新文件。")
                    }
                }
            }
            itemsIndexed(files, key = { _, file -> file.name }) { index, file ->
                val groupStart = index == 0 || index == firstFree
                if (attaching && groupStart) {
                    SectionLabel(if (index == firstFree) "添加到本曲并选用" else "本曲分轨")
                    if (index == firstFree) SupportingText("添加后，导出或分享整首曲目时会包含该文件。", Modifier.padding(bottom = 8.dp))
                }
                val top = if (groupStart) 20.dp else 0.dp
                val bottom = if (index == files.lastIndex || index + 1 == firstFree) 20.dp else 0.dp
                Surface(
                    shape = RoundedCornerShape(top, top, bottom, bottom),
                    color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        if (!groupStart) PanelDivider(64.dp)
                        val action = Modifier.clickable(
                            enabled = !importing && !readOnly, role = Role.Button, onClick = {
                                if (onPick == null) {
                                    listening = null
                                    expanded = if (expanded == file.name) null else file.name
                                } else onPick(file, false)
                            }
                        )
                        Row(
                            Modifier.fillMaxWidth().then(action).padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Vinyl(Modifier.size(38.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(file.name, style = MaterialTheme.typography.titleSmall,
                                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                                val owners = links.owners(file.name)
                                val detail = when (owners.size) {
                                    0 -> "独立分轨"
                                    1 -> owners.first()
                                    else -> "关联 ${owners.size} 首曲目"
                                }
                                SupportingText(sizeText(file.length()) + " · " + detail)
                                links.grids[file.name]?.let { SupportingText("${it.tempoLabel} BPM · ${it.meterLabel}") }
                            }
                            val open = expanded == file.name
                            Icon(if (onPick != null) Icons.AutoMirrored.Filled.KeyboardArrowRight
                                else if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                if (onPick != null) "选用" else if (open) "收起" else "展开操作",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (onPick == null && expanded == file.name) {
                            val enabled = !importing && !readOnly
                            PanelDivider()
                            LibraryStartButtons(part = file, enabled = enabled) { listening = null }
                            TrackActions(enabled, listening == file,
                                listen = { listening = if (listening == file) null else file },
                                locate = {
                                    listening = null
                                    preview = TrackPreview(file)
                                },
                                link = { listening = null; associating = file },
                                rename = { listening = null; renaming = file },
                                delete = { listening = null; pendingDelete = file })
                        }
                    }
                }
            }
        }
    }
    duplicate?.let { (file, answer) ->
        AlertDialog(onDismissRequest = { answer.complete(null) }, title = { Text("本机已有相同内容") },
            text = { Text("「${file.name}」与所选文件内容一致。使用已有分轨会沿用它的定位，也可以保留独立副本。") },
            confirmButton = { TextButton(onClick = { answer.complete(true) }) { Text("使用已有分轨") } },
            dismissButton = {
                TextButton(onClick = { answer.complete(null) }) { Text("取消") }
                TextButton(onClick = { answer.complete(false) }) { Text("保留独立副本") }
            })
    }
    ask?.let { file ->
        val skip = { ask = null; onPick?.invoke(file, false); Unit }
        AlertDialog(
            onDismissRequest = skip,
            title = { Text("识别这首歌的节拍吗？") },
            text = { Text("可以先听音轨和节拍器，再选这一拍对应的小节和拍数。") },
            confirmButton = {
                TextButton(onClick = {
                    ask = null
                    if (onPick == null) preview = TrackPreview(file, auto = true) else onPick(file, true)
                }, colors = textActionColors()) { Text("识别并试听") }
            },
            dismissButton = {
                TextButton(onClick = { SoftwarePrefs.ask(false); skip() }, colors = textActionColors()) { Text("跳过并不再提示") }
                TextButton(onClick = skip, colors = textActionColors()) { Text("跳过") }
            }
        )
    }
    listening?.let { file ->
        FileAudition(file) { message ->
            if (listening == file) {
                listening = null
                if (message.isNotBlank()) android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    associating?.let { file ->
        SettingsSheet("关联曲目", { associating = null }) {
            SupportingText("共用「${file.name}」，移出曲目后文件仍会保留在本机。")
            Spacer(Modifier.height(12.dp))
            if (catalog.tracks.isEmpty()) EmptyState(Symbol.Library, "还没有曲目", "先用这份分轨练习，点「存为曲目」即可创建。")
            else Panel {
                catalog.tracks.asReversed().forEachIndexed { index, song ->
                    if (index > 0) PanelDivider()
                    val bound = links.containsPart(song.name, file.name)
                    SettingRow(song.name, Symbol.Library, value = if (bound) "移出" else "添加",
                        onClick = {
                            val delta = if (!bound) store.mismatch(file, song.grid()) else null
                            if (delta != null) linking = song.name to delta
                            else catalog = store.assignPart(song.name, file.name, !bound)
                        })
                }
            }
        }
    }
    linking?.let { (name, delta) ->
        TempoDecision(delta, { linking = null }) { follow ->
            catalog = store.assignPart(name, delta.file.name, true)
            store.setSpeed(delta.file, name, follow)
            linking = null
        }
    }
    renaming?.let { file ->
        LibraryNaming("重命名分轨", file.nameWithoutExtension,
            "保留原文件格式，所有关联曲目会同步更新文件名。", { renaming = null }) { base ->
            val next = store.renameFile(file, base)
            if (next == null) "请换一个有效且不重复的文件名。"
            else {
                renaming = null
                expanded = next.name
                refresh()
                null
            }
        }
    }
    preview?.let { (file, auto) ->
        val book = remember(file) { store.previewBook(file.name) }
        val point = remember(file) { store.point(file) }
        BeatPreview(file, book.savedGrid ?: Grid(), point, book.snapshot.items, auto,
            scopeNote = store.positionNotice(file),
            onApply = { grid, location ->
                if (point != location || store.hasLegacyPoint(file)) store.setPoint(file, location)
                book.applyPreview(grid)
                refresh()
                android.widget.Toast.makeText(context, "已保存节拍和乐谱定位", android.widget.Toast.LENGTH_SHORT).show()
                preview = null
            },
            onDismiss = { preview = null })
    }
    pendingDelete?.let { file ->
        val owners = links.owners(file.name)
        AlertDialog(onDismissRequest = { pendingDelete = null }, title = { Text("删除本机分轨？") },
            text = {
                ScrollColumn {
                    Text("「${file.name}」删除后无法恢复。")
                    if (owners.isNotEmpty()) Text("以下 ${owners.size} 首曲目将失去这份分轨，编排和书签仍会保留。\n" + owners.joinToString("、"))
                }
            }, confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    scope.launch {
                        val deleted = withContext(Dispatchers.IO) { store.removeFile(file) }
                        error = if (deleted) "" else "删除失败，请稍后再试。"
                        refresh()
                        expanded = null
                    }
                }) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
            }, dismissButton = {
                TextButton(onClick = { pendingDelete = null }, colors = textActionColors()) { Text("取消") }
            })
    }
}

private data class TrackPreview(val file: File, val auto: Boolean = false)
