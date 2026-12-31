package com.isshoniband.v2.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.sync.*
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class TempoMismatch(val file: File, val source: Grid, val target: Grid) {
    val ratio get() = tempoRatio(target, source.tempoCenti())
    val late get() = target.effectiveBpm > source.effectiveBpm
    val driftMs get() = (abs(target.effectiveBpm / source.effectiveBpm - 1.0) * 60_000).roundToInt()
}

internal fun PresetStore.mismatch(file: File, target: Grid, song: String = ""): TempoMismatch? {
    if (target.variableTempo) return null
    val source = sourceGrid(file) ?: return null
    if (source.tempoCenti() == target.tempoCenti()) return null
    val point = point(file, song)
    if (point?.second != null && point.correctionError(target) == null) return null
    return TempoMismatch(file, source, target)
}

@Composable
internal fun TempoDecision(delta: TempoMismatch, cancel: () -> Unit, choose: (Boolean) -> Unit) {
    AlertDialog(onDismissRequest = cancel, title = { Text("分轨速度与曲目不同") },
        text = {
            ScrollColumn(background = MaterialTheme.colorScheme.surface) {
                Text(delta.file.name)
                Spacer(Modifier.height(10.dp))
                Text("分轨 ${delta.source.tempoLabel} BPM · 曲目 ${delta.target.tempoLabel} BPM")
                Text("按原速播放，每分钟约${if (delta.late) "慢" else "快"} ${delta.driftMs} 毫秒。")
                Spacer(Modifier.height(12.dp))
                val ratio = delta.ratio
                if (ratio != null) {
                    SupportingText("以标记的拍点为准，同步微调本机音视频速度。曲目 BPM 和原文件保持不变。")
                    Button(onClick = { choose(true) }, modifier = Modifier.fillMaxWidth(), border = buttonEdge(),
                        elevation = null) { Text("跟随曲目 · ${speedLabel(ratio)}") }
                } else SupportingText("速差超过 5%，请先核对分轨原始 BPM，或保持原速。")
                FilledTonalButton(onClick = { choose(false) }, modifier = Modifier.fillMaxWidth(), elevation = null,
                    border = buttonEdge(secondary = true)) { Text("保持原速") }
            }
        }, confirmButton = { TextButton(onClick = cancel) { Text("取消") } })
}

@Composable
internal fun PresetStore.positionNotice(file: File): String {
    return remember(file, this) {
        val owners = librarySnapshot().files.owners(file.name)
        if (owners.isEmpty()) "" else {
            val effect = if (hasLegacyPoint(file)) "应用后将统一旧版分别保存的定位" else "修改定位会同步到"
            effect + " · " + owners.take(3).joinToString("、") + if (owners.size > 3) " 等 ${owners.size} 首曲目" else ""
        }
    }
}
