package com.isshoniband.v2.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.isshoniband.v2.analysis.GuitarReading
import com.isshoniband.v2.analysis.GuitarString
import com.isshoniband.v2.audio.GuitarInput
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CancellationException

@Composable
internal fun GuitarTuner(close: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var selected by rememberSaveable { mutableStateOf<GuitarString?>(null) }
    var listening by rememberSaveable { mutableStateOf(true) }
    var denied by rememberSaveable { mutableStateOf(false) }
    var permitted by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var problem by remember { mutableStateOf<String?>(null) }
    var hz by remember { mutableStateOf<Double?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        denied = !ok
        attempt++
    }

    LaunchedEffect(owner, attempt, listening) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            problem = null
            permitted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (permitted && listening) {
                try {
                    GuitarInput.frequencies(context.applicationContext).collect { hz = it }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: SecurityException) {
                    permitted = false
                    denied = true
                } catch (_: Exception) {
                    problem = "暂时无法使用麦克风。请检查系统麦克风开关，或关闭占用麦克风的应用。"
                } finally {
                    hz = null
                }
            }
        }
    }
    SettingsSheet("吉他调音", close) {
        val frequency = hz
        val target = selected ?: frequency?.let(GuitarString::nearest)
        Panel(inset = 16.dp) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("标准调弦   ·   A4 = 440 Hz", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(8.dp))
                val reading = if (target != null && frequency != null) GuitarReading(target, frequency) else null
                TuningGauge(reading, target, when {
                    !permitted -> "开启麦克风后即可调音"
                    !listening -> "已暂停"
                    problem != null -> "麦克风不可用"
                    else -> "拨响一根空弦"
                })
            }
        }
        Spacer(Modifier.height(12.dp))
        Panel(inset = 12.dp) {
            SwitchLine("自动识别琴弦", selected == null, "也可以点下方的弦，锁定目标音。") {
                selected = if (it) null else target ?: GuitarString.LOW_E
            }
            Spacer(Modifier.height(8.dp))
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (line in GuitarString.entries.chunked(3)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (string in line) {
                            val on = string == target
                            val shape = RoundedCornerShape(14.dp)
                            Surface(modifier = Modifier.weight(1f).clip(shape)
                                .selectable(selected == string, role = Role.RadioButton) { selected = string },
                                color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = if (on) inkFor(MaterialTheme.colorScheme.primary) else MaterialTheme.colorScheme.onSurfaceVariant,
                                shape = shape) {
                                Column(Modifier.padding(vertical = 7.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(string.note, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                    Text("${string.number} 弦", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        if (!permitted) {
            SupportingText("仅在此页使用麦克风，声音在手机上处理，不保存、不上传。拒绝授权不影响排练。")
            Button(onClick = { permission.launch(Manifest.permission.RECORD_AUDIO) },
                modifier = Modifier.fillMaxWidth(), border = buttonEdge(), elevation = null) { Text("允许使用麦克风") }
            if (denied) TextButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            }, colors = textActionColors()) { Text("前往系统设置开启权限") }
        } else {
            problem?.let { Notice(it, true) }
            FilledTonalButton(onClick = {
                if (problem == null) listening = !listening else attempt++
            }, modifier = Modifier.fillMaxWidth(), elevation = null, border = buttonEdge(secondary = true)) {
                Text(when {
                    problem != null -> "重试"
                    listening -> "暂停收音"
                    else -> "继续收音"
                })
            }
            SupportingText("靠近琴弦，先止住其他弦。读数稳定后微调，指针居中为准。离开此页即停止收音。")
        }
    }
}

@Composable
private fun TuningGauge(reading: GuitarReading?, target: GuitarString?, idle: String) {
    val colors = MaterialTheme.colorScheme
    val cents = reading?.cents
    val ink = colors.legible(colors.primary)
    Text(target?.let { "${it.number} 弦   ${it.note}" } ?: "—", style = MaterialTheme.typography.headlineLarge,
        color = ink, fontWeight = FontWeight.Bold)
    Text(if (target == null) "自动识别" else
        String.format(Locale.US, "目标 %.1f Hz", target.hz), style = MaterialTheme.typography.bodySmall)
    Canvas(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 8.dp, vertical = 6.dp)) {
        val mid = size.width / 2
        drawRoundRect(ink.copy(alpha = .14f), Offset(mid * .94f, 0f), androidx.compose.ui.geometry.Size(mid * .12f, size.height))
        for (i in -10..10) {
            val x = mid * (1f + i / 10f)
            val height = size.height * when {
                i == 0 -> .72f
                i % 2 == 0 -> .48f
                else -> .24f
            }
            drawLine(if (i == 0) ink else colors.outline, Offset(x, center.y - height / 2),
                Offset(x, center.y + height / 2), 1.6.dp.toPx(), StrokeCap.Round)
        }
        if (cents != null) {
            val x = mid * (1f + (cents / 50.0).coerceIn(-1.0, 1.0).toFloat())
            drawLine(ink, Offset(x, size.height * .18f), Offset(x, size.height * .88f), 3.dp.toPx(), StrokeCap.Round)
            drawCircle(ink, 5.dp.toPx(), Offset(x, size.height * .15f))
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        for (s in listOf("偏低", "准", "偏高")) Text(s, style = MaterialTheme.typography.labelMedium)
    }
    Spacer(Modifier.height(10.dp))
    Text(if (reading == null) idle else when {
        reading.tuned -> "音准合适"
        abs(reading.cents) > 150 -> "请核对琴弦和音名"
        reading.cents < 0 -> "偏低 · 稍微调高"
        else -> "偏高 · 稍微调低"
    }, color = ink, style = MaterialTheme.typography.titleMedium)
    Text(if (reading == null) "— Hz    ·    — 音分" else
        String.format(Locale.US, "%.1f Hz    ·    %+.1f 音分", reading.hz, reading.cents),
        style = MaterialTheme.typography.bodyMedium)
}
