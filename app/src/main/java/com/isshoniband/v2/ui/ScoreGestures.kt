package com.isshoniband.v2.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

enum class ScoreGesture(val label: String) {
    TWO_DOWN("双指下滑"), TWO_UP("双指上滑"), TWO_TAP("双指轻点"),
    LONG_PRESS("单指长按"), THREE_TAP("三指轻点"), THREE_DOWN("三指下滑")
}

internal fun scoreGesture(
    movements: Collection<Offset>, maxTravel: Float, durationMs: Long,
    slop: Float, swipe: Float, longPressMs: Long
): ScoreGesture? {
    val fingers = movements.size
    if (maxTravel <= slop) {
        if (fingers == 1 && durationMs >= longPressMs) return ScoreGesture.LONG_PRESS
        if (durationMs <= 300) return when (fingers) {
            2 -> ScoreGesture.TWO_TAP
            3 -> ScoreGesture.THREE_TAP
            else -> null
        }
    }
    if (movements.all { it.y >= swipe && it.y > abs(it.x) }) {
        if (fingers == 2) return ScoreGesture.TWO_DOWN
        if (fingers == 3) return ScoreGesture.THREE_DOWN
    }
    if (fingers == 2 && movements.all { -it.y >= swipe && -it.y > abs(it.x) })
        return ScoreGesture.TWO_UP
    return null
}

internal fun Modifier.scoreInput(
    gestures: Set<ScoreGesture>, onTap: () -> Unit, page: GpReading? = null,
    onGesture: (ScoreGesture) -> Unit
) = pointerInput(gestures, page) {
    val enabled = gestures
    val edge = 24.dp.toPx()
    val swipe = 44.dp.toPx()
    val slop = viewConfiguration.touchSlop
    val hold = viewConfiguration.longPressTimeoutMillis
    awaitEachGesture {
        val first = awaitFirstDown()
        fun inside(p: Offset) = p.x in edge..(size.width - edge) &&
            p.y in edge..(size.height - edge)
        val inBounds = inside(first.position)
        val start = mutableMapOf(first.id to first.position)
        val moves = mutableMapOf(first.id to Offset.Zero)
        var travel = 0f
        var elapsed = 0L
        var lifted = false
        var panning = false
        var scale = 1f
        var zooming = false
        val initialZoom = page?.view?.zoom ?: 100
        while (true) {
            val event = if (start.size == 1 && travel <= slop && inBounds && ScoreGesture.LONG_PRESS in enabled)
                withTimeoutOrNull((hold - elapsed).coerceAtLeast(1L)) { awaitPointerEvent() }
            else awaitPointerEvent()
            if (event == null) {
                onGesture(ScoreGesture.LONG_PRESS)
                break
            }
            for (change in event.changes) {
                elapsed = maxOf(elapsed, change.uptimeMillis - first.uptimeMillis)
                if (change.isConsumed) return@awaitEachGesture
                if (change.id !in start) {
                    if (lifted || start.size >= 3 || !inside(change.position) || elapsed > 220)
                        return@awaitEachGesture
                    start[change.id] = change.position
                }
                if (!change.pressed) lifted = true
                val delta = change.position - start.getValue(change.id)
                moves[change.id] = delta
                travel = maxOf(travel, delta.getDistance())
                change.consume()
            }
            if (page != null && start.size == 1 && travel > slop) {
                val change = event.changes.first()
                val pan = if (panning) change.position - change.previousPosition else change.position - first.position
                panning = true
                page.browse()
                page.bridge.scrollBy(-pan.x, -pan.y)
            }
            if (page != null && start.size == 2 && !lifted) {
                val a = start.keys.first()
                val b = start.keys.last()
                val before = start.getValue(a) - start.getValue(b)
                val after = before + moves.getValue(a) - moves.getValue(b)
                val initial = before.getDistance()
                // 两指同向滑动保留给菜单。先开始捏合时，后续的平移不能触发菜单。
                val spread = abs(after.getDistance() - initial)
                val drift = (moves.getValue(a) + moves.getValue(b)).getDistance() * .5f
                if (initial > slop * 2 && (zooming || spread > slop * 2 && spread > drift)) {
                    zooming = true
                    scale = after.getDistance() / initial
                }
            }
            val hit = scoreGesture(moves.values, travel, elapsed, slop, swipe, hold)
            val ended = event.changes.none { it.pressed }
            if (zooming && start.size == 2) {
                if (!ended) continue
                if (abs(scale - 1f) > .025f) {
                    val mid = (start.values.first() + start.values.last()) * .5f
                    page?.zoomAt((initialZoom * scale).toInt().coerceIn(55, 180),
                        (mid.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f),
                        (mid.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f))
                }
                break
            }
            if (ended && start.size == 1 && travel <= slop && elapsed < hold) {
                onTap()
                break
            }
            if (inBounds && hit != null && hit in enabled &&
                (ended || (hit != ScoreGesture.TWO_TAP && hit != ScoreGesture.THREE_TAP))) {
                onGesture(hit)
                break
            }
            if (ended) break
        }
    }
}
