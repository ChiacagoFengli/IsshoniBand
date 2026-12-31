package com.isshoniband.v2.ui
import com.isshoniband.v2.sync.arrangementLabel

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.prefs.DevicePreset
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.rehearsal.RoomController
import com.isshoniband.v2.rehearsal.CueStudio
import com.isshoniband.v2.sync.CueRow
import com.isshoniband.v2.sync.Clock
import com.isshoniband.v2.sync.Cue
import androidx.compose.runtime.key
import com.isshoniband.v2.sync.VideoMode
import com.isshoniband.v2.sync.videoFileGrid
import com.isshoniband.v2.sync.Role
import com.isshoniband.v2.sync.RoomPlan
import com.isshoniband.v2.sync.Session
import com.isshoniband.v2.sync.SessionState
import kotlinx.coroutines.delay
import java.util.Locale
import java.io.File

internal fun fmtTime(us: Double): String {
    val total = if (us < 0.0) kotlin.math.ceil(-us / 1_000_000.0).toLong() else (us / 1_000_000.0).toLong()
    return (if (us < 0.0) "−" else "") + String.format(Locale.US, "%d:%02d", total / 60, total % 60)
}

private enum class RoomPanel { SHARE, LEAVE, SONG, MIX, DEVICE, TRACK, REFERENCE, PICK_SONG, CREATE_SONG, SAVE_SONG }
private data class PreviewRequest(
    val file: File, val auto: Boolean, val returnToSong: Boolean,
    val songId: String = Session.state.value.bookmarks.songId
)

private val RoomLandscapeSidePadding = 10.dp
internal val RoomLandscapeTopPadding = 8.dp
private val RoomLandscapeBottomPadding = 8.dp
private val RoomSingleColumnWidth = 580.dp

internal fun roomUsesSplit(width: Dp, height: Dp, fontScale: Float): Boolean {
    val extraScale = (fontScale - 1f).coerceAtLeast(0f)
    return width >= 440.dp + 110.dp * extraScale && height >= 216.dp + 36.dp * extraScale
}

internal fun roomLandscapeSplit(width: Dp, height: Dp, fontScale: Float) =
    roomUsesSplit(width - RoomLandscapeSidePadding * 2,
        height - RoomLandscapeTopPadding - RoomLandscapeBottomPadding, fontScale)

internal fun roomLandscapeDeckStart(width: Dp, height: Dp, fontScale: Float): Dp {
    val deckWidth = width - RoomLandscapeSidePadding * 2
    return if (roomLandscapeSplit(width, height, fontScale)) {
        RoomLandscapeSidePadding + (deckWidth - 1260.dp).coerceAtLeast(0.dp) / 2
    } else {
        RoomLandscapeSidePadding + (deckWidth - RoomSingleColumnWidth).coerceAtLeast(0.dp) / 2
    }
}

@Composable
private fun ShareEntry(state: SessionState, enabled: Boolean, open: () -> Unit) {
    val count = state.shares.count { it.owner != state.selfId }
    SettingRow("房间共享", Symbol.Radio, value = when {
        state.transferring -> "传输中"
        count > 0 -> "$count 份可接收"
        state.shares.isNotEmpty() -> "共享中"
        else -> "曲目与分轨"
    }, enabled = enabled, onClick = open)
}

@Composable
fun RoomScreen(state: SessionState, context: Context) {
    val controller by Session.controller.collectAsState()
    val ctrl = controller ?: return
    val plan by Session.plan.collectAsState()
    val isHost = state.role == Role.HOST
    if (state.pendingReview.isNotEmpty()) TrackWarning(state.pendingReview)
    val store = remember { PresetStore(context) }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val issue by ctrl.player.outputIssue.collectAsState()
    val soundNotice: @Composable () -> Unit = {
        if (issue != null) Panel {
            SettingRow("本机音频输出失败", value = "重试", onClick = ctrl.player::retryOutput)
        }
    }
    val songId = state.bookmarks.songId
    val gpDesk = remember(ctrl, songId) { GpDesk(context, ctrl, songId) }
    val gpSelection = gpDesk.selected
    LaunchedEffect(gpDesk, gpDesk.document, gpSelection, plan.grid, state.bookmarks.presetName) {
        gpDesk.refresh(plan.grid)
    }
    var pickGp by remember(ctrl, songId) { mutableStateOf(false) }
    val roomKey = if (isHost) null else songId
    fun canPick() = Session.controller.value === ctrl && Session.canPickTrack(songId) && !ctrl.loading
    var panel by remember(ctrl, roomKey) { mutableStateOf<RoomPanel?>(null) }
    val close = { panel = null; pickGp = false }
    var bookmarkEditor by remember(ctrl, songId) { mutableStateOf<LabelRequest?>(null) }

    var match by remember(ctrl, songId, plan.grid, plan.isPlaying) { mutableStateOf<Pair<TempoMismatch, Boolean>?>(null) }
    var sourcePreview by remember(ctrl, songId, plan.isPlaying) { mutableStateOf<File?>(null) }
    var preview by remember(ctrl, roomKey) { mutableStateOf<PreviewRequest?>(null) }
    fun selectTrack(file: File, auto: Boolean, follow: Boolean? = null) {
        if (!canPick()) return
        val name = if (isHost) state.bookmarks.presetName else ""
        if (auto && (!isHost || name.isNotEmpty())) {
            close()
            sourcePreview = file
            return
        }
        val associated = name.isNotBlank() && store.librarySnapshot().files.containsPart(name, file.name)
        if (follow == null && (!isHost || name.isNotBlank()) &&
            (!associated || store.speedChoice(file, name) == null)) {
            val conflict = store.mismatch(file, plan.grid, name)
            if (conflict != null) {
                match = conflict to auto
                return
            }
        }
        close()
        ctrl.loadTrack(file, name, follow) {
            if (isHost) Session.chooseTrack(file)
            if (auto && !Session.plan.value.isPlaying) preview = PreviewRequest(file, true, false)
        }
    }
    val video = ctrl.trackFile?.takeIf { ctrl.hasVideo && !ctrl.invalidPosition }
    var showingScore by remember(ctrl, video) { mutableStateOf(ctrl.independentPlan() != null) }
    LaunchedEffect(plan.isPlaying, state.connected) {
        if ((plan.isPlaying && (panel == RoomPanel.TRACK || panel == RoomPanel.REFERENCE)) ||
            ((plan.isPlaying || !state.connected) && panel == RoomPanel.SHARE)) close()
    }

    // 面板关闭时再读一次预设，同样的参数也可能对应不同的名称。
    val selectedDevice = remember(store, panel) { store.activeDevice() }

    // 把时钟的读取留在拍点和进度条内部，避免每一帧都重组成员、设置和弹窗。
    val solo = isHost && state.members.size == 1
    val pureClick = state.bookmarks.presetName.isBlank() && !ctrl.loaded &&
        state.roomEndUs <= 0L && state.members.none { it.trackName.isNotBlank() }
    val picker = remember(ctrl, state.bookmarks.songId, solo, state.practice) { PracticePicker(state.practice) }
    LaunchedEffect(picker, state.bookmarks.revision, state.roomEndUs) {
        picker.reconcile(state.bookmarks, plan.grid, state.roomEndUs)
    }
    val seek = remember(ctrl, ctrl.trackFile, state.bookmarks.songId, plan.epoch, state.practice) { RoomScrub() }
    val position = remember(ctrl, plan) { mutableDoubleStateOf(ctrl.timelineNowUs()) }
    val displayPosition = remember(ctrl, plan) { mutableDoubleStateOf(maxOf(position.doubleValue, plan.positionUs.toDouble())) }
    LaunchedEffect(ctrl, plan) {
        if (plan.isPlaying) {
            while (true) {
                val now = com.isshoniband.v2.sync.Clock.nowUs() - ctrl.offsetUs()
                position.doubleValue = plan.timelineAtHostUs(now)
                displayPosition.doubleValue = plan.videoTimeUs(now)
                delay(33)
            }
        }
    }

    // 拍点继续读取实际时钟，进度和视频只显示可听时刻，隐藏网络准备时间。
    val songHeader: @Composable () -> Unit = {
        if (isHost) Panel {
            val editable = !plan.isPlaying && !ctrl.loading
            val named = state.bookmarks.presetName.isNotBlank()
            // 临时禁用只改变可交互状态。保留标题、说明、箭头及原占位。
            SettingRow(state.bookmarks.presetName.ifBlank { "曲目选择" }, Symbol.Library,
                value = if (named) "换曲" else "打开曲目", enabled = editable,
                onClick = { panel = RoomPanel.PICK_SONG })
            if (!named) {
                PanelDivider()
                SettingRow("存为曲目", Symbol.Library,
                    detail = when {
                        gpSelection != null && ctrl.loaded -> "包含分轨、GP 谱、编排和书签"
                        gpSelection != null -> "包含 GP 谱、编排和书签"
                        ctrl.loaded -> "包含当前分轨、编排和书签"
                        else -> "保留当前编排和书签"
                    },
                    enabled = editable, onClick = { panel = RoomPanel.SAVE_SONG })
            }
            if (!state.personal) {
                PanelDivider()
                ShareEntry(state, editable && state.connected) { panel = RoomPanel.SHARE }
            }
        } else if (!state.personal) Panel {
            ShareEntry(state, !plan.isPlaying && state.connected && !ctrl.loading) { panel = RoomPanel.SHARE }
        }
    }
    var studio by remember(ctrl) { mutableStateOf<CueStudio?>(null) }
    val openStudio: (CueRow?, Boolean) -> Unit = { row, editNow ->
        if (studio == null && !ctrl.loading && Session.controller.value === ctrl &&
            Session.state.value.bookmarks.songId == songId) {
            if (state.personal && Session.plan.value.isPlaying) Session.pause()
            studio = ctrl.openStudio(row).also { opened ->
                if (editNow && row != null && opened.edit?.original?.key == row.key) opened.changing = opened.edit
            }
        }
    }
    if (studio == null && (!showingScore || video == null || gpDesk.showing != null)) CueCaption(ctrl, plan, position)
    val inVideoMenu = showingScore && video != null && gpDesk.showing == null
    val videoSound: @Composable () -> Unit = {
        RoomSoundControls(ctrl, plan, selectedDevice, { panel = RoomPanel.MIX },
            { panel = RoomPanel.DEVICE }, showAccent = true)
    }
    val settings: @Composable () -> Unit = {
        RoomSettings(
            ctrl, plan, isHost, selectedDevice, gp = gpDesk.takeIf { !showingScore }, showSound = !inVideoMenu,
            onLocate = {
                if (canPick()) {
                    val file = ctrl.trackFile
                    if (file == null) panel = RoomPanel.TRACK
                    else preview = PreviewRequest(file, false, false)
                }
            },
            onSong = { panel = RoomPanel.SONG },
            onMix = { panel = RoomPanel.MIX }, onDevice = { panel = RoomPanel.DEVICE }
        )
    }
    val gpSource = gpDesk.showing
    val marks: @Composable () -> Unit = {
        BookmarkSection(state.bookmarks, isHost, ctrl.fileName, plan.grid, isHost && state.members.size == 1,
            picker, state.roomEndUs, edit = { bookmarkEditor = it }, cueController = ctrl)
    }
    val toggleRoom: () -> Unit = {
        if (Session.plan.value.isPlaying) Session.pause() else Session.play()
    }
    val team = if (isHost && showingScore && video != null && gpSource == null) VideoTeamActions(
        state.roomEndUs, state.bookmarks, state.practice, seek, Session::rewind, toggleRoom
    ) { step, forward ->
        Session.stepBy(step, forward)?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    } else null
    val room = ScoreRoom(plan, position, displayPosition, isHost, state.personal, ctrl.accentEnabled,
        statusText(state, plan.isPlaying), if (issue != null) ctrl.player::retryOutput else null, team)
    if (gpSource != null) {
        androidx.compose.runtime.key(gpDesk, gpSource) {
            val reader = remember(gpDesk, gpSource) { GpReading(gpDesk, gpSource) {
                Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            } }
            GpReader(reader, state, room, { gpDesk.showing = null }, picker::cancel, marks) { viewer ->
                soundNotice()
                val independent = viewer.playback.independent
                if (!independent && !state.personal) songHeader()
                StatusBanner(state, plan.isPlaying)
                if (!state.personal || independent) BeatDeck(plan, position, ctrl.accentEnabled, ctrl::toggleAccent,
                    landscape = false, isHost = isHost, metronomeOnly = pureClick || independent)
                if (!independent) {
                    TrackPanel(ctrl, state, plan, displayPosition, viewer.playback.seek, picker,
                        onEditMark = { bookmarkEditor = it }, gp = gpDesk) { panel = RoomPanel.TRACK }
                    if (state.personal) songHeader()
                    settings()
                } else {
                    if (isHost) Panel {
                        SettingRow("节拍器编排", Symbol.Metronome,
                            detail = plan.grid.arrangementLabel,
                            enabled = !plan.isPlaying, onClick = { panel = RoomPanel.SONG })
                    }
                    RoomSoundControls(ctrl, plan, selectedDevice, { panel = RoomPanel.MIX },
                        { panel = RoomPanel.DEVICE }, showAccent = false)
                }
                if (!state.personal) MembersPanel(state)
            }
        }
    } else if (showingScore && video != null) {
        val detached by ctrl.videoPlayback.collectAsState()
        val local = detached
        var confirmSync by remember(video, songId) { mutableStateOf(false) }
        val leaveVideo = {
            ctrl.linkVideo()
            showingScore = false
        }
        val exit: () -> Unit = {
            if (local?.mode == VideoMode.FREE || (local?.diff ?: 0L) != 0L) confirmSync = true
            else leaveVideo()
        }
        if (confirmSync && local != null) {
            AlertDialog(onDismissRequest = { confirmSync = false },
                title = { Text("退出视频并恢复同步？") },
                text = { Text(if (local.mode == VideoMode.FREE) "本机视频将结束自由播放，声音重新跟随房间。"
                    else "本机视频的临时拍差将清除。原来的乐谱定位会保留。") },
                confirmButton = { TextButton(onClick = leaveVideo) { Text("恢复同步并退出") } },
                dismissButton = { TextButton(onClick = { confirmSync = false }) { Text("继续看视频") } })
        }
        val changeMode: (VideoMode) -> Unit = { mode ->
            val error = ctrl.changeVideoMode(mode)
            if (error == null) picker.cancel()
            else Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
        }
        val viewer = if (local != null) {
            independentControls(local, ctrl, room, state.bookmarks, store, video, changeMode)
        } else {
            val stepGrid = remember(video, plan.grid, ctrl.savedPoint, ctrl.trackTiming) {
                videoFileGrid(store.videoSource(video, plan.grid), ctrl.savedPoint, plan.grid, ctrl.trackTiming)
            }
            val playback = ScorePlayback(isHost, displayPosition, state.roomEndUs, state.bookmarks, state.practice,
                seek, {}, { step, forward ->
                    val error = ctrl.rescueVideo(step, forward).also { if (it == null) picker.cancel() }
                    error?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
                }, changeMode, room, grid = plan.grid, trackStartUs = ctrl.trackTiming.scoreAt(0L), stepGrid = stepGrid)
            ScorePanel(playback, marks)
        }
        ScoreViewer(
            file = video, mediaSong = ctrl.mediaSong,
            timelineUs = {
                val now = Clock.nowUs()
                if (local != null) {
                    viewer.playback.seek.preview?.toDouble() ?: ctrl.currentFilePosition(local).toDouble()
                } else {
                    val current = ctrl.plan()
                    val scoreUs = seek.preview?.toDouble() ?: if (ctrl.ready()) current.videoTimeUs(now - ctrl.offsetUs())
                    else current.musicFromUs.toDouble()
                    ctrl.trackTiming.at(scoreUs)
                }
            },
            playing = local?.playing ?: (plan.isPlaying && state.clockReady), offsetUs = 0L,
            gestures = SoftwarePrefs.gestures, onExit = exit, playback = viewer.playback, marks = viewer.marks,
            caption = { modifier -> CueCaption(ctrl, plan, position, inVideo = true, modifier = modifier) }
        ) { closeMenu ->
            ScoreMenu(closeMenu, exit, isHost, plan.isPlaying, ctrl.trackMuted, ctrl::setTrackMuted,
                Session::rewind, toggleRoom, viewer.playback) {
                soundNotice()
                videoSound()
                if (local == null && !state.personal) songHeader()
                StatusBanner(state, plan.isPlaying)
                if (local == null) {
                    TrackPanel(ctrl, state, plan, displayPosition, seek, picker, onEditMark = { bookmarkEditor = it }) {
                        panel = RoomPanel.TRACK
                    }
                    if (state.personal) songHeader()
                    settings()
                } else {
                    Panel(inset = 12.dp) {
                        val tempo = (if (local.mode == VideoMode.BEAT) plan.grid else local.grid).arrangementLabel
                        Text("${local.mode.label} · $tempo", style = MaterialTheme.typography.titleSmall)
                        SupportingText(ctrl.fileName)
                        Spacer(Modifier.height(8.dp))
                        BeatsPerBarPicker(local.grid, !local.playing, ctrl::videoMeter)
                        SupportingText("拍数只用于本机视频的进退与书签。退出视频模式后重新跟随房间。")
                        viewer.marks?.invoke()
                    }
                    if (isHost) Panel {
                        SettingRow("节拍器编排", Symbol.Metronome,
                            detail = plan.grid.arrangementLabel,
                            enabled = !plan.isPlaying, onClick = { panel = RoomPanel.SONG })
                    }
                }
                if (!state.personal) MembersPanel(state)
            }
        }
    } else NavigationScaffold(
        title = { RoomTitle(state) },
        onBack = { panel = RoomPanel.LEAVE },
        backLabel = "离开",
        backDescription = if (state.personal) "结束练习" else if (isHost) "结束排练房" else "离开排练房",
        anchorToRoomDeck = true
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize()
                .padding(horizontal = if (landscape) RoomLandscapeSidePadding else 16.dp)
                .padding(
                    top = if (landscape) RoomLandscapeTopPadding else 4.dp,
                    bottom = if (landscape) RoomLandscapeBottomPadding else 12.dp
                ),
            contentAlignment = Alignment.TopCenter
        ) {
            val scale = LocalDensity.current.fontScale
            val split = roomUsesSplit(maxWidth, maxHeight, scale) &&
                (landscape || maxWidth >= 620.dp * scale.coerceIn(1f, 1.35f))
            val deck: @Composable (Modifier) -> Unit = { modifier ->
                BeatDeck(plan, position, ctrl.accentEnabled, ctrl::toggleAccent, landscape, isHost, modifier,
                    embeddedControls = split, metronomeOnly = pureClick, looping = state.practice != null)
            }
            val details: @Composable () -> Unit = {
                Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (landscape) RoomTitle(state, Modifier.padding(horizontal = 6.dp, vertical = 4.dp))
                    if (state.roomEndUs > 0L) Panel(inset = 10.dp) {
                        RoomTimeline(displayPosition, state.roomEndUs, isHost, ctrl, state.bookmarks, state.practice, seek, plan)
                    }
                    songHeader()
                    soundNotice()
                    StatusBanner(state, plan.isPlaying)
                    TrackPanel(ctrl, state, plan, displayPosition, seek, picker, onEditMark = { bookmarkEditor = it },
                        onScore = { showingScore = true }, onWorkspace = openStudio, gp = gpDesk,
                        onPickGp = { pickGp = true; panel = RoomPanel.TRACK }) {
                        pickGp = false
                        panel = RoomPanel.TRACK
                    }
                    settings()
                    if (!state.personal) MembersPanel(state)
                }
            }
            if (split) {
                Row(Modifier.widthIn(max = 1260.dp).fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    deck(Modifier.weight(1f).fillMaxHeight())
                    ScrollColumn(Modifier.weight(1f).fillMaxHeight(), outer = if (landscape) RoomLandscapeSidePadding else ScrollGutter) {
                        details()
                    }
                }
            } else {
                // 单栏在滚动内容外留出播放区，双栏的控制只属于左侧拍点面板。
                Column(Modifier.widthIn(max = RoomSingleColumnWidth).fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ScrollColumn(Modifier.fillMaxWidth().weight(1f),
                        outer = if (landscape) RoomLandscapeSidePadding else ScrollGutter,
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        deck(Modifier)
                        details()
                    }
                    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surface) {
                        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                            TransportControls(isHost, plan.isPlaying, compact = landscape, looping = state.practice != null)
                        }
                    }
                }
            }
        }
    }

    studio?.let { workspace ->
        key(workspace) {
            if (workspace.compatible()) CueStudioScreen(workspace, state, plan.isPlaying) { studio = null }
            else androidx.compose.runtime.LaunchedEffect(workspace) { studio = null }
        }
    }
    sourcePreview?.let { file ->
        val book = remember(file) { store.previewBook(file.name) }
        BeatPreview(file, book.savedGrid ?: plan.grid, store.point(file), book.snapshot.items, autoStart = true,
            scopeNote = store.positionNotice(file), onApply = { grid, point ->
                sourcePreview = null
                if (canPick()) {
                    Session.recordSource(file, grid, point)
                    selectTrack(file, false)
                }
            }, onDismiss = { sourcePreview = null; panel = RoomPanel.TRACK })
    }

    bookmarkEditor?.let { request ->
        key(ctrl, songId, request) {
            RoomLabelEditor(ctrl, state, plan.grid, request,
                close = { bookmarkEditor = null }, record = { openStudio(it, false) })
        }
    }

    preview?.let { request ->
        val finish = {
            preview = null
            if (request.returnToSong) panel = RoomPanel.SONG
        }
        if (!plan.isPlaying && request.songId == songId) {
            val current = request.file == ctrl.trackFile
            val tempoOnly = remember(request, songId) {
                !current && !store.librarySnapshot().files.maySaveReference(state.bookmarks.presetName, request.file.name)
            }
            val saved = remember(request) {
                if (current) ctrl.savedPoint else {
                    val song = state.bookmarks.presetName
                    val key = song.takeIf { store.librarySnapshot().files.containsPart(it, request.file.name) }.orEmpty()
                    store.point(request.file, key)
                }
            }
            val standalone = isHost && state.bookmarks.presetName.isEmpty()
            val editTempo = isHost
            BeatPreview(request.file, plan.grid, if (tempoOnly) saved?.copy(second = null) else saved,
                if (tempoOnly) emptyList() else state.bookmarks.items, request.auto,
                canEditTempo = editTempo, otherReference = !current, tempoOnly = tempoOnly,
                followCenti = if (current) ctrl.followCenti else null,
                scopeNote = listOfNotNull(
                    if (isHost && !standalone) "应用后，BPM 和每小节拍数会更新到本曲编排。" else null,
                    if (tempoOnly) null else store.positionNotice(request.file).takeIf { it.isNotEmpty() }
                ).joinToString(" "),
                onApply = { g, point ->
                    if (canPick() && request.songId == songId) {
                        if (current && request.file == ctrl.trackFile) ctrl.setPoint(point)
                        else if (!tempoOnly && isHost) Session.saveReferencePoint(request.file, point)
                        if (editTempo) Session.applyPreview(if (tempoOnly)
                            plan.grid.copy(bpm = g.bpm, autoBpmCenti = g.autoBpmCenti, beatsPerBar = g.beatsPerBar) else g,
                            if (standalone && current) request.file else null)
                    }
                    finish()
                }, onDismiss = finish)
        } else LaunchedEffect(request) { finish() }
    }

    when (panel) {
        RoomPanel.SHARE -> if (!plan.isPlaying && state.connected) RoomShareSheet(state, store, plan.grid, close)
        RoomPanel.PICK_SONG -> SheetFrame("选曲", close, closeLabel = "返回") {
            SongShelf(store, choose = { name ->
                Session.openSong(name)
                close()
            }, create = { panel = RoomPanel.CREATE_SONG }, quick = {
                Session.openSong("")
                close()
            })
        }
        RoomPanel.SAVE_SONG -> NameDialog("存为曲目", "当前编排、书签和已选分轨、GP 谱会保存在本地曲库，同名曲目会自动编号。",
            "输入曲目名", onSave = { name ->
                val title = store.librarySnapshot().unusedName(name)
                val alignment = gpDesk.document?.alignment ?: gpDesk.selected?.let { gpDesk.suggested(it.id) }
                Session.saveSong(title)
                gpDesk.saveTo(title, alignment)
                close()
            }, onDismiss = close, nameLabel = "曲目名")
        RoomPanel.CREATE_SONG -> NewSongSheet(store, onDone = { name, file, draft, score ->
            Session.createSong(name, file, draft?.grid, draft?.point, score)
            close()
        }, onDismiss = { panel = RoomPanel.PICK_SONG })
        RoomPanel.LEAVE -> {
            val label = if (state.personal) "结束练习" else if (isHost) "结束排练房" else "离开排练房"
            AlertDialog(
                onDismissRequest = close,
                title = { Text("$label？") },
                text = if (isHost && !state.personal) ({ Text("在线成员将停止播放并离开房间。") }) else null,
                confirmButton = {
                    TextButton(colors = textActionColors(), onClick = Session::finishRoom) {
                        Text(if (isHost) "结束" else "离开", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = { TextButton(colors = textActionColors(), onClick = close) { Text("取消") } }
            )
        }
        RoomPanel.SONG -> if (isHost) SongSheet(
            plan, state.bookmarks.presetName, ctrl.fileName, personal = state.personal,
            onPreview = {
                ctrl.trackFile?.let {
                    close()
                    preview = PreviewRequest(it, auto = false, returnToSong = true)
                }
            },
            onReference = { panel = RoomPanel.REFERENCE }, onDismiss = close,
            tempoOnly = ctrl.independentPlan() != null
        )
        RoomPanel.REFERENCE -> if (!plan.isPlaying) TrackPicker(
            onPick = { file, auto ->
                close()
                if (canPick()) preview = PreviewRequest(file, auto, returnToSong = true)
            },
            onDismiss = { panel = RoomPanel.SONG }, allowPreview = true, reference = true
        )
        RoomPanel.MIX -> MySettingsSheet(ctrl, close)
        RoomPanel.DEVICE -> RoomDeviceSheet(ctrl, store, close)
        RoomPanel.TRACK -> if (!plan.isPlaying) TrackPicker(
            onPick = { file, auto -> selectTrack(file, auto) },
            onDismiss = close, allowPreview = true,
            practice = state.personal && state.bookmarks.presetName.isBlank(),
            partOf = if (isHost) state.bookmarks.presetName.ifBlank { null } else null,
            startGp = pickGp, onPickGp = { item ->
                if (canPick() && gpDesk.choose(item)) {
                    showingScore = false
                    close()
                }
            }
        )
        null -> Unit
    }
    match?.let { (delta, auto) ->
        TempoDecision(delta, { match = null }) { follow ->
            match = null
            selectTrack(delta.file, auto, follow)
        }
    }
}

private fun syncLabel(state: SessionState): String = when {
    state.reconnecting -> "重连中"
    !state.connected -> "连接中"
    !state.clockReady -> "对时中…"
    else -> String.format(Locale.US, "已同步 · 往返 %.0f ms", state.rttMs)
}

@Composable
private fun RoomTitle(state: SessionState, modifier: Modifier = Modifier) {
    if (state.personal) {
        Text("个人练习", modifier = modifier, style = MaterialTheme.typography.titleMedium)
        return
    }
    val host = state.role == Role.HOST
    val busy = state.members.count { it.editingCues }
    val status = when {
        host && busy > 0 -> "${busy} 人正在编辑 · 主机"
        host -> "主机"
        else -> "成员 · ${syncLabel(state)}"
    }
    val colors = MaterialTheme.colorScheme
    val statusColor = when {
        state.reconnecting || state.error.isNotEmpty() -> colors.error
        host && busy > 0 -> colors.secondary
        state.clockReady -> colors.primary
        else -> colors.secondary
    }
    var editing by remember { mutableStateOf(false) }
    if (host && editing) HomeNameDialog("修改房间名", "房间名", "例如，周五排练",
        state.roomName, "保存", { editing = false }) {
        editing = false
        Session.renameRoom(it)
    }
    Column(if (host) modifier.clickable(onClickLabel = "修改房间名") { editing = true } else modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(state.roomName.ifBlank { "排练房" }, modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (host) Icon(Icons.Filled.Edit, "修改房间名",
                Modifier.padding(start = 6.dp).size(16.dp), tint = colors.onSurfaceVariant)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).background(statusColor, CircleShape).colorEdge(statusColor, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(
                "${state.members.size} 人 · $status", style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StatusBanner(state: SessionState, playing: Boolean) {
    val text = statusText(state, playing) ?: return
    Notice(text, error = state.error.isNotBlank())
}

private fun statusText(state: SessionState, playing: Boolean): String? =
    when {
        state.error.isNotBlank() -> state.error
        state.role == Role.CLIENT && state.reconnecting -> if (playing) "正在重连，播放继续。" else "正在重连…"
        state.role == Role.CLIENT && state.connected && !state.clockReady -> "正在对时，同步后开始播放。"
        else -> null
    }

@Composable
private fun RoomSettings(
    ctrl: RoomController,
    plan: RoomPlan,
    isHost: Boolean,
    selectedDevice: DevicePreset?,
    gp: GpDesk?,
    showSound: Boolean,
    onLocate: () -> Unit,
    onSong: () -> Unit,
    onMix: () -> Unit,
    onDevice: () -> Unit
) {
    val grid = plan.grid
    val song = run {
        "${grid.arrangementLabel} · ${grid.countInLabel}" +
            if (!grid.active) " · 已关拍声" else if (grid.countOnly) " · 仅预备拍" else ""
    }
    val point = ctrl.scorePoint
    val location = when {
        ctrl.loading -> "正在打开分轨…"
        !ctrl.loaded -> "未选分轨，无需定位"
        ctrl.followCenti != null && point.second == null && ctrl.trackTiming.rate != 1.0 ->
            "跟随曲目 · " + speedLabel(ctrl.trackTiming.rate)
        ctrl.savedPoint == null && grid.singleBeat -> "默认 · 0:00.000 对应第 1 拍"
        ctrl.savedPoint == null -> "默认 · 0:00.000 对应第 1 小节第 1 拍"
        point.second != null && point.correctionError(grid) != null -> "暂用第一点 · 请核对两点校正"
        point.second != null -> "两点校正 · " + speedLabel(ctrl.trackTiming.rate)
        grid.singleBeat -> "${stamp(point.fileUs)} 对应第 ${point.bar} 拍"
        else -> "${stamp(point.fileUs)} 对应第 ${point.bar} 小节第 ${point.beatIn(grid)} 拍"
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val score = gp?.selected
    Panel {
        if (score == null || ctrl.loaded) {
            SettingRow(
                if (score == null) "乐谱定位" else "音视频定位", Symbol.Align, detail = location,
                value = if (ctrl.loaded) "" else "选分轨",
                enabled = !ctrl.loading && !plan.isPlaying, onClick = onLocate
            )
            PanelDivider()
        }
        if (gp != null && score != null && gp.showing == null) {
            val anchor = gp.document?.alignment ?: gp.suggested(score.id)
            val valid = anchor != null && anchor.tempo == grid.effectiveBpm && anchor.meter == grid.beatsPerBar
            val warning = gp.document?.course?.warning
            SettingRow("GP 乐谱定位", Symbol.Align, detail = score.name,
                value = if (warning != null) "手动" else if (valid) "已对齐" else "待核对",
                enabled = !ctrl.loading && !plan.isPlaying,
                onClick = { gp.openSelected(context, locate = true) })
            PanelDivider()
        }
        SettingRow(
            if (isHost) "编排" else "编排 · 跟随主机",
            Symbol.Metronome, detail = song, onClick = if (isHost) onSong else null
        )
    }
    if (showSound) RoomSoundControls(ctrl, plan, selectedDevice, onMix, onDevice, showAccent = ctrl.personal && ctrl.hasVideo)
}

@Composable
private fun MembersPanel(state: SessionState) {
    val colors = MaterialTheme.colorScheme
    Panel(inset = 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BandIcon(Symbol.People, Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text("房间成员", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(8.dp))
            SupportingText("${state.members.size} 人")
        }
        if (state.members.isEmpty()) {
            SupportingText(
                if (state.role == Role.HOST) "等待成员加入" else "正在获取成员列表…",
                Modifier.padding(top = 12.dp)
            )
        }
        state.members.forEach { member ->
            val host = member.id == "host"
            val self = member.id == state.selfId
            val avatarColor = if (host) colors.secondaryContainer else colors.primaryContainer
            val label = listOfNotNull(
                if (host) "主机" else null,
                if (self) "我" else null,
                if (member.editingCues) "正在编辑提示" else null,
                if (!member.ready) "对时中" else null
            ).joinToString(" · ")
            Row(
                Modifier.fillMaxWidth().padding(top = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(34.dp).background(avatarColor, CircleShape).colorEdge(avatarColor, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        member.name.takeIf { it.isNotBlank() }?.let { it.substring(0, it.offsetByCodePoints(0, 1)) }.orEmpty(),
                        style = MaterialTheme.typography.titleSmall, maxLines = 1,
                        color = if (host) colors.onSecondaryContainer else colors.onPrimaryContainer
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            member.name, style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        if (label.isNotBlank()) {
                            Text(
                                label, modifier = Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelSmall,
                                color = if (member.ready) colors.onSurfaceVariant else colors.error
                            )
                        }
                    }
                    Text(
                        when {
                            member.trackName.isBlank() -> "未选分轨"
                            member.review -> "校正需复核 · ${member.trackName}"
                            member.located -> "已定位 · ${member.trackName}"
                            else -> "默认起点 · ${member.trackName}"
                        }, style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                if (member.endUs > 0) {
                    SupportingText(fmtTime(member.endUs.toDouble()), Modifier.padding(start = 6.dp))
                }
            }
        }
        if (state.role == Role.HOST && state.hostIps.isEmpty())
            SupportingText("未获取到局域网地址，请检查 Wi-Fi 或热点。", Modifier.padding(top = 12.dp))
        if (state.role == Role.HOST) for (ip in state.hostIps) {
            val context = LocalContext.current
            val address = "$ip:${state.hostPort}"
            ActionPill(onClick = {
                    val copied = runCatching {
                        val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
                        clipboard.setPrimaryClip(ClipData.newPlainText("房间地址", address))
                    }.isSuccess
                    Toast.makeText(
                        context, if (copied) "已复制到剪贴板" else "复制失败，请重试", Toast.LENGTH_SHORT
                    ).show()
            }) {
                Text("房间地址  $address")
                val ink = androidx.compose.material3.LocalContentColor.current
                androidx.compose.foundation.Canvas(Modifier.padding(start = 8.dp).size(16.dp)
                    .semantics { contentDescription = "复制房间地址" }) {
                    val stroke = androidx.compose.ui.graphics.drawscope.Stroke(1.4.dp.toPx())
                    drawRect(ink, androidx.compose.ui.geometry.Offset(size.width * .27f, size.height * .27f),
                        androidx.compose.ui.geometry.Size(size.width * .65f,size.height * .65f), style = stroke)
                    drawPath(androidx.compose.ui.graphics.Path().apply {
                        moveTo(size.width*.7f,size.height*.08f)
                        lineTo(size.width*.08f,size.height*.08f)
                        lineTo(size.width*.08f,size.height*.7f)
                    },ink,style=stroke)
                }
            }
        }
    }
}
