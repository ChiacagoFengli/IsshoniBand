package com.isshoniband.v2.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.gp.*
import com.isshoniband.v2.sync.*
import kotlin.math.roundToInt

@Composable
internal fun GpMenus(r: GpReading, state: SessionState?, plan: RoomPlan) {
    val doc = r.doc ?: return
    val close = { r.pane = null }
    when (r.pane) {
        GpPane.Tracks -> SettingsSheet("选择声部", close, closeLabel = "返回") {
            SectionLabel(doc.source.info.name)
            Panel {
                for ((i, t) in doc.chart.tracks.withIndex()) {
                    if (i != 0) PanelDivider(16.dp)
                    val first = t.active.firstOrNull()
                    val hint = if (first == null) "空声部" else "${doc.course.title(first)}开始"
                    SettingRow("${i + 1}　${t.name}", detail = "${t.detail} · $hint",
                        selected = r.view.track == i, value = if (r.view.track == i) "已选" else "") {
                        r.options(r.view.copy(track = i))
                        close()
                        if (!r.aligned && r.follows && first != null && first > 0) {
                            r.browse()
                            r.bridge.reveal(first)
                        }
                    }
                }
            }
        }
        GpPane.Settings -> SettingsSheet("乐谱设置", close, closeLabel = "返回") {
            val track = doc.chart.tracks[r.view.track]
            Panel {
                val locked = state != null && plan.isPlaying
                SettingRow("换一份谱", detail = if (locked) "暂停后可换谱" else doc.source.info.name,
                    symbol = Symbol.Library, enabled = !locked) {
                    close()
                    r.desk.picking = true
                }
                PanelDivider()
                SettingRow("选择声部", detail = track.name, symbol = Symbol.Person) { r.pane = GpPane.Tracks }
                if (state != null && r.canNavigate) {
                    PanelDivider()
                    val point = doc.alignment
                    SettingRow("乐谱定位", Symbol.Align, value = if (r.aligned) "已对齐" else "待核对",
                        detail = if (plan.isPlaying) "暂停后可改" else if (point == null) "在谱面点选要对齐的那一拍"
                            else doc.course.point(point.visit, point.beat)?.let(doc.course::at)?.label().orEmpty(),
                        enabled = !plan.isPlaying, onClick = r::alignAt)
                }
            }
            SectionLabel("跟谱方式")
            Panel(inset = 14.dp) {
                Choices(GpLayout.entries.map { it.label }, r.view.layout.ordinal) {
                    r.options(r.view.copy(layout = GpLayout.entries[it]))
                }
            }
            SectionLabel("谱面大小")
            Panel(inset = 14.dp) {
                var scale by remember(r.view.zoom) { mutableIntStateOf(r.view.zoom) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Slider(value = scale.toFloat(), onValueChange = { scale = it.roundToInt() },
                        valueRange = 55f..180f, modifier = Modifier.weight(1f),
                        onValueChangeFinished = { r.zoom(scale) })
                    TextButton(onClick = { r.zoom(100); scale = 100 }) { Text("$scale%") }
                }
                if (track.canTab) Choices(listOf("原谱", "指板谱", "双谱"), r.view.profile) {
                    r.options(r.view.copy(profile = it))
                }
                if (track.canTab) {
                    Spacer(Modifier.height(8.dp))
                    SupportingText(track.detail)
                    SupportingText(if (track.tuning.isEmpty()) "调弦未标明，请核对原谱"
                        else "调弦（低到高）  " + track.tuning)
                }
            }
            if (r.manual.isNotEmpty()) SupportingText("手动看谱 · " + r.manual)
            if (track.active.isEmpty()) Notice("当前声部没有音符，可换一个声部。")
            if (r.canNavigate) {
                SectionLabel("演奏顺序 · ${doc.course.order.size} 小节")
                Panel(inset = 14.dp) {
                    Text(orderText(doc.course), style = MaterialTheme.typography.bodyMedium)
                    SupportingText("原谱 " + r.gridForScore().gpSummary())
                }
            }
        }
        GpPane.Align, GpPane.Locate -> GpLocation(r, doc, state, plan, close)
        null -> Unit
    }
}

private fun orderText(course: GpCourse): String {
    val runs = mutableListOf<String>()
    var start = course.order.first()
    var end = start
    fun append() {
        runs.add(if (start == end) course.number(start) else "${course.number(start)} 至 ${course.number(end)}")
    }
    for (i in 1 until course.order.size) {
        val n = course.order[i]
        if (n != end + 1 || course.number(end) == "弱起" || course.number(n) == "弱起") {
            append()
            if (runs.size >= 24) return runs.joinToString(" → ") + " …"
            start = n
        }
        end = n
    }
    append()
    return runs.joinToString(" → ")
}

@Composable
private fun GpLocation(r: GpReading, doc: GpDocument, state: SessionState?, plan: RoomPlan, close: () -> Unit) {
    val selectOnly = r.pane == GpPane.Locate
    val visits = doc.course.visits.getValue(r.pickedBar)
    val saved = doc.alignment ?: r.desk.suggested(doc.source.info.id)
    val roomIndex = saved?.let { a ->
        doc.course.point(a.visit, a.beat)?.let { (it - a.offset).roundToInt().coerceAtLeast(0) }
    } ?: 0
    val canAdopt = state?.personal == true && r.desk.controller?.loaded == false && state.practice == null
    val original = r.gridForScore()
    val continuous = doc.course.continuous
    val compatible = doc.course.accepts(plan.grid.beatsPerBar)
    val timeDiffers = original.effectiveBpm != plan.grid.effectiveBpm || !compatible
    var adopt by remember(canAdopt, timeDiffers) { mutableStateOf(canAdopt && timeDiffers) }
    val meter = if (adopt && !continuous) doc.course.meter else plan.grid.beatsPerBar
    var roomBar by remember(meter) { mutableStateOf((roomIndex / meter + 1).toString()) }
    var roomBeat by remember(meter) { mutableStateOf((roomIndex % meter + 1).toString()) }
    val enabled = !plan.isPlaying && (adopt || compatible)
    SettingsSheet(if (selectOnly) "选择遍次" else "乐谱定位", close, closeLabel = "返回") {
        SectionLabel("谱面位置")
        Panel(inset = 14.dp) {
            Text("${doc.course.title(r.pickedBar)} · 第 ${r.pickedBeat + 1} 拍", style = MaterialTheme.typography.titleLarge)
            if (visits.size > 1) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val index = visits.indexOf(r.pickedVisit)
                    TextButton(enabled = index > 0, onClick = { r.pickedVisit = visits[index - 1] }) { Text("上一遍") }
                    Text("第 ${index + 1} 遍 / ${visits.size}")
                    TextButton(enabled = index < visits.lastIndex, onClick = { r.pickedVisit = visits[index + 1] }) { Text("下一遍") }
                }
            }
            SupportingText(orderText(doc.course))
        }
        if (selectOnly) {
            Button(onClick = r::locate, modifier = Modifier.fillMaxWidth()) { Text("到这一拍") }
            return@SettingsSheet
        }
        SectionLabel("对应房间位置")
        Panel(inset = 14.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = roomBar, onValueChange = { v -> roomBar = v.filter(Char::isDigit).take(4) },
                    singleLine = true, label = { Text(if (meter == 1) "第几拍" else "小节") }, modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                if (meter > 1) OutlinedTextField(value = roomBeat, onValueChange = { v -> roomBeat = v.filter(Char::isDigit).take(2) },
                    singleLine = true, label = { Text("拍") }, modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
            Spacer(Modifier.height(10.dp))
            Text("原谱  ${original.tempoLabel} BPM · " + if (continuous) "四分音符算 1 拍" else original.meterLabel)
            Text("房间  ${plan.grid.tempoLabel} BPM · ${plan.grid.meterLabel}")
            if (canAdopt && timeDiffers) SwitchLine(if (continuous) "个人练习采用原谱速度" else "个人练习采用原谱速度和拍数", adopt) { adopt = it }
            if (!enabled) Notice("请先暂停并在编排中核对每小节拍数", true)
            else if (!adopt && timeDiffers) SupportingText("跟随房间速度，原谱和伴奏文件保持原样。")
            SupportingText("请核对前奏、反复和副歌顺序。换声部时定位不变。")
        }
        val valid = roomBar.toIntOrNull() in 1..9999 && roomBeat.toIntOrNull() in 1..meter
        Button(onClick = { r.align(roomBar.toInt(), roomBeat.toInt(), adopt) }, enabled = valid && enabled,
            modifier = Modifier.fillMaxWidth()) { Text("应用并跟拍") }
        OutlinedButton(onClick = { r.align(1, 1, adopt) }, enabled = enabled,
            modifier = Modifier.fillMaxWidth()) { Text("将选中拍设为首拍") }
        if (doc.alignment != null) TextButton(enabled = !plan.isPlaying, onClick = {
            r.desk.align(null)
            r.resetSync()
            close()
        }) { Text("取消定位，仅看谱") }
    }
}
