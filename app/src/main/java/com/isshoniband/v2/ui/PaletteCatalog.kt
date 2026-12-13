package com.isshoniband.v2.ui

import androidx.compose.ui.graphics.Color

/** 色卡、预览和实际控件共用同一对原色，主题只改变周围的中性色。 */
data class Palette(
    val id: String,
    val label: String,
    val swatch: Color,
    val companion: Color,
    val secondaryName: String? = null,
    val allowSecondSolo: Boolean = false
)

internal data class SwatchRow(val legacy: Palette, val shades: List<Palette>)

private data class Paint(val name: String, val rgb: Int, val paired: Paint? = null)

private fun rgb(value: Int) = Color(0xFF000000L or value.toLong())

private fun palette(id: String, paint: Paint, accent: Int) =
    Palette(id, paint.name, rgb(paint.rgb), rgb(accent))

/** 方块只为兼容旧 ID 保留。新色卡与实际主题共用同一对原色。 */
private fun row(key: String, group: Paint, legacyAccent: Int, vararg shades: Paint) = SwatchRow(
    legacy = palette(key, group, legacyAccent),
    shades = shades.mapIndexed { index, member ->
        val partner = member.paired ?: group
        palette("${key}_${index + 1}", member, partner.rgb).copy(
            secondaryName = partner.name, allowSecondSolo = member.paired != null
        )
    }
)

private val sky = Paint("浅天蓝", 0x77BBDD)
private val butter = Paint("奶油黄", 0xFFDD88)
private val iris = Paint("鸢尾紫", 0x7777AA)
private val ochre = Paint("麦穗金", 0xBB9955)
private val sage = Paint("鼠尾草绿", 0x779977)
private val cornflower = Paint("矢车菊蓝", 0x7799CC)
private val cocoa = Paint("巧克力棕", 0x884B34)

internal val SwatchRows = listOf(
    row("g01", Paint("玫红", 0xFF3377), 0x0077DD,
        Paint("朱橙", 0xFF5522), Paint("湖蓝", 0x0077DD), Paint("桃粉", 0xFF55BB),
        Paint("金黄", 0xFFCC11), Paint("浅紫", 0xAA66DD)),
    row("g02", Paint("绯红", 0xEE3344), 0x00CCAA,
        Paint("正红", 0xEE0022), Paint("碧绿", 0x00CCAA), Paint("珊瑚粉", 0xFF9999),
        Paint("胭脂红", 0xBB0033), Paint("淡黄", 0xFFEE88)),
    row("g03", Paint("薄荷绿", 0x33DDAA), 0xFF88BB,
        Paint("樱桃粉", 0xFF88BB), Paint("水蓝", 0x55DDEE), Paint("香草黄", 0xFFEEAA),
        Paint("嫩绿", 0x99DD88), Paint("丁香紫", 0xDDBBFF)),
    row("g04", Paint("群青", 0x3344AA), 0xDD0088,
        Paint("紫罗兰", 0x881188), Paint("孔雀蓝", 0x00AABB), Paint("朱红", 0xDD2200),
        Paint("品红", 0xDD0088), Paint("珍珠灰", 0xBBBBBB)),
    row("g05", Paint("向日葵黄", 0xFFDD00), 0x006699,
        Paint("柠檬黄", 0xFFEE22), Paint("兰紫", 0xAA33CC), Paint("橘黄", 0xFF9922),
        Paint("冰蓝", 0x44DDFF), Paint("深蓝", 0x006699, Paint("玫粉", 0xDD33CC))),
    row("g06", Paint("晴空蓝", 0x33AAFF), 0xEE7788,
        Paint("蓝紫", 0x6677CC), Paint("石榴红", 0xEE6666), Paint("柿子橙", 0xEE7744),
        Paint("蔷薇粉", 0xEE7788), Paint("松绿", 0x669988)),
    row("g07", Paint("青碧", 0x22CCCC), 0xCC0000,
        Paint("深红", 0xCC0000), Paint("青柠绿", 0xAAEE22), Paint("蜂蜜黄", 0xEEBB44),
        Paint("浅玫粉", 0xFF99BB), Paint("电光蓝", 0x3FB8FF)),
    row("g08", Paint("海青蓝", 0x3388BB), 0xFFD52B,
        sky, Paint("西瓜粉", 0xFF8899), Paint("草绿", 0x77DD77),
        butter, iris),
    row("g09", Paint("勃艮第红", 0x881144), 0xBB9955,
        ochre, sage, Paint("墨蓝", 0x335566), Paint("桑葚紫", 0xAA4477), cornflower),
    row("g10", Paint("珊瑚红", 0xFF7788), 0x4477CC,
        Paint("鲜黄", 0xFFEE55), Paint("水粉", 0xFFBBCC), Paint("钴蓝", 0x4477CC),
        Paint("藤紫", 0x9977CC), Paint("莓红", 0xEE5577)),
    // 显示顺序与持久化 ID 分开，调整位置时保留旧选择。
    row("g12", Paint("浅青瓷", 0x90D6D8), 0x7777AA, sky, sage, butter, iris, cornflower),
    row("g11", Paint("黄绿", 0xBBFF77), 0xBB9955, ochre, cocoa)
)

internal const val PaletteColumns = 5

internal val ClassicPalettes = listOf(
    Palette("ocean", "海蓝", Color(0xFF89C9FF), Color(0xFF74E4DF)),
    Palette("mint", "薄荷青", Color(0xFF77E8BE), Color(0xFFC3B2FF)),
    Palette("amber", "琥珀", Color(0xFFFFD26F), Color(0xFFFFAD91)),
    Palette("sakura", "樱花粉", Color(0xFFFFB1CF), Color(0xFFFFCEA3)),
    Palette("violet", "紫罗兰", Color(0xFFBCABFF), Color(0xFFF6ACDA))
)

// 已保存的旧配色仍可用于整个应用，但不再占用选择器的位置。
private val retiredClassics = listOf(
    Palette("slate", "石墨", Color(0xFFCCD3DD), Color(0xFF93CBF5)),
    Palette("wine", "酒红", Color(0xFFFF9DAD), Color(0xFFC9B8FA)),
    Palette("lime", "青柠", Color(0xFFCEEB78), Color(0xFF80DEB2))
)

internal val DefaultPalette = ClassicPalettes.first()
private val palettesById = (ClassicPalettes + retiredClassics +
    SwatchRows.flatMap { listOf(it.legacy) + it.shades }).associateBy { it.id }

fun paletteById(id: String): Palette = palettesById[id] ?: DefaultPalette

/** 顺序也用于读取旧档位。新搭配只追加到原有档位末尾。 */
private fun Palette.variations(): List<Palette> {
    val first = label
    val second = secondaryName
    val original = if (second == null) this else copy(label = "${first}和${second}")
    val flipped = copy(
        label = if (second == null) "${first}，主副色互换" else "${second}和${first}",
        swatch = companion, companion = swatch
    )
    if (second == null) return listOf(original, flipped)
    fun Palette.solo(name: String) = copy(
        label = "${name}单色", companion = swatch
    )
    return buildList {
        add(original)
        add(flipped)
        add(original.solo(first))
        if (allowSecondSolo) {
            add(flipped.solo(second))
            // 保持前四档编号不变，追加两档。组色沿用本排定义，调色时一起更新。
            val group = SwatchRows.first { row -> row.shades.any { it.id == id } }.legacy
            fun Palette.withGroup(name: String) = copy(
                label = "${name}和${group.label}", companion = group.swatch,
                secondaryName = group.label
            )
            add(flipped.withGroup(second))
            add(original.withGroup(first))
        }
    }
}

private val variationsById = palettesById.mapValues { it.value.variations() }

/** 只有当前色卡拥有档位。换选时，整排未选色卡都显示原始双色。 */
@ConsistentCopyVisibility
internal data class PaletteSelection private constructor(
    val id: String,
    private val position: Int
) {
    fun show(base: Palette): Palette =
        variationsById.getValue(base.id)[if (base.id == id) position else 0]

    val current: Palette get() = show(paletteById(id))

    fun options(key: String): List<Palette> = variationsById[key].orEmpty()

    fun choose(key: String, position: Int): PaletteSelection =
        if (position in options(key).indices) PaletteSelection(key, position) else this

    fun tap(key: String): PaletteSelection {
        val options = variationsById[key] ?: return this
        return PaletteSelection(key, if (key == id) (position + 1) % options.size else 0)
    }

    // 沿用 3.1.1 的存储格式，默认档无需额外记录。
    fun savedPositions(): Set<String> = if (position == 0) emptySet() else setOf("$id:$position")

    companion object {
        fun restore(id: String = "", saved: Set<String> = emptySet()): PaletteSelection {
            val options = variationsById[id] ?: return PaletteSelection(DefaultPalette.id, 0)
            val index = (1..options.lastIndex).firstOrNull { "$id:$it" in saved } ?: 0
            return PaletteSelection(id, index)
        }
    }
}
