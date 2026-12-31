package com.isshoniband.v2.ui
import com.isshoniband.v2.sync.arrangementLabel

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role as ControlRole
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.net.ReceiveAs
import com.isshoniband.v2.net.ShareListing
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.sync.*
import java.io.File

@Composable
internal fun RoomShareSheet(st: SessionState, store: PresetStore, grid: Grid, dismiss: () -> Unit) {
    val exchange = Session.exchange ?: return
    val mine = st.selfId
    val remote = st.shares.filter { it.owner != mine }
    val host = st.role == Role.HOST
    val title = st.bookmarks.presetName
    val busy = st.transferring
    var page by remember(st.bookmarks.songId) { mutableIntStateOf(if (remote.isEmpty()) 1 else 0) }
    val context = LocalContext.current
    val files = remember(busy, st.bookmarks.songId) { localTracks(context) }
    val parts = remember(files, title, busy) { store.librarySnapshot().files.parts(title) }
    SettingsSheet("房间共享", dismiss, closeLabel = "返回") {
        Choices(listOf("接收 · ${remote.size}", "我的共享"), page) { page = it }
        Spacer(Modifier.height(12.dp))
        if (busy) {
            Panel { SettingRow(st.exchangeStatus, value = "取消", onClick = { exchange.interrupt() }) }
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp))
        } else if (st.exchangeStatus.isNotEmpty()) Notice(st.exchangeStatus)
        SupportingText("仅在暂停时传输。开始排练会取消未完成的传输，已保存的内容会保留。", Modifier.padding(vertical = 10.dp))
        if (page == 1) {
            if (host && title.isNotEmpty()) {
                SectionLabel("共享当前曲目")
                val linked = files.filter { it.name in parts }
                PublishPanel(st, true, title, linked)
                Spacer(Modifier.height(16.dp))
            }
            SectionLabel("共享本机分轨")
            PublishPanel(st, false, "选择分轨", files)
        } else {
            if (remote.isEmpty()) EmptyState(Symbol.Radio, "还没有人共享", "任何成员都可以在「我的共享」里选择本机分轨。")
            remote.sortedByDescending { it.song }.forEach { listing ->
                key(listing.token) {
                    ReceivePanel(st, listing, grid)
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
}

@Composable
private fun PublishPanel(st: SessionState, song: Boolean, title: String, files: List<File>) {
    val own = st.shares.firstOrNull { it.owner == st.selfId && it.song == song }
    var expanded by remember(own?.token) { mutableStateOf(false) }
    var chosen by remember(title, files, own?.token) { mutableStateOf(
        own?.data?.tracks?.map { it.name }?.toSet() ?: if (song) files.map { it.name }.toSet() else emptySet()
    ) }
    val ready = !st.transferring
    val send = files.filter { it.name in chosen }
    val controller by Session.controller.collectAsState()
    val lanes = controller?.cueLanes.orEmpty()
    var selectedCues by remember(controller, st.bookmarks.songId, lanes) { mutableStateOf(emptySet<String>()) }
    val shared = lanes.filter { it.id in selectedCues && (it.media.isEmpty() || it.media in chosen) }
    Panel(inset = 14.dp) {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (own != null) {
            SupportingText("共享中 · ${own.data.tracks.size} 条分轨")
            own.data.tracks.forEach { SupportingText(it.name) }
            own.data.song.lanes.forEach { SupportingText("提示轨 · " + it.name) }
            ActionPill(onClick = { Session.exchange?.withdraw(song) }, enabled = ready,
                modifier = Modifier.fillMaxWidth(), danger = true) { Text("撤回共享") }
        } else if (files.isEmpty() && !song && lanes.isEmpty()) SupportingText("先从本地曲库导入分轨。")
        else {
            SupportingText(if (song) "包含编排、书签和循环点。取消勾选所有分轨可只发编排。"
                else "房间成员可保存所选文件及其定位，无需更换主机。")
            if (files.isNotEmpty()) {
                ActionPill(onClick = { expanded = !expanded },
                    modifier = Modifier.fillMaxWidth()) {
                    Text(if (expanded) "收起分轨" else "选择分轨 · 已选 ${send.size}/${files.size}")
                }
                if (expanded) files.forEach { file ->
                    CheckTrack(file.name, sizeText(file.length()), file.name in chosen, ready) {
                        chosen = if (it) chosen + file.name else chosen - file.name
                    }
                }
            }
            lanes.forEach { lane ->
                val available = lane.media.isEmpty() || lane.media in chosen
                CheckTrack(lane.name, if (available) "个人提示 · " + lane.cues.size + " 条" else "先选择 " + lane.media,
                    available && lane.id in selectedCues, ready && available) {
                    selectedCues = if (it) selectedCues + lane.id else selectedCues - lane.id
                }
            }
            Button(onClick = { Session.exchange?.publish(song, send, shared) }, enabled = ready && (song || send.isNotEmpty() || shared.isNotEmpty()),
                border = buttonEdge(), elevation = null, modifier = Modifier.fillMaxWidth()) {
                Text(if (song && send.isEmpty() && shared.isEmpty()) "只共享编排" else "共享给房间 · ${sizeText(send.sumOf { it.length() })}")
            }
        }
    }
}

@Composable
private fun ReceivePanel(st: SessionState, listing: ShareListing, grid: Grid) {
    val data = listing.data
    val ready = st.connected && !st.transferring
    val song = listing.song
    var expanded by remember { mutableStateOf(!song && data.tracks.size == 1) }
    var chosen by remember { mutableStateOf(data.tracks.indices.toSet()) }
    val selected = data.tracks.indices.filter { it in chosen }
    var conflict by remember(grid, selected) { mutableStateOf<Pair<TempoMismatch, ReceiveAs>?>(null) }
    fun receive(mode: ReceiveAs) {
        if (mode == ReceiveAs.USE || mode == ReceiveAs.COLLECT) {
            val item = data.tracks[selected.single()]
            val source = item.sourceCenti
            if (source != null && source != grid.tempoCenti() &&
                (item.point?.second == null || item.point.correctionError(grid) != null)) {
                conflict = TempoMismatch(File(item.name), Grid().withAutoTempo(source), grid) to mode
                return
            }
        }
        Session.exchange?.accept(listing, selected, mode)
    }
    Panel(inset = 14.dp) {
        Text(if (song) data.song.name else "${listing.author} 的分轨", style = MaterialTheme.typography.titleMedium)
        SupportingText(if (song) "主机 · ${data.song.grid().arrangementLabel} · ${data.song.bookmarks.size} 个书签" else
            (if (listing.owner == "host") "主机" else "成员") + " · ${data.tracks.size} 条分轨")
        if (data.tracks.isNotEmpty() && (song || data.tracks.size > 1)) ActionPill(
            onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()
        ) { Text(if (expanded) "收起分轨" else "选择分轨 · 已选 ${selected.size}/${data.tracks.size}") }
        if (expanded) data.tracks.forEachIndexed { i, track ->
            val source = track.sourceGrid(data.song.beatsPerBar)
            val beatInfo = source?.let { " · ${it.tempoLabel} BPM · ${it.meterLabel}" }.orEmpty()
            CheckTrack(track.name, sizeText(track.bytes) + beatInfo + if (track.point != null) " · 已定位" else "",
                i in chosen, ready) { chosen = if (it) chosen + i else chosen - i }
        }
        val total = sizeText(selected.sumOf { data.tracks[it].bytes })
        val cues = listing.subset(selected).song.lanes
        cues.forEach { SupportingText("随附提示轨 · " + it.name + " · " + it.cues.size + " 条") }
        if (song || cues.isNotEmpty()) {
            Button(onClick = { receive(ReceiveAs.SONG) }, enabled = ready, elevation = null, border = buttonEdge(),
                modifier = Modifier.fillMaxWidth()) { Text(if (!song) "连同提示另存为曲目" else if (selected.isEmpty() && cues.isEmpty()) "只保存编排" else "保存曲目 · $total") }
            SupportingText("存入本地曲库，保留当前正在使用的分轨。")
        }
        if (data.tracks.isNotEmpty()) {
            FilledTonalButton(onClick = { receive(ReceiveAs.SAVE) }, enabled = ready && selected.isNotEmpty(),
                elevation = null, border = buttonEdge(secondary = true), modifier = Modifier.fillMaxWidth()) {
                Text(if (song || cues.isNotEmpty()) "只保存所选媒体" else "保存到本机 · $total")
            }
            if (selected.size == 1) {
                ActionPill(onClick = { receive(ReceiveAs.USE) }, enabled = ready,
                    modifier = Modifier.fillMaxWidth()) { Text(if (cues.isEmpty()) "接收并选用" else "仅接收并选用媒体") }
                if (st.role == Role.HOST && st.bookmarks.presetName.isNotBlank()) {
                    ActionPill(onClick = { receive(ReceiveAs.COLLECT) }, enabled = ready, modifier = Modifier.fillMaxWidth()) { Text(if (cues.isEmpty()) "收录到当前曲目" else "仅将媒体收录到当前曲目") }
                }
            } else if (selected.size > 1) SupportingText("只勾选一条分轨即可接收并选用。")
        }
    }
    conflict?.let { (delta, mode) ->
        TempoDecision(delta, { conflict = null }) {
            conflict = null
            Session.exchange?.accept(listing, selected, mode, it)
        }
    }
}

@Composable
private fun CheckTrack(name: String, detail: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled, role = ControlRole.Checkbox, onValueChange = change)
        .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            SupportingText(detail)
        }
    }
}
