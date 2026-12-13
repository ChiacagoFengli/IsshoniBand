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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Delete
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
private fun importFile(context: Context, uri: Uri): File? = try {
    val displayName = queryName(context, uri)?.substringAfterLast('/')?.substringAfterLast('\\')
    val name = displayName?.takeUnless { it.isBlank() || it == "." || it == ".." || it.endsWith(".part") }
        ?: "track_${System.currentTimeMillis()}.mp3"
    val dir = File(context.filesDir, "tracks").apply { mkdirs() }
    val temp = File.createTempFile("import-", ".part", dir)
    try {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException()
        input.use { source -> temp.outputStream().use { output -> source.copyTo(output) } }
        if (temp.length() == 0L) throw IOException()
        val base = File(dir, name)
        val suffix = if (base.extension.isBlank()) "" else ".${base.extension}"
        var target = base
        var index = 2
        while (target.exists()) {
            target = File(dir, "${base.nameWithoutExtension} (${index++})$suffix")
        }
        Files.move(temp.toPath(), target.toPath()).toFile()
    } finally {
        if (temp.exists()) temp.delete()
    }
} catch (_: Exception) {
    null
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
internal fun TrackPicker(onPick: (File) -> Unit, onDismiss: () -> Unit) {
    SheetFrame("选择分轨", onDismiss) { TrackBrowser(onPick) }
}

@Composable
private fun TrackBrowser(onPick: ((File) -> Unit)? = null) {
    val context = LocalContext.current.applicationContext
    var files by remember { mutableStateOf(localTracks(context)) }
    var pendingDelete by remember { mutableStateOf<File?>(null) }
    var importing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importing = true
            error = ""
            scope.launch {
                val file = withContext(Dispatchers.IO) { importFile(context, uri) }
                importing = false
                if (file != null) {
                    files = localTracks(context)
                    onPick?.invoke(file)
                } else {
                    error = "导入失败，请检查文件是否可读和手机剩余空间。"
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
                onClick = { importer.launch(arrayOf("audio/*")) }, enabled = !importing,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (importing) "导入中…" else if (onPick == null) "导入 MP3" else "导入并选用")
            }
        }
        if (importing) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        LazyColumn(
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
                        if (onPick != null) "选一份手机里的分轨，就能在这个房间里用。" else "导入 MP3 后，就能在排练房里选用。"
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
                        val action = if (onPick == null) Modifier else Modifier.clickable(
                            enabled = !importing, role = Role.Button, onClick = { onPick(file) }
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
                                SupportingText(sizeText(file.length()))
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
    pendingDelete?.let { file ->
        ConfirmDeletion("分轨", file.name, onDismiss = { pendingDelete = null }) {
            error = if (file.delete()) "" else "删除失败，请稍后再试。"
            files = localTracks(context)
            pendingDelete = null
        }
    }
}
