package com.isshoniband.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.abs

internal fun signedMs(value: Int): String = when {
    value > 0 -> "+$value ms"
    value < 0 -> "−${abs(value)} ms"
    else -> "0 ms"
}

/** 对齐、首拍、设备补偿、延迟测试和预设编辑共用同一个输入控件。 */
@Composable
fun OffsetStepper(
    label: String,
    value: Int,
    onValueChange: (Int) -> Unit,
    hint: String = "",
    onInfo: (() -> Unit)? = null,
    signed: Boolean = true,
    min: Int = if (signed) -300 else 0,
    max: Int = if (signed) 300 else 100,
    smallStep: Int = 10,
    bigStep: Int = 50,
    unit: String = "ms",
    fineStep: Int? = null,
    enabled: Boolean = true
) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    var text by remember { mutableStateOf(abs(value).toString()) }
    var negative by remember { mutableStateOf(value < 0) }
    var focused by remember { mutableStateOf(false) }
    val maxDigits = maxOf(abs(min), abs(max)).toString().length
    LaunchedEffect(value) {
        if (text.toIntOrNull() != abs(value) && !(text.isEmpty() && value == 0 && focused)) {
            text = abs(value).toString()
        }
        if (value != 0) negative = value < 0
    }

    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (onInfo != null) {
                IconButton(onClick = onInfo) {
                    Icon(Icons.Outlined.Info, "说明", Modifier.size(20.dp), tint = colors.legible(colors.primary))
                }
            }
        }
        if (hint.isNotBlank()) SupportingText(hint, Modifier.fillMaxWidth().padding(top = 4.dp))
        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
        ) {
            if (signed) {
                Box(
                    Modifier.size(48.dp).clip(CircleShape)
                        .background(if (enabled) colors.secondary else colors.surfaceVariant)
                        .then(if (enabled) Modifier.colorEdge(colors.secondary, CircleShape) else Modifier)
                        .semantics { contentDescription = if (negative) "切换为正值" else "切换为负值" }
                        .clickable(enabled = enabled, role = Role.Button) {
                            negative = !negative
                            onValueChange(if (negative) -abs(value) else abs(value))
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        if (negative) "−" else "+", style = MaterialTheme.typography.headlineSmall,
                        color = if (enabled) colors.onSecondaryContainer else colors.onSurfaceVariant
                    )
                }
            }
            val inputShape = MaterialTheme.shapes.small
            BasicTextField(
                value = text,
                onValueChange = { raw ->
                    val digits = raw.filter { it in '0'..'9' }.take(maxDigits)
                    val magnitude = digits.toIntOrNull() ?: 0
                    val next = (if (signed && negative) -magnitude else magnitude).coerceIn(min, max)
                    text = if (digits.isBlank()) "" else abs(next).toString()
                    onValueChange(next)
                },
                modifier = Modifier.weight(1f, fill = false).widthIn(min = 118.dp, max = 190.dp)
                    .background(colors.surfaceVariant, inputShape)
                    .then(if (focused) Modifier.border(1.5.dp, colors.legible(colors.secondary, colors.surfaceVariant), inputShape) else Modifier)
                    .onFocusChanged {
                        if (focused && !it.isFocused) text = abs(value).toString()
                        focused = it.isFocused
                    }
                    .semantics { contentDescription = "$label，单位 $unit" }
                    .padding(horizontal = 8.dp, vertical = 9.dp),
                textStyle = MaterialTheme.typography.headlineMedium.copy(
                    color = if (enabled) colors.onSurface else colors.onSurfaceVariant, textAlign = TextAlign.Center
                ),
                enabled = enabled,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                cursorBrush = SolidColor(colors.legible(colors.secondary, colors.surfaceVariant))
            )
            Text(unit, style = MaterialTheme.typography.titleSmall, color = colors.onSurfaceVariant)
        }
        StepButtons(listOfNotNull(bigStep, smallStep, fineStep), enabled, unit) { delta ->
            focus.clearFocus()
            onValueChange((value.toLong() + delta).coerceIn(min.toLong(), max.toLong()).toInt())
        }
    }
}

/** 正负按钮按精度成组。宽度不足时先分两排，再退到每行一对。 */
@Composable
internal fun StepButtons(
    steps: List<Int>, enabled: Boolean, unit: String,
    durationLabels: Boolean = false, onStep: (Int) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.labelMedium
    val measurer = rememberTextMeasurer()
    val labels = remember(steps, durationLabels) {
        (steps + steps.map { -it }).associateWith { step ->
            val sign = if (step < 0) "−" else "+"
            val amount = abs(step)
            when {
                !durationLabels -> "$sign$amount"
                amount == 1000 -> "${sign}1s"
                else -> "$sign${amount}ms"
            }
        }
    }
    val widest = remember(measurer, style, labels) {
        labels.values.maxOf { measurer.measure(it, style, maxLines = 1).size.width }
    }
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val cell = maxOf(48.dp, with(LocalDensity.current) { widest.toDp() } + 12.dp)
        val negative = steps.map { -it }
        val rows = when {
            maxWidth >= cell * steps.size * 2 -> listOf(negative + steps.reversed())
            maxWidth >= cell * steps.size -> listOf(negative, steps)
            else -> steps.map { listOf(-it, it) }
        }
        Column(Modifier.widthIn(max = maxOf(70.dp, cell) * rows.first().size).fillMaxWidth()) {
            rows.forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { step ->
                        val label = labels.getValue(step)
                        val press = remember(step) { MutableInteractionSource() }
                        Box(
                            Modifier.weight(1f).heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription = if (durationLabels) {
                                        (if (step < 0) "减" else "加") + "${abs(step)} 毫秒"
                                    } else "$label $unit"
                                }
                                .clickable(
                                    interactionSource = press, indication = null,
                                    enabled = enabled, role = Role.Button
                                ) { onStep(step) }
                                .padding(horizontal = 2.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                Modifier.fillMaxWidth()
                                    .background(if (enabled) colors.secondary else colors.surfaceVariant, CircleShape)
                                    .then(if (enabled) Modifier.colorEdge(colors.secondary, CircleShape) else Modifier)
                                    .clip(CircleShape)
                                    .indication(press, ripple(color = colors.onSecondary))
                                    .heightIn(min = 38.dp).padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    label, style = MaterialTheme.typography.labelMedium, softWrap = false, maxLines = 1,
                                    color = if (enabled) colors.onSecondaryContainer else colors.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
