package com.isshoniband.v2.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.net.RoomAddress
import com.isshoniband.v2.sync.Session
import com.isshoniband.v2.sync.SessionState

@Composable
fun JoinScreen(state: SessionState) {
    val joining = state.role == com.isshoniband.v2.sync.Role.CLIENT
    var manualIp by rememberSaveable { mutableStateOf("") }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val refresh: @Composable () -> Unit = {
        IconButton(enabled = !joining, onClick = Session::refreshRooms) {
            Icon(Icons.Filled.Refresh, contentDescription = "重新搜索", tint = MaterialTheme.colorScheme.run { legible(primary) })
        }
    }

    val address = RoomAddress.parse(manualIp)
    fun connect() {
        if (!joining && address != null) Session.joinRoom("手动连接", address.host, address.port)
    }

    NavigationScaffold(title = { Text("加入排练房") }, onBack = { if (joining) Session.cancelJoin() else Session.goHome() }, action = refresh) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            ScrollColumn(
                Modifier.widthIn(max = 880.dp).fillMaxSize(),
                Modifier.padding(horizontal = 16.dp - ScrollGutter).padding(bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SheetColumns(
                    first = {
                        Row(
                            Modifier.fillMaxWidth().besideNavigationCapsule(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SectionLabel("同一 Wi-Fi 下的房间", Modifier.weight(1f))
                            if (landscape) refresh()
                        }
                        if (joining) {
                            SupportingText("正在连接 ${state.lastIp}:${state.lastPort}…")
                        } else if (state.discovered.isEmpty()) {
                            EmptyState(
                                Symbol.Radio, if (state.discoveryFailed) "自动搜索不可用" else "正在搜索排练房…",
                                if (state.discoveryFailed) "请点刷新重试，或手动输入主机的房间地址。"
                                else "请确认主机已创建房间，大家连的是同一个 Wi-Fi。"
                            )
                        } else {
                            Panel {
                                state.discovered.forEachIndexed { index, room ->
                                    if (index > 0) PanelDivider()
                                    val version = room.appVersion.ifBlank { "旧版或未知版本" }
                                    SettingRow(room.name, Symbol.Radio,
                                        detail = listOf(room.owner, "${room.host}:${room.port}", version).filter { it.isNotBlank() }.joinToString(" · "),
                                        value = if (room.canJoin) "" else "版本不兼容",
                                        onClick = if (room.canJoin) ({
                                            Session.joinRoom(room.name, room.host, room.port)
                                        }) else null
                                    )
                                }
                            }
                        }
                    },
                    second = {
                        SectionLabel("手动连接")
                        Panel(inset = 16.dp) {
                            SupportingText("粘贴主机的房间地址，或只填 IP。")
                            Spacer(Modifier.height(12.dp))
                            OutlinedTextField(
                                colors = fieldColors(),
                                enabled = !joining, value = manualIp, onValueChange = { manualIp = it },
                                modifier = Modifier.fillMaxWidth(), singleLine = true,
                                label = { Text("房间地址") }, placeholder = { Text("192.168.1.10:9090") },
                                isError = manualIp.isNotBlank() && address == null,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                                keyboardActions = KeyboardActions(onGo = { connect() })
                            )
                            Spacer(Modifier.height(12.dp))
                            Button(elevation = null, border = buttonEdge(), onClick = { if (joining) Session.cancelJoin() else connect() }, enabled = joining || address != null, modifier = Modifier.fillMaxWidth()) {
                                Text(if (joining) "取消连接" else "连接")
                            }
                        }
                    }
                )
                if (state.error.isNotBlank()) Notice(state.error, error = true)
            }
        }
    }
}
