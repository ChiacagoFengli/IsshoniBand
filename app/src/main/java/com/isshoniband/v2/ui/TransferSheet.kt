package com.isshoniband.v2.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.isshoniband.v2.net.DiscoveredRoom
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.transfer.Mail
import com.isshoniband.v2.transfer.TransferDesk
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private fun DiscoveredRoom.shortId() = serviceId.removePrefix("isshoni-").take(4).uppercase()

@Composable
internal fun TransferSheet(desk: TransferDesk, store: PresetStore, inboxOnly: Boolean, close: () -> Unit) {
    val view by desk.state.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val app = LocalContext.current.applicationContext
    var tab by rememberSaveable { mutableIntStateOf(if (inboxOnly) 1 else 0) }
    var receiver by remember { mutableStateOf<DiscoveredRoom?>(null) }
    var picking by remember { mutableStateOf<DiscoveredRoom?>(null) }
    var choosing by remember { mutableIntStateOf(0) }
    var file by remember { mutableStateOf<Mail?>(null) }
    var deleting by remember { mutableStateOf<Mail?>(null) }
    var saving by remember { mutableStateOf<Mail?>(null) }
    var exit by remember { mutableStateOf(false) }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val peer = picking
        picking = null
        if (peer != null && uris.isNotEmpty()) desk.sendDocuments(peer, uris.distinct())
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val pending = saving
        saving = null
        if (pending != null && uri != null) desk.save(pending, uri)
    }

    DisposableEffect(lifecycle, desk, inboxOnly) {
        val observer = LifecycleEventObserver { _, event ->
            if (!inboxOnly) when (event) {
                Lifecycle.Event.ON_START -> desk.start()
                Lifecycle.Event.ON_STOP -> desk.stop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            desk.stop()
        }
    }
    LaunchedEffect(view.pending) {
        if (view.pending != null) {
            receiver = null
            file = null
            deleting = null
        }
    }
    val back = {
        if (desk.busy) exit = true else close()
    }
    SettingsSheet(if (inboxOnly) "收件箱" else "文件传输", back, preventHide = view.running) {
        if (!inboxOnly) {
            Choices(listOf("附近设备", "收件箱 · ${view.mail.size}"), tab) { tab = it }
            Spacer(Modifier.height(12.dp))
        }
        if (view.status.isNotBlank()) {
            if (view.running) {
                Panel {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(view.status, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        TextButton(colors = textActionColors(), onClick = { desk.cancel() }) { Text("取消") }
                    }
                    val fraction = view.progress
                    if (fraction == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                }
            } else Notice(view.status, view.error)
            Spacer(Modifier.height(12.dp))
        }
        if (tab == 0 && !inboxOnly) {
            Panel {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        SupportingText("本机 · ${desk.code}")
                        Text(desk.device, style = MaterialTheme.typography.titleMedium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = { desk.stop(); desk.start() }, enabled = !view.running,
                        colors = textActionColors()) { Text("刷新") }
                }
            }
            SectionLabel("选择接收设备")
            if (view.discoveryError.isNotEmpty()) Notice(view.discoveryError, error = true)
            else if (view.peers.isEmpty()) EmptyState(Symbol.Transfer, "正在寻找队友",
                "两台设备连同一 Wi-Fi，同时打开「辅助小功能 → 文件传输」。")
            else Panel {
                view.peers.forEachIndexed { index, peer ->
                    if (index > 0) PanelDivider()
                    SettingRow(peer.name, Symbol.Radio, detail = "${peer.shortId()} · ${peer.host}",
                        value = if (peer.canJoin) "发送" else "版本不兼容",
                        enabled = !view.running && peer.canJoin,
                        onClick = { receiver = peer; choosing = 0 })
                }
            }
            SupportingText("在此页可被附近设备发现。传输未加密，请仅在可信局域网使用。对方确认后才会发送。",
                Modifier.padding(vertical = 14.dp))
        } else {
            val total = view.mail.sumOf { it.file.size }
            SupportingText("${sizeText(total)} · 文件保存在应用内。重要文件请另存到手机，卸载会清空收件箱。",
                Modifier.padding(bottom = 12.dp))
            if (view.mail.isEmpty()) EmptyState(Symbol.Transfer, "还没有收到文件", "收到文件后，可在这里另存或移入曲库。")
            else Panel {
                val clock = remember { DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault()) }
                view.mail.forEachIndexed { index, item ->
                    if (index > 0) PanelDivider(16.dp)
                    SettingRow(item.file.name, detail = "${item.sender} · ${clock.format(Instant.ofEpochMilli(item.received))}",
                        value = sizeText(item.file.size), enabled = !view.running, onClick = { file = item })
                }
            }
        }
    }

    receiver?.let { peer ->
        AlertDialog(onDismissRequest = { receiver = null }, title = {
            Text("发送给 ${peer.name} · ${peer.shortId()}", maxLines = 2, overflow = TextOverflow.Ellipsis)
        }, text = {
            ScrollColumn(Modifier.heightIn(max = 360.dp), background = MaterialTheme.colorScheme.surface) {
                when (choosing) {
                    0 -> {
                        SettingRow("手机文件", Symbol.Transfer, detail = "可多选，最多 32 份", onClick = {
                            picking = peer
                            receiver = null
                            documents.launch(arrayOf("*/*"))
                        })
                        PanelDivider()
                        SettingRow("本机分轨", Symbol.Library, detail = "只发送音频或视频原件", onClick = { choosing = 1 })
                        PanelDivider()
                        SettingRow("曲目包", Symbol.Metronome, detail = "包含编排、书签和已关联的分轨", onClick = { choosing = 2 })
                    }
                    1 -> {
                        val items = remember { localTracks(app) }
                        if (items.isEmpty()) SupportingText("本机还没有分轨。")
                        items.forEach { track ->
                            SettingRow(track.name, detail = sizeText(track.length()), onClick = {
                                receiver = null
                                desk.sendTrack(peer, track)
                            })
                        }
                    }
                    else -> {
                        val songs = remember { store.tracks() }
                        if (songs.isEmpty()) SupportingText("本机还没有曲目。")
                        songs.forEach { song ->
                            SettingRow(song.name, detail = "发送整首曲目及关联分轨", onClick = {
                                receiver = null
                                desk.sendSong(peer, song.name)
                            })
                        }
                    }
                }
            }
        }, confirmButton = {
            TextButton(onClick = { if (choosing == 0) receiver = null else choosing = 0 },
                colors = textActionColors()) { Text(if (choosing == 0) "取消" else "返回") }
        })
    }

    file?.let { item ->
        AlertDialog(onDismissRequest = { file = null }, title = {
            Text(item.file.name, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }, text = {
            ScrollColumn(Modifier.heightIn(max = 300.dp), background = MaterialTheme.colorScheme.surface) {
                if (item.file.isSong || item.file.isMedia) {
                    SettingRow(if (item.file.isSong) "导入曲目" else "移入本机分轨",
                        detail = if (item.file.isSong) "导入后保留原包。" else "移入后从收件箱移除，已有相同分轨时复用。",
                        onClick = { file = null; desk.importMail(item) })
                    PanelDivider(16.dp)
                }
                SettingRow("另存到手机", onClick = { file = null; saving = item; save.launch(item.file.name) })
                PanelDivider(16.dp)
                SettingRow("从收件箱删除", onClick = { file = null; deleting = item })
            }
        }, confirmButton = { TextButton(onClick = { file = null }, colors = textActionColors()) { Text("取消") } })
    }
    deleting?.let { item ->
        ConfirmDeletion("收件", item.file.name, { deleting = null }) { deleting = null; desk.delete(item) }
    }
    view.pending?.let { request ->
        AlertDialog(onDismissRequest = { desk.respond(false) },
            title = { Text("${request.sender} 想发送文件", maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                ScrollColumn(Modifier.heightIn(max = 300.dp), background = MaterialTheme.colorScheme.surface) {
                    SupportingText("共 ${request.files.size} 份 · ${sizeText(request.bytes)} · 保存到收件箱")
                    request.files.forEach { item -> SettingRow(item.name, detail = sizeText(item.size)) }
                }
            },
            confirmButton = { Button(onClick = { tab = 1; desk.respond(true) }, border = buttonEdge(),
                elevation = null) { Text("接收") } },
            dismissButton = { TextButton(onClick = { desk.respond(false) }, colors = textActionColors()) { Text("拒绝") } })
    }
    if (exit) AlertDialog(onDismissRequest = { exit = false }, title = { Text("取消任务并返回？") },
        text = { Text("收件箱中已经传完的文件会保留。") },
        confirmButton = { TextButton(onClick = { exit = false; desk.cancel(); close() },
            colors = textActionColors()) { Text("取消并返回") } },
        dismissButton = { TextButton(onClick = { exit = false }, colors = textActionColors()) { Text("留下") } })
}
