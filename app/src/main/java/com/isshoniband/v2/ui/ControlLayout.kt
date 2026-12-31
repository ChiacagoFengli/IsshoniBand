package com.isshoniband.v2.ui

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.max

internal enum class ControlGroup(val title: String) {
    PULSE("房间拍点"), MODE("播放模式"), KEYS("播放与进退拍"), TIME("时间与偏移"), ACTIONS("书签与退出")
}

/** x / y 是组左上角在可移动范围内的比例。未移动过的组采用自适应排版。 */
@Serializable
internal data class Placement(
    val x: Float = -1f, val y: Float = -1f, val size: Int = 100, val opacity: Int = 100
) {
    val scale get() = size / 100f
    fun valid() = size in 75..140 && opacity in 35..100 &&
        ((x == -1f && y == -1f) || (x in 0f..1f && y in 0f..1f))
}

@Serializable
internal data class ControlLayout(
    val groups: Map<ControlGroup, Placement> = emptyMap(),
    val showPulse: Boolean = true
) {
    operator fun get(group: ControlGroup) = groups[group] ?: Placement()
    fun change(group: ControlGroup, p: Placement) = copy(groups = groups + (group to p))
    fun encode() = Json.encodeToString(this)

    companion object {
        fun read(text: String?): ControlLayout {
            if (text.isNullOrEmpty()) return ControlLayout()
            return runCatching { Json.decodeFromString<ControlLayout>(text) }.getOrNull()
                ?.takeIf { it.groups.values.all(Placement::valid) } ?: ControlLayout()
        }
    }
}

internal data class ControlBox(val x: Float, val y: Float, val w: Float, val h: Float) {
    val right get() = x + w
    val bottom get() = y + h
    fun overlaps(other: ControlBox) = x < other.right + 2 && right + 2 > other.x &&
        y < other.bottom + 2 && bottom + 2 > other.y
    fun at(left: Float, top: Float, width: Float, height: Float) = copy(
        x = left.coerceIn(0f, max(0f, width - w)), y = top.coerceIn(0f, max(0f, height - h)))
    fun place(p: Placement, width: Float, height: Float) = p.copy(
        x = (x / max(1f, width - w)).coerceIn(0f, 1f),
        y = (y / max(1f, height - h)).coerceIn(0f, 1f))
}

internal data class ControlGeometry(
    val width: Float, val height: Float, val layout: ControlLayout,
    val boxes: Map<ControlGroup, ControlBox>, val split: Boolean
) {
    fun conflict(group: ControlGroup, box: ControlBox) =
        box.x < 0f || box.y < 0f || box.right > width + .01f || box.bottom > height + .01f ||
            boxes.any { (g, other) -> g != group && box.overlaps(other) }

    val valid get() = boxes.all { (group, box) -> !conflict(group, box) }

    /** 位置相对于安全区域，旋转、系统手势边和刘海不计入保存的坐标。 */
    fun freeze(): ControlLayout = layout.copy(groups = boxes.mapValues { (g, b) ->
        b.place(layout[g], width, height)
    })

    /** 优先右上，沿实际控件边缘找空位，不让临时状态挤动演出键。 */
    fun notice(visible: Set<ControlGroup>, extra: ControlBox? = null): ControlBox? {
        val busy = boxes.filterKeys { it in visible }.values + listOfNotNull(extra)
        for (w in listOf(250f, 198f, 150f)) {
            if (w > width) continue
            val xs = listOf(width - w, (width - w) / 2, 0f) + busy.flatMap { listOf(it.x - 4 - w, it.right + 4) }
            val ys = listOf(0f) + busy.map { it.bottom + 4 }.sorted()
            for (y in ys) for (x in xs) {
                val box = ControlBox(x, y, w, 52f)
                if (x >= 0 && box.right <= width && box.bottom <= height && busy.none(box::overlaps)) return box
            }
        }
        return null
    }
}

/** 所有尺寸以 dp 计算，用七键的宽度留位。切换到单拍时省略的键不会推移中心播放键。 */
internal fun arrangeControls(w: Float, h: Float, layout: ControlLayout, video: Boolean = false): ControlGeometry {
    val pulse = ControlGroup.PULSE
    val mode = ControlGroup.MODE
    val keys = ControlGroup.KEYS
    val time = ControlGroup.TIME
    val actions = ControlGroup.ACTIONS
    // 矮窗口优先缩减组间空白，保留按键热区和两行状态的位置。
    val compact = h < 336f
    val gap = when {
        video && h < 280f -> 3f
        compact -> 4f
        else -> 6f
    }
    fun unit(group: ControlGroup) = max(1f, layout[group].scale)
    fun box(width: Float, height: Float) = ControlBox(0f, 0f, width, height)
    // 视频操作板本身和按键同高，上下各让出的外边距才是实际看到的间距。
    val barHeight = if (video) 48f else if (compact) 52f else 56f
    val split = !video && w < 344f * unit(keys)
    val keysWidth = if (video) minOf(344f * unit(keys), w) else (if (split) 200f else 344f) * unit(keys)
    val boxes = mutableMapOf(
        pulse to box(176f * layout[pulse].scale, 48f * layout[pulse].scale),
        mode to box((if (w < 266f) 150f else 156f) * unit(mode),
            (if (video) barHeight else if (compact) 52f else 54f) * unit(mode)),
        keys to box(keysWidth,
            (barHeight + if (split) 48f else 0f) * unit(keys)),
        time to box(minOf(w, 308f * unit(time)), (if (compact) 52f else 54f) * unit(time)),
        actions to box(104f * unit(actions), barHeight * unit(actions))
    )
    fun width(row: List<ControlGroup>) =
        row.sumOf { boxes.getValue(it).w.toDouble() }.toFloat() + (row.size - 1) * gap
    val rows = when {
        video && w >= keysWidth + 2 * width(listOf(time, actions)) + 2 * gap ->
            listOf(listOf(mode, keys, time, actions))
        !video && width(listOf(mode, time, keys, actions)) <= w -> listOf(listOf(mode, time, keys, actions))
        video && w >= keysWidth + 2 * (max(boxes.getValue(mode).w, boxes.getValue(actions).w) + gap) ->
            listOf(listOf(mode, keys, actions), listOf(time))
        video && keysWidth + 2 * (boxes.getValue(actions).w + gap) <= w && width(listOf(mode, time)) <= w ->
            listOf(listOf(keys, actions), listOf(mode, time))
        !video && width(listOf(mode, keys, actions)) <= w -> listOf(listOf(mode, keys, actions), listOf(time))
        !video && width(listOf(keys, actions)) <= w && width(listOf(mode, time)) <= w ->
            listOf(listOf(keys, actions), listOf(mode, time))
        width(listOf(mode, actions)) <= w -> listOf(listOf(mode, actions), listOf(keys), listOf(time))
        else -> listOf(listOf(actions), listOf(keys), listOf(mode), listOf(time))
    }
    var bottom = h
    for (row in rows) {
        var x = (w - width(row)) / 2
        val rowHeight = row.maxOf { boxes.getValue(it).h }
        for (g in row) {
            val b = boxes.getValue(g)
            val edge = (w - keysWidth) / 2
            val left = when {
                !video -> x
                g == mode && keys in row -> 0f
                g == keys -> edge
                g == time && keys in row -> w - boxes.getValue(actions).w - gap - b.w
                else -> x
            }
            boxes[g] = if (g == actions) b.copy(x = w - b.w, y = h - b.h)
            else if (video && bottom == h) b.copy(x = left, y = h - b.h)
            else b.copy(x = left, y = bottom - (rowHeight + b.h) / 2)
            x += b.w + gap
        }
        bottom -= rowHeight + gap
    }
    for (g in ControlGroup.entries) {
        val p = layout[g]
        val b = boxes.getValue(g)
        if (p.x >= 0 && p.y >= 0) boxes[g] = b.at((w - b.w) * p.x, (h - b.h) * p.y, w, h)
    }
    if (video && layout[pulse].x < 0f) {
        val b = boxes.getValue(pulse)
        val key = boxes.getValue(keys)
        boxes[pulse] = b.at(key.x + (key.w - b.w) / 2f, 0f, w, h)
    }
    return ControlGeometry(w, h, layout, boxes, split)
}

internal const val RoomStripSpace = 52f
internal data class RoomStrip(val box: ControlBox, val cell: Float)

/** 共用七个格位，回到开头和“全队”占两端。单拍时两排一起省略 ±1 小节。 */
internal fun ControlGeometry.roomStrip(): RoomStrip {
    val keys = boxes.getValue(ControlGroup.KEYS)
    val factor = max(1f, layout[ControlGroup.KEYS].scale)
    return RoomStrip(keys.copy(y = 0f, h = 48f), videoKeyWidth(keys.w / factor) * factor)
}

internal fun videoKeyWidth(width: Float) = ((width - 8f) / 7f).coerceIn(1f, 48f)

/** 分屏使原布局放不下时仅临时用默认布局，不写回用户偏好。 */
internal fun safeControls(w: Float, h: Float, layout: ControlLayout, video: Boolean = false): ControlGeometry {
    val proposed = arrangeControls(w, h, layout, video)
    if (proposed.valid) return proposed
    return arrangeControls(w, h, ControlLayout(showPulse = layout.showPulse), video)
}

/** 谱面没有视频黑边。优先将当前谱行留在常显控件之间最大的连续空白区域内。 */
internal data class PageInsets(val top: Float = 0f, val bottom: Float = 0f)

internal fun ControlGeometry.pageInsets(permanent: Boolean, preview: Boolean): PageInsets {
    if (!valid) return PageInsets()
    val bands = boxes.filterKeys { group ->
        when (group) {
            ControlGroup.PULSE -> layout.showPulse && !preview
            ControlGroup.MODE -> permanent && !preview
            else -> permanent
        }
    }.values.sortedBy { it.y }
    var from = 0f
    var best = PageInsets()
    var bestHeight = 0f
    fun gap(until: Float) {
        if (until - from > bestHeight) {
            bestHeight = until - from
            best = PageInsets(from, height - until)
        }
    }
    for (box in bands) {
        gap(box.y)
        from = max(from, box.bottom)
    }
    gap(height)
    // Arbitrarily edited layouts may not leave a useful horizontal strip.
    return if (bestHeight >= 105f && bestHeight >= height * .28f) best else PageInsets()
}
