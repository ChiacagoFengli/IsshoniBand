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
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.audio.AudioDecoder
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

private fun sizeText(bytes: Long): String = when {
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

private fun importFile(context: Context, uri: Uri): ImportedTrack {
    val displayName = queryName(context, uri)?.substringAfterLast('/')?.substringAfterLast('\\')
    val name = displayName?.takeUnless { it.isBlank() || it == "." || it == ".." || it.endsWith(".part") || it.any(Char::isISOControl) }
        ?: "track_${System.currentTimeMillis()}.media"
    val dir = File(context.filesDir, "tracks").apply { mkdirs() }
    val temp = File.createTempFile("import-", ".part", dir)
    try {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException()
        input.use { source -> temp.outputStream().use { output -> source.copyTo(output) } }
        if (temp.length() == 0L) throw IOException("文件是空的")
        val audioOnly = AudioDecoder.validate(temp)
        val base = File(dir, name)
        val suffix = if (base.extension.isBlank()) "" else ".${base.extension}"
        var target = base
        var index = 2
        while (target.exists()) {
            target = File(dir, "${base.nameWithoutExtension} (${index++})$suffix")
        }
        return ImportedTrack(Files.move(temp.toPath(), target.toPath()).toFile(), audioOnly)
    } finally {
        if (temp.exists()) temp.delete()
    }
}

@Composable
fun LibraryScreen() {
    NavigationScaffold(title = { Text("本地曲库") }, onBack = Session::goHome) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 760.dp).fillMaxSize().padding(horizontal = 16.dp)) {
                TrackBrowser()
            }
        }
    }
}

@Composable
internal fun TrackPicker(
    onPick: (File, Boolean) -> Unit, onDismiss: () -> Unit, allowPreview: Boolean, reference: Boolean = false
) {
    SheetFrame(if (reference) "选择参考音轨" else "选择分轨", onDismiss) { TrackBrowser(onPick, allowPreview) }
}

@Composable
private fun TrackBrowser(onPick: ((File, Boolean) -> Unit)? = null, allowPreview: Boolean = true) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { PresetStore(context) }
    var files by remember { mutableStateOf(localTracks(context)) }
    var pendingDelete by remember { mutableStateOf<File?>(null) }
    var ask by remember { mutableStateOf<File?>(null) }
    var preview by remember { mutableStateOf<Pair<File, Boolean>?>(null) }
    var importing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importing = true
            error = ""
            scope.launch {
                try {
                    val imported = withContext(Dispatchers.IO) { importFile(context, uri) }
                    files = localTracks(context)
                    if (imported.audioOnlyFallback) error = "本机无法显示这个视频，仍可播放音轨。"
                    if (allowPreview && SoftwarePrefs.askAfterImport) ask = imported.file
                    else onPick?.invoke(imported.file, false)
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
            Modifier.fillMaxWidth().then(if (onPick == null) Modifier.besideNavigationCapsule() else Modifier)
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val totalSize = remember(files) { files.sumOf { it.length() } }
            Column(Modifier.weight(1f)) {
                Text("${files.size} 条分轨", style = MaterialTheme.typography.titleMedium)
                if (files.isNotEmpty()) SupportingText(sizeText(totalSize))
            }
            Button(
                border = buttonEdge(),
                onClick = { importer.launch(arrayOf("audio/*", "video/mp4", "application/mp4", "application/x-flac")) }, enabled = !importing,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (importing) "导入中…" else if (onPick == null) "导入音视频" else "导入并选用")
            }
        }
        if (importing) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        ScrollList(
            Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp)
        ) {
            if (error.isNotEmpty()) {
                item {
                    Notice(error, error = true)
                    Spacer(Modifier.height(12.dp))
                }
            }
            if (files.isEmpty()) {
                item {
                    EmptyState(
                        Symbol.Library, "曲库还是空的",
                        if (onPick != null) "选一份手机里的分轨，就能在这个房间里用。" else "导入 MP3、M4A、FLAC 或带声音的 MP4，排练时就能选用。"
                    )
                }
            }
            itemsIndexed(files, key = { _, file -> file.name }) { index, file ->
                val top = if (index == 0) 20.dp else 0.dp
                val bottom = if (index == files.lastIndex) 20.dp else 0.dp
                Surface(
                    shape = RoundedCornerShape(top, top, bottom, bottom),
                    color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        if (index != 0) PanelDivider(64.dp)
                        val action = Modifier.clickable(
                            enabled = !importing, role = Role.Button, onClick = {
                                if (onPick == null) preview = file to false else onPick(file, false)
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
                                SupportingText(sizeText(file.length()) + if (onPick == null) "  ·  乐谱定位" else "")
                            }
                            if (onPick != null) {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                IconButton(onClick = { pendingDelete = file }, enabled = !importing) {
                                    Icon(Icons.Outlined.Delete, "删除分轨 ${file.name}", Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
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
                    if (onPick == null) preview = file to true else onPick(file, true)
                }, colors = textActionColors()) { Text("识别并试听") }
            },
            dismissButton = { TextButton(onClick = skip, colors = textActionColors()) { Text("跳过") } }
        )
    }
    preview?.let { (file, auto) ->
        val book = remember(file) { store.previewBook(file.name) }
        val point = remember(file) { store.point(file) }
        BeatPreview(file, book.savedGrid ?: Grid(), point, book.snapshot.items, auto,
            onApply = { grid, location ->
                store.setPoint(file, location)
                book.applyPreview(grid)
                android.widget.Toast.makeText(context, "已保存节拍和乐谱定位", android.widget.Toast.LENGTH_SHORT).show()
                preview = null
            },
            onDismiss = { preview = null })
    }
    pendingDelete?.let { file ->
        ConfirmDeletion("分轨", file.name, onDismiss = { pendingDelete = null }) {
            error = if (store.removeFile(file)) "" else "删除失败，请稍后再试。"
            files = localTracks(context)
            pendingDelete = null
        }
    }
}
