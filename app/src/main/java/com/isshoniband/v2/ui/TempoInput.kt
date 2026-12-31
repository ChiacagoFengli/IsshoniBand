package com.isshoniband.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.RoomBpmRange
import kotlin.math.abs

internal fun manualTempoOrNull(text: String): Int? =
    text.takeIf { it.all { c -> c in '0'..'9' } }?.toIntOrNull()?.takeIf { it in RoomBpmRange }

@Composable
internal fun TempoInput(
    grid: Grid, enabled: Boolean, modifier: Modifier, large: Boolean = false,
    onOpen: () -> Unit = {}, applyTempo: (Int) -> Unit
) {
    var editing by remember(enabled) { mutableStateOf(false) }
    // 让外层负责圆角和触控范围，基线只在文字行内对齐，首位数字远离裁切区。
    Box(
        modifier.heightIn(min = 48.dp).clip(MaterialTheme.shapes.small)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "输入 BPM") {
                onOpen()
                editing = true
            }.padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = if (large) Alignment.Center else Alignment.CenterStart
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(grid.tempoLabel, Modifier.alignByBaseline(),
                style = if (large) MaterialTheme.typography.displaySmall else MaterialTheme.typography.titleMedium)
            Text("BPM", Modifier.alignByBaseline(), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (enabled) EditHint()
        }
    }
    if (!editing) return

    // 小数只作参考，取消或未输入时不把检测值替换成整数。
    var draft by remember {
        val initial = if (grid.autoBpmCenti == null) grid.tempoLabel else ""
        mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length)))
    }
    val focus = remember { FocusRequester() }
    val value = manualTempoOrNull(draft.text)
    fun confirm() {
        if (value == null) return
        editing = false
        applyTempo(value)
    }
    AlertDialog(
        onDismissRequest = { editing = false },
        title = { Text("输入 BPM") },
        text = {
            OutlinedTextField(
                value = draft, onValueChange = { draft = it },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                colors = fieldColors(), singleLine = true,
                label = { Text("当前 ${grid.tempoLabel} BPM") },
                placeholder = { Text("请输入整数") },
                isError = draft.text.isNotEmpty() && value == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { confirm() })
            )
            LaunchedEffect(focus) { focus.requestFocus() }
        },
        confirmButton = {
            Button(elevation = null, onClick = ::confirm, enabled = value != null, border = buttonEdge()) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = { editing = false }, colors = textActionColors()) { Text("取消") }
        }
    )
}

internal fun tempoRepeatDelayMs(repeats: Int): Long = when {
    repeats < 5 -> 160L
    repeats < 15 -> 95L
    else -> 55L
}

@Composable
internal fun TempoStep(
    delta: Int, grid: Grid, modifier: Modifier, enabled: Boolean = true, filled: Boolean = false,
    onPress: () -> Unit = {}, step: (Int) -> Unit
) {
    val available = enabled && if (delta < 0) grid.effectiveBpm > RoomBpmRange.first
        else grid.effectiveBpm < RoomBpmRange.last
    RepeatStep(delta, available, modifier, filled, "$delta BPM",
        if (filled) (if (delta < 0) "−" else "+") + abs(delta) else if (delta < 0) "− BPM" else "+ BPM",
        onPress, step)
}

@Composable
internal fun RepeatStep(
    delta: Int, available: Boolean, modifier: Modifier, filled: Boolean, description: String, label: String,
    onPress: () -> Unit = {}, step: (Int) -> Unit
) {
    val active = available && LocalWindowInfo.current.isWindowFocused
    val currentStep by rememberUpdatedState(step)
    val currentPress by rememberUpdatedState(onPress)
    var pressed by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val background = if (filled && available) colors.secondary else colors.surfaceVariant
    val ink = when {
        !available -> colors.onSurface.copy(alpha = .38f)
        filled -> colors.onSecondaryContainer
        else -> colors.legible(colors.primary, background)
    }
    Box(
        modifier.heightIn(min = 48.dp).semantics {
            role = Role.Button
            contentDescription = description
            if (!available) disabled()
            onClick { if (available) currentStep(delta); available }
        }.pointerInput(active, delta) {
            if (!active) return@pointerInput
            awaitEachGesture {
                awaitFirstDown().consume()
                currentPress()
                pressed = true
                try {
                    var repeats = 0
                    var timeout = viewConfiguration.longPressTimeoutMillis
                    while (true) {
                        // null 仅表示超时。滚动、移出、松手都终止连调，长按松手不补一步。
                        val released = withTimeoutOrNull(timeout) {
                            val up = waitForUpOrCancellation()
                            up?.consume()
                            up != null
                        }
                        if (released != null) {
                            if (released && repeats == 0) currentStep(delta)
                            break
                        }
                        currentStep(delta)
                        timeout = tempoRepeatDelayMs(repeats++)
                    }
                } finally {
                    pressed = false
                }
            }
        }.padding(horizontal = 2.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = 40.dp).clip(CircleShape).background(background)
                .then(if (filled && available) Modifier.colorEdge(background, CircleShape) else Modifier)
                .background(ink.copy(alpha = if (pressed && active) .14f else 0f))
                .padding(vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(label,
                color = ink, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}
