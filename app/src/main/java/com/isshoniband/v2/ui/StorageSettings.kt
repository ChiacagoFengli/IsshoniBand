package com.isshoniband.v2.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.audio.MediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun StorageSettings(onTracks: () -> Unit, onInbox: () -> Unit, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val storage = remember { MediaStorage(app) }
    var used by remember { mutableStateOf<MediaStorage.Usage?>(null) }
    var action by remember { mutableIntStateOf(0) }
    var mailBytes by remember { mutableLongStateOf(0L) }
    val scores = remember(app) { com.isshoniband.v2.gp.GpFiles(app).entries() }
    val scoreBytes = scores.sumOf { it.bytes }
    var notice by remember { mutableStateOf("") }
    LaunchedEffect(action) {
        val op = action
        val (next, failed, received) = withContext(Dispatchers.IO) {
            val count = when (op) {
                1 -> storage.clearWaves()
                2 -> storage.clearTemp()
                else -> 0
            }
            Triple(storage.usage(), count, com.isshoniband.v2.transfer.fileInbox(app).list().sumOf { it.file.size })
        }
        mailBytes = received
        used = next
        if (op != 0) {
            notice = if (failed == 0) "已清理" else "有 $failed 个文件暂时无法清理"
            action = 0
        }
    }
    SettingsSheet("存储管理", onDismiss, closeLabel = "返回") {
        val u = used
        Text(u?.let { "共占用 " + sizeText(it.total + mailBytes + scoreBytes) } ?: "正在统计…", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))
        Panel {
            SettingRow("本机分轨", detail = "${u?.count ?: 0} 份音视频 · 管理文件",
                value = u?.let { sizeText(it.media) }.orEmpty(), onClick = onTracks)
            PanelDivider(16.dp)
            SettingRow("收件箱", value = sizeText(mailBytes), onClick = onInbox)
            PanelDivider(16.dp)
            if (scores.isNotEmpty()) {
                SettingRow("GP 乐谱", detail = "在本地曲库的 GP 乐谱中管理", value = sizeText(scoreBytes))
                PanelDivider(16.dp)
            }
            SettingRow("波形缓存", detail = "清理后下次定位时重新绘制。",
                value = "清理 " + sizeText(u?.waves ?: 0L), enabled = action == 0 && (u?.waves ?: 0) > 0,
                onClick = { action = 1 })
            PanelDivider(16.dp)
            SettingRow("临时文件", detail = "已中断的导入和接收任务。",
                value = "清理 " + sizeText(u?.temp ?: 0L), enabled = action == 0 && (u?.temp ?: 0) > 0,
                onClick = { action = 2 })
        }
        if (notice.isNotEmpty()) SupportingText(notice, Modifier.padding(top = 12.dp))
    }
}
