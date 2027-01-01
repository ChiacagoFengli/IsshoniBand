package com.isshoniband.v2.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.isshoniband.v2.prefs.LocalPrefs
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.sync.Session
import com.isshoniband.v2.sync.SessionState

private enum class HomePanel { NAME, TOOLS, TUNER, TRANSFER, INBOX, LIBRARY, STORAGE, FILES, DEVICE, TEST, PRESETS, SOFTWARE, APPEARANCE, DISPLAY, VIDEO, LAYOUT, TRIAL, ABOUT, LICENSES }

@Composable
fun HomeScreen(state: SessionState) {
    val context = LocalContext.current.applicationContext
    val prefs = remember { LocalPrefs(context) }
    val store = remember { PresetStore(context) }
    var panel by rememberSaveable { mutableStateOf<HomePanel?>(null) }
    var audioOffset by remember { mutableIntStateOf(prefs.audioOffsetMs) }
    var hapticOffset by remember { mutableIntStateOf(prefs.hapticOffsetMs) }
    val desk = if (panel == HomePanel.TRANSFER || panel == HomePanel.INBOX) {
        remember { com.isshoniband.v2.transfer.TransferDesk(context, store, state.selfName) }
    } else null
    androidx.compose.runtime.DisposableEffect(desk) { onDispose { desk?.close() } }
    val selectedDevice = remember(store, panel) { store.activeDevice() }
    val libraryCount = remember(store, panel) {
        val songs = store.tracks().size
        if (songs > 0) "$songs 首曲目" else "${localTracks(context).size + store.gp.entries().size} 份分轨"
    }
    val mode by Appearance.mode.collectAsState()
    val palette = LocalPalette.current

    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val transfer = remember { LibraryExchange(context, store, scope) }
    // 预览与房内看谱同层，旋转时首页单双栏切换不能销毁读谱器。
    val library = if (panel == HomePanel.LIBRARY || panel == HomePanel.FILES)
        rememberLibraryView(startWithFiles = panel == HomePanel.FILES, enabled = !transfer.busy) else null
    val preview = library?.desk?.showing
    if (library != null && preview != null) {
        androidx.compose.runtime.key(preview) {
            GpPreview(library.desk, preview) { library.desk.showing = null }
        }
        return
    }
    if (panel == HomePanel.LAYOUT) {
        LayoutEditor { panel = HomePanel.VIDEO }
        return
    }
    if (panel == HomePanel.TRIAL) {
        ScoreMenuDemo { panel = HomePanel.VIDEO }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val layout = homeGeometry(maxWidth.value, maxHeight.value, LocalDensity.current.fontScale)
        val split = layout.dual
        val short = maxHeight < 500.dp
        val wideOpen = split && panel != null && panel != HomePanel.NAME
        val amount by androidx.compose.animation.core.animateFloatAsState(
            if (wideOpen) 1f else 0f, androidx.compose.animation.core.tween(270), label = "首页移位")
        val selected = if (!wideOpen) null else when (panel) {
            HomePanel.LIBRARY, HomePanel.FILES -> HomePanel.LIBRARY
            HomePanel.TOOLS, HomePanel.TUNER, HomePanel.TRANSFER -> HomePanel.TOOLS
            HomePanel.PRESETS, HomePanel.DEVICE, HomePanel.TEST -> HomePanel.DEVICE
            else -> HomePanel.SOFTWARE
        }
        fun locked(): Boolean {
            if (desk?.busy == true) {
                android.widget.Toast.makeText(context, "请先完成或取消文件传输", android.widget.Toast.LENGTH_SHORT).show()
                return true
            }
            if (!transfer.busy) return false
            android.widget.Toast.makeText(context, "请先完成或取消曲目包操作", android.widget.Toast.LENGTH_SHORT).show()
            return true
        }
        fun open(next: HomePanel) {
            if (!locked() && next != panel) {
                audioOffset = prefs.audioOffsetMs
                hapticOffset = prefs.hapticOffsetMs
                panel = next
            }
        }
        val start: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(if (short) 10.dp else 14.dp)) {
                HomeHeader(state.selfName, onName = { open(HomePanel.NAME) })
                PracticeCovers(short, { if (!locked()) Session.createRoom() }, { if (!locked()) Session.startPractice() })
                JoinRoomButton { if (!locked()) Session.goJoin() }
                if (state.error.isNotBlank()) Notice(state.error, error = true)
            }
        }
        val tools: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Panel {
                    SettingRow("本地曲库", Symbol.Library, value = libraryCount, selected = selected == HomePanel.LIBRARY, onClick = { open(HomePanel.LIBRARY) })
                    PanelDivider()
                    SettingRow(
                        "耳机与延迟", Symbol.Headphones,
                        detail = deviceSummary(selectedDevice, audioOffset, hapticOffset),
                        selected = selected == HomePanel.DEVICE, onClick = { open(HomePanel.DEVICE) }
                    )
                    PanelDivider()
                    SettingRow("辅助小功能", Symbol.Tools, detail = "文件传输、吉他调音",
                        selected = selected == HomePanel.TOOLS, onClick = { open(HomePanel.TOOLS) })
                    PanelDivider()
                    SettingRow(
                        "软件设置",
                        leading = { ColorSample(palette, Modifier.size(22.dp)) },
                        selected = selected == HomePanel.SOFTWARE, onClick = { open(HomePanel.SOFTWARE) }
                    )
                }
            }
        }
        val column = layout.column.dp
        val slide = (column + layout.gap.dp) / 2
        val top = layout.top.dp
        ScrollColumn(
            Modifier.align(Alignment.TopCenter).offset(x = if (split) -slide * amount else 0.dp)
                .width(column + ScrollGutter * 2).fillMaxHeight(),
            Modifier.padding(top = top, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(22.dp)
        ) {
            start()
            tools()
        }
        val detail = if (wideOpen) Modifier.align(Alignment.TopCenter)
            .offset(x = slide + 24.dp * (1f - amount)).width(column).fillMaxHeight()
            .padding(top = (top - 9.dp).coerceAtLeast(0.dp), bottom = 8.dp)
            .graphicsLayer { alpha = amount } else Modifier
        Box(detail) {
            androidx.compose.runtime.CompositionLocalProvider(LocalHomeSide provides wideOpen) {
                val close: () -> Unit = { panel = null }
                when (panel) {
                    HomePanel.TOOLS -> SettingsSheet("辅助小功能", close) {
                        Panel {
                            SettingRow("文件传输", Symbol.Transfer, detail = "无需建房",
                                onClick = { panel = HomePanel.TRANSFER })
                            PanelDivider()
                            SettingRow("吉他调音", Symbol.Tuner,
                                onClick = { panel = HomePanel.TUNER })
                        }
                    }
                    HomePanel.TUNER -> GuitarTuner { panel = HomePanel.TOOLS }
                    HomePanel.TRANSFER, HomePanel.INBOX -> {
                        val inboxOnly = panel == HomePanel.INBOX
                        TransferSheet(checkNotNull(desk), store, inboxOnly) {
                            panel = if (inboxOnly) HomePanel.STORAGE else HomePanel.TOOLS
                        }
                    }
                    HomePanel.NAME -> HomeNameDialog(
                        title = "我的名字", label = "房间里显示的名字", placeholder = "例如，吉他手",
                        initial = state.selfName, confirm = "保存", onDismiss = close
                    ) { name ->
                        Session.setName(name)
                        close()
                    }
                    HomePanel.DEVICE -> DeviceSettingsDialog(
                        store = store,
                        audioOffset = audioOffset,
                        hapticOffset = hapticOffset,
                        onAudioOffsetChange = {
                            audioOffset = it
                            prefs.audioOffsetMs = it
                        },
                        onHapticOffsetChange = {
                            hapticOffset = it
                            prefs.hapticOffsetMs = it
                        },
                        onStartLatencyTest = { panel = HomePanel.TEST },
                        onManagePresets = { panel = HomePanel.PRESETS },
                        onDismiss = close
                    )
                    HomePanel.TEST -> LatencyTestDialog(onDismiss = {
                        audioOffset = prefs.audioOffsetMs
                        hapticOffset = prefs.hapticOffsetMs
                        panel = HomePanel.DEVICE
                    })
                    HomePanel.PRESETS -> PresetScreen(context) {
                        audioOffset = prefs.audioOffsetMs
                        hapticOffset = prefs.hapticOffsetMs
                        panel = HomePanel.DEVICE
                    }
                    HomePanel.LIBRARY -> LibraryScreen(transfer, checkNotNull(library), onDismiss = close)
                    HomePanel.STORAGE -> StorageSettings(onTracks = { panel = HomePanel.FILES }, onInbox = { panel = HomePanel.INBOX },
                        onDismiss = { panel = HomePanel.SOFTWARE })
                    HomePanel.FILES -> LibraryScreen(transfer, checkNotNull(library), onDismiss = { panel = HomePanel.STORAGE })
                    HomePanel.SOFTWARE -> SoftwareSettings(mode,
                        onAppearance = { panel = HomePanel.APPEARANCE },
                        onScreen = { panel = HomePanel.DISPLAY },
                        onVideo = { panel = HomePanel.VIDEO },
                        onStorage = { panel = HomePanel.STORAGE },
                        onAbout = { panel = HomePanel.ABOUT }, onDismiss = close)
                    HomePanel.DISPLAY -> ScreenSettings { panel = HomePanel.SOFTWARE }
                    HomePanel.VIDEO -> VideoSettings(onTry = { panel = HomePanel.TRIAL },
                        onEdit = { panel = HomePanel.LAYOUT }) { panel = HomePanel.SOFTWARE }
                    HomePanel.ABOUT -> AboutApp(onLicenses = { panel = HomePanel.LICENSES }) { panel = HomePanel.SOFTWARE }
                    HomePanel.LICENSES -> DependencyLicenses { panel = HomePanel.ABOUT }
                    HomePanel.APPEARANCE -> AppearanceSheet(mode, onDismiss = { panel = HomePanel.SOFTWARE })
                    HomePanel.LAYOUT, HomePanel.TRIAL -> Unit
                    null -> Unit
                }
            }
        }
    }
}

@Composable
private fun HomeHeader(name: String, onName: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        BandMark(Modifier.size(40.dp))
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text("一休尼帮多", style = MaterialTheme.typography.titleLarge)
            Text(
                "IsshoniBand", color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium, letterSpacing = 0.3.sp
            )
        }
        val nameHeight = with(LocalDensity.current) { maxOf(38.dp, MaterialTheme.typography.labelMedium.lineHeight.toDp() + 12.dp) }
        Surface(
            onClick = onName, color = colors.surface, shape = CircleShape,
            modifier = Modifier.widthIn(max = 118.dp).semantics { contentDescription = "修改我的名字" }
        ) {
            Row(
                Modifier.height(nameHeight).padding(start = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    name, modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                EndDisc(nameHeight, colors.onSurfaceVariant) {
                    Icon(Icons.Filled.Edit, null, Modifier.size(15.dp), tint = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun PracticeCovers(compact: Boolean, onRoom: () -> Unit, onPractice: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val gap = 12.dp
        val paired = maxWidth >= 264.dp * scale + gap
        val width = if (paired) (maxWidth - gap) / 2 else maxWidth
        val tight = width < 155.dp * scale
        val disc = minOf(width * 0.62f, if (compact) 92.dp else 108.dp)
        val shape = RoundedCornerShape(32.dp)
        val colors = MaterialTheme.colorScheme
        val cover: @Composable (Boolean, Modifier) -> Unit = { personal, modifier ->
            val fill = if (personal) colors.primary else colors.secondary
            val ink = if (personal) colors.onPrimary else colors.onSecondary
            Surface(
                onClick = if (personal) onPractice else onRoom,
                shape = shape, color = fill, contentColor = ink,
                modifier = modifier.colorEdge(fill, shape)
            ) {
                Box(Modifier.fillMaxWidth()) {
                    // 两侧图案中心都距邻边 32 dp，和卡片下方两个圆角同心。
                    val shift = disc / 2 - 32.dp
                    if (width >= 128.dp) {
                        Vinyl(
                            Modifier.align(Alignment.BottomEnd).offset(x = shift, y = shift).size(disc),
                            label = if (personal) colors.secondary else colors.primary
                        )
                    }
                    Column(Modifier.fillMaxWidth().padding(horizontal = if (tight) 12.dp else 18.dp)
                        .padding(top = if (compact) 12.dp else 18.dp)) {
                        Text(
                            if (personal) "个人练习" else "创建排练房",
                            style = if (tight) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge
                        )
                        Spacer(Modifier.height(maxOf(64.dp, disc / 2 + if (compact) 34.dp else 44.dp)))
                    }
                    Box(
                        Modifier.align(Alignment.BottomStart).padding(12.dp).size(40.dp).background(ink, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        BandIcon(if (personal) Symbol.Person else Symbol.People, Modifier.size(24.dp), fill)
                    }
                }
            }
        }
        if (paired) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                cover(false, Modifier.weight(1f))
                cover(true, Modifier.weight(1f))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                cover(false, Modifier.fillMaxWidth())
                cover(true, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun JoinRoomButton(join: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = join,
        shape = MaterialTheme.shapes.large,
        color = colors.surface, contentColor = colors.onSurface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            Modifier.padding(horizontal = 18.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BandIcon(Symbol.Radio, Modifier.size(28.dp))
            Spacer(Modifier.width(14.dp))
            Text("加入排练房", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Icon(Icons.AutoMirrored.Filled.ArrowForward, null)
        }
    }
}

@Composable
internal fun HomeNameDialog(
    title: String, label: String, placeholder: String, initial: String,
    confirm: String, onDismiss: () -> Unit, onSubmit: (String) -> Unit
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                colors = fieldColors(),
                value = text, onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(label) }, placeholder = { Text(placeholder) }
            )
        },
        confirmButton = {
            Button(elevation = null, border = buttonEdge(), onClick = { onSubmit(text.trim()) }, enabled = initial.isBlank() || text.isNotBlank()) {
                Text(confirm)
            }
        },
        dismissButton = { TextButton(colors = textActionColors(), onClick = onDismiss) { Text("取消") } }
    )
}
