package com.isshoniband.v2.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.isshoniband.v2.sync.Session
import com.isshoniband.v2.sync.SessionState

@Composable
fun AppRoot(context: Context) {
    SoftwarePrefs.init(context)
    val state by Session.state.collectAsState()
    val plan by Session.plan.collectAsState()
    val controller by Session.controller.collectAsState()
    val video = controller?.videoPlayback?.collectAsState()?.value
    ScreenAwake(state.screen == SessionState.SCREEN_ROOM && (plan.isPlaying || video?.playing == true))

    LaunchedEffect(Unit) { Session.init(context) }

    when (state.screen) {
        SessionState.SCREEN_JOIN -> JoinScreen(state)
        SessionState.SCREEN_ROOM -> RoomScreen(state, context)
        else -> HomeScreen(state)
    }
}
