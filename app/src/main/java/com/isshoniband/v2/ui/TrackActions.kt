package com.isshoniband.v2.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.isshoniband.v2.prefs.LocalPrefs
import com.isshoniband.v2.sync.Grid
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun TrackActions(
    enabled: Boolean, playing: Boolean, listen: () -> Unit, locate: () -> Unit,
    link: () -> Unit, rename: () -> Unit, delete: () -> Unit
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
        TextButton(onClick = listen, enabled = enabled, colors = textActionColors(),
            modifier = Modifier.weight(1f)) { Text(if (playing) "停止试听" else "试听") }
        TextButton(onClick = locate, enabled = enabled, colors = textActionColors(),
            modifier = Modifier.weight(1f)) { Text("乐谱定位") }
    }
    PanelDivider()
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
        TextButton(onClick = link, enabled = enabled, colors = textActionColors(), modifier = Modifier.weight(1.3f)) { Text("关联曲目") }
        TextButton(onClick = rename, enabled = enabled, colors = textActionColors(), modifier = Modifier.weight(1f)) { Text("重命名") }
        TextButton(onClick = delete, enabled = enabled, modifier = Modifier.weight(.9f)) {
            Text("删除", color = MaterialTheme.colorScheme.error)
        }
    }
}

/** 试听只读媒体，沿用乐谱定位的音频输出保护。切换页面、退到后台或切换设备立即结束。 */
@Composable
internal fun FileAudition(file: File, finish: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val onFinish by rememberUpdatedState(finish)
    val audio = remember(file) { PreviewAudio(LocalPrefs(context).audioOffsetMs) }
    DisposableEffect(owner, audio) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                audio.seek(0)
                onFinish("")
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            audio.seek(0)
        }
    }
    LaunchedEffect(audio) {
        try {
            audio.hold(file) { duration ->
                audio.clicks(false)
                audio.play(previewPlan(Grid()), 0)
                launch {
                    while (true) {
                        delay(100)
                        val status = when {
                            audio.issue.value != null -> "音频输出有变化，已停止试听。"
                            audio.decodeFailed.value -> "无法试听这份分轨。"
                            duration > 0 && audio.position() >= duration -> ""
                            else -> continue
                        }
                        onFinish(status)
                        break
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            onFinish("无法试听这份分轨。")
        }
    }
}
