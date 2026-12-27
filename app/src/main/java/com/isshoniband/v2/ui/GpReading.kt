package com.isshoniband.v2.ui

import androidx.compose.runtime.*
import com.isshoniband.v2.gp.*
import com.isshoniband.v2.sync.*
import kotlin.math.roundToInt

internal enum class GpPane { Tracks, Settings, Align, Locate }

internal class GpReading(
    val desk: GpDesk,
    val source: GpSource,
    val notify: (String) -> Unit
) : GpListener {
    val bridge = GpBridge(source.file, this)
    var loaded by mutableStateOf(false)
    var failure by mutableStateOf("")
    var manual by mutableStateOf("")
    var full by mutableStateOf(false)
    var pane by mutableStateOf<GpPane?>(null)
    var view by mutableStateOf(desk.files.options(source.info.id))
    var play by mutableStateOf(GpPlay())
    var browsing by mutableStateOf(false)
    var cursor by mutableDoubleStateOf(0.0)
    var roomPoint by mutableDoubleStateOf(0.0)
    var resume = true
    var pickedBar by mutableIntStateOf(0)
    var pickedBeat by mutableIntStateOf(0)
    var pickedVisit by mutableIntStateOf(0)
    var preview by mutableStateOf<Double?>(null)
    var previewRoom by mutableStateOf<Long?>(null)
    val doc get() = desk.document?.takeIf { it.source.info.id == source.info.id }
    val plan get() = Session.plan.value
    val state get() = Session.state.value
    val grid get() = plan.grid
    val host get() = desk.isRoom && state.role == Role.HOST
    val connected get() = desk.current && state.connected && state.clockReady
    val restricted get() = desk.isRoom && state.practice != null
    val aligned get() = desk.isRoom && doc?.let { it.alignment?.fits(grid, it.course) } == true && manual.isEmpty()
    val syncRunning get() = desk.isRoom && plan.isPlaying
    val canNavigate get() = manual.isEmpty() && loaded
    val canMove get() = canNavigate && !restricted && when {
        play.mode == VideoMode.FREE -> true
        !aligned || !connected -> false
        play.mode == VideoMode.SYNC -> syncRunning
        else -> true
    }

    override fun loaded(chart: GpChart) {
        if (failure.isNotEmpty() || !desk.current) return
        if (!desk.canOpen(source.info.id)) return error("请先暂停再换谱。")
        val previous = desk.document?.source?.info?.id == source.info.id
        val accepted = desk.accept(source, chart)
        val course = accepted.course
        manual = course.warning.orEmpty()
        if (view.track !in chart.tracks.indices) options(view.copy(track = 0))
        loaded = true
        if (!previous && chart.tracks.size > 1) pane = GpPane.Tracks
        if (!desk.isRoom && manual.isEmpty()) play = GpPlay(VideoMode.FREE)
    }

    override fun error(reason: String) {
        if (failure.isNotEmpty()) return
        failure = reason
        loaded = false
        pane = null
        full = false
    }

    override fun missingBar() {
        manual = "这个小节无法精确定位"
        play = GpPlay()
        browsing = true
        full = false
    }

    override fun browse() { browsing = true }
    override fun toggle() { if (loaded) full = !full }
    override fun zoom(value: Int) = options(view.copy(zoom = value))

    fun options(next: GpViewOptions) {
        view = next
        desk.files.options(source.info.id, next)
        bridge.render(next)
        resume = true
    }

    fun follow() {
        browsing = false
        resume = true
    }

    fun gridForScore() = doc!!.let { Grid(beatsPerBar = it.course.meter).withAutoTempo((it.chart.bpm * 100).roundToInt()) }

    private fun base(now: Long): Double {
        val here = plan
        return gpBeat(here.videoTimeUs(now - Session.offsetUs()), here.grid) + (doc?.alignment?.offset ?: 0)
    }

    private fun current(now: Long): Double =
        play.position(if (desk.isRoom) base(now) else 0.0, now, doc!!.chart.bpm)

    fun repaint() {
        val d = doc ?: return
        if (!canNavigate) { bridge.frame(null, false, false); return }
        val now = Clock.nowUs()
        val trackRoom = play.follows
        if (trackRoom && (!aligned || !connected)) {
            resume = true
            if (!connected) browsing = false
            bridge.frame(null, false, false)
            return
        }
        val pos = when {
            previewRoom != null && !syncRunning -> gpBeat(previewRoom!!.toDouble(), grid) + (d.alignment?.offset ?: 0)
            preview != null -> preview!!
            else -> current(now)
        }
        if (play.sinceUs != null && pos >= d.course.length) play = play.copy(sinceUs = null, head = d.course.length.toDouble())
        cursor = pos
        if (desk.isRoom) roomPoint = plan.timelineAtHostUs(now - Session.offsetUs())
        val place = d.course.at(pos)
        bridge.frame(place, !browsing, resume)
        resume = false
    }

    fun switch(mode: VideoMode) {
        if (!canNavigate || mode == play.mode && mode != VideoMode.SYNC) return
        if (restricted && mode != VideoMode.SYNC) { notify("请先关闭循环练习"); return }
        if (!aligned && mode != VideoMode.FREE) { alignAt(); return }
        val pos = if (play.follows && !aligned) 0.0 else current(Clock.nowUs())
        play = play.switch(mode, pos, doc!!.course.length)
        preview = null
        previewRoom = null
        follow()
    }

    fun move(step: BackStep, forward: Boolean) {
        if (!canMove) return
        val now = Clock.nowUs()
        val d = doc ?: return
        val moved = play.step(step, forward, gridForScore(), if (desk.isRoom) base(now) else 0.0,
            now, d.chart.bpm, d.course.length)
        if (moved == null) notify("这一步超出谱面范围") else {
            play = moved
            follow()
        }
    }

    fun togglePlay() {
        val d = doc ?: return
        when (play.mode) {
            VideoMode.SYNC -> if (host && connected && aligned) {
                if (syncRunning) Session.pause() else Session.play()
            }
            VideoMode.BEAT -> if (!play.joined && connected && syncRunning && aligned && !restricted) {
                play = play.enter(base(Clock.nowUs()))
            }
            VideoMode.FREE -> play = play.toggle(Clock.nowUs(), d.chart.bpm, d.course.length)
        }
        follow()
    }

    override fun picked(bar: Int, beat: Int) {
        val d = doc ?: return
        if (full || !canNavigate) { toggle(); return }
        if (bar !in d.chart.bars.indices || beat !in 0 until d.course.meter) return
        if (play.follows && syncRunning) { toggle(); return }
        val visits = d.course.visits.getValue(bar)
        pickedBar = bar
        pickedBeat = beat
        pickedVisit = d.course.at(cursor)?.visit?.takeIf { it in visits } ?: visits.first()
        if (!play.follows) {
            if (visits.size == 1) locate() else pane = GpPane.Locate
        } else pane = GpPane.Align
    }

    fun locate() {
        val d = doc ?: return
        play = play.copy(head = (pickedVisit * d.course.meter + pickedBeat).toDouble(),
            sinceUs = play.sinceUs?.let { Clock.nowUs() })
        pane = null
        follow()
    }

    fun alignAt() {
        val d = doc ?: return
        if (!canNavigate || !desk.isRoom) return
        if (syncRunning) { notify("请等房间暂停后再定位"); return }
        val saved = d.alignment ?: desk.suggested(source.info.id)
        val chosen = if (!play.follows) d.course.at(cursor) else null
        pickedVisit = chosen?.visit ?: saved?.visit?.takeIf { it in d.course.order.indices } ?: 0
        pickedBar = d.course.order[pickedVisit]
        pickedBeat = chosen?.beat?.toInt() ?: saved?.beat?.takeIf { it in 0 until d.course.meter } ?: 0
        pane = GpPane.Align
    }

    fun align(roomBar: Int, roomBeat: Int, adopt: Boolean) {
        val d = doc ?: return
        if (!desk.current || syncRunning || !canNavigate || !desk.isRoom) return
        val offset = d.course.anchor(pickedVisit, pickedBeat, roomBar, roomBeat)
            ?: return notify("请检查小节与拍号")
        if (adopt && state.personal && desk.controller?.loaded == false && state.practice == null) {
            val g = gridForScore()
            Session.setGrid(grid.copy(beatsPerBar = g.beatsPerBar, bpm = g.bpm, autoBpmCenti = g.autoBpmCenti))
        }
        if (grid.beatsPerBar != d.course.meter) return notify("请先核对排练房每小节拍数")
        desk.align(GpAlignment(offset, grid.beatsPerBar, grid.effectiveBpm, pickedVisit, pickedBeat))
        desk.refresh(grid)
        play = GpPlay()
        pane = null
        follow()
        if (offset < 0 && !plan.isPlaying) bridge.reveal(0)
    }
}
