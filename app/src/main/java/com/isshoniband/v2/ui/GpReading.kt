package com.isshoniband.v2.ui

import androidx.compose.runtime.*
import com.isshoniband.v2.gp.*
import com.isshoniband.v2.sync.*
import kotlin.math.floor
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
    var requestMenu by mutableIntStateOf(0)
    var pane by mutableStateOf<GpPane?>(null)
    var view by mutableStateOf(desk.files.options(source.info.id))
    var local by mutableStateOf<IndependentVideo?>(null)
        private set
    val mode get() = local?.mode ?: VideoMode.SYNC
    val follows get() = local == null || local?.following == true
    val clock = mutableDoubleStateOf(0.0)
    val display = mutableDoubleStateOf(0.0)
    val fileClock = mutableDoubleStateOf(0.0)
    var clockMap by mutableStateOf<GpTimeline?>(null)
        private set
    var scrub: RoomScrub? = null
    var browsing by mutableStateOf(false)
    var cursor by mutableDoubleStateOf(0.0)
    var resume = true
    var pickedBar by mutableIntStateOf(0)
    var pickedBeat by mutableIntStateOf(0)
    var pickedVisit by mutableIntStateOf(0)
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
        mode == VideoMode.FREE -> true
        !aligned || !connected -> false
        mode == VideoMode.SYNC -> syncRunning
        else -> true
    }

    override fun loaded(chart: GpChart) {
        if (failure.isNotEmpty() || !desk.current) return
        if (!desk.canOpen(source.info.id)) return error("请先暂停再换谱。")
        val previous = desk.files.hasOptions(source.info.id)
        val accepted = desk.accept(source, chart)
        val course = accepted.course
        manual = course.warning.orEmpty()
        bridge.course(course)
        if (view.track !in chart.tracks.indices) options(view.copy(track = 0))
        loaded = true
        val locate = desk.locateOnOpen
        desk.locateOnOpen = false
        if (!locate && !previous && chart.tracks.size > 1) pane = GpPane.Tracks
        if (canNavigate) {
            rebuild()
            if (!desk.isRoom) local = IndependentVideo(RoomPlan(grid = gridForScore()), clockMap!!.durationUs)
            else if (locate) { requestMenu++; alignAt() }
        }
    }

    fun rebuild() {
        val d = doc ?: return
        if (!canNavigate) return
        val offset = if (aligned) d.alignment!!.offset else 0.0
        val source = gridForScore()
        if (clockMap?.offset != offset || clockMap?.source != source)
            clockMap = GpTimeline(source, d.course, offset)
        resume = true
    }

    override fun error(reason: String) {
        if (failure.isNotEmpty()) return
        failure = reason
        loaded = false
        pane = null
        requestMenu++
    }

    override fun missingBar() {
        manual = "这个小节无法精确定位"
        local = null
        browsing = true
        requestMenu++
    }

    override fun browse() { browsing = true }
    // 全屏的轻点由 ScoreViewer 统一处理，分栏下点空白不切屏。
    override fun toggle() = Unit
    override fun zoom(value: Int) = options(view.copy(zoom = value))

    fun zoomAt(value: Int, x: Float, y: Float) = options(view.copy(zoom = value), x, y)

    fun options(next: GpViewOptions, focusX: Float = .5f, focusY: Float = .5f) {
        view = next
        desk.files.options(source.info.id, next)
        bridge.render(next, focusX, focusY)
        resume = true
    }

    fun follow() {
        browsing = false
        resume = true
    }

    fun gridForScore() = doc!!.let { Grid(beatsPerBar = it.course.meter).withAutoTempo((it.chart.bpm * 100).roundToInt()) }

    private fun offsetUs() = if (desk.isRoom) Session.offsetUs() else 0.0

    fun roomChanged(next: RoomPlan) {
        if (!desk.isRoom || !desk.current || !canNavigate) return
        if (restricted || next.loop != null || !aligned && mode == VideoMode.BEAT) local = null
        else local = local?.roomChanged(next)
        rebuild()
        if (next.isPlaying && pane == GpPane.Align) pane = null
    }

    fun repaint() {
        val d = doc ?: return
        val map = clockMap
        if (!canNavigate || map == null) { bridge.frame(null, false, false); return }
        val now = Clock.nowUs()
        val room = plan
        val latency = offsetUs()
        val time = room.videoTimeUs(now - latency)
        clock.doubleValue = room.timelineAtHostUs(now - latency)
        display.doubleValue = time
        if (follows && (!aligned || !connected)) {
            resume = true
            bridge.frame(null, false, false)
            return
        }
        val video = local
        val preview = scrub?.preview
        val pos = if (follows) {
            val here = if (video == null && !room.isPlaying) preview?.toDouble() ?: time else time
            map.position(here, room.grid, video?.diff ?: 0L).also {
                fileClock.doubleValue = (it * map.source.beatUs).coerceIn(0.0, map.durationUs.toDouble())
            }
        } else {
            val fileUs = preview ?: video!!.head(now, room, latency)
            fileClock.doubleValue = fileUs.toDouble()
            if (preview == null && video!!.playing && fileUs >= map.durationUs) local = video.seek(map.durationUs)
            map.filePosition(fileUs.toDouble())
        }
        cursor = pos
        val turn = if (follows) room.turnAt(now - latency) else 0L
        val beatUs = when {
            preview != null -> 0.0
            follows && room.isPlaying && clock.doubleValue >= room.musicEntry(turn) -> 60e6 / room.grid.speedAt(room.grid.beatIndexAtOrBefore(clock.doubleValue))
            !follows && video?.playing == true -> map.source.beatUs
            else -> 0.0
        }
        bridge.frame(d.course.at(pos), !browsing, resume, beatUs, waiting = pos < 0,
            cycle = if (follows) map.cycle(room, video?.diff ?: 0L) else null, hasLooped = turn > 0)
        resume = false
    }

    private fun publish(next: IndependentVideo?) {
        local = next
        scrub = null
        follow()
        repaint()
    }

    fun switch(next: VideoMode) {
        if (!canNavigate || next == mode || !desk.isRoom || !desk.current) return
        if (restricted && next != VideoMode.SYNC) return notify("请先关闭循环练习")
        if (!aligned && next != VideoMode.FREE) { alignAt(); return }
        if (next == VideoMode.SYNC) { publish(null); return }
        if (next == VideoMode.BEAT && !connected) return notify("请等房间重新同步")
        val now = Clock.nowUs()
        val room = plan
        val map = clockMap ?: return
        val current = local ?: if (aligned) map.detach(room, now, offsetUs())
            else IndependentVideo(RoomPlan(grid = map.grid), map.durationUs)
        publish(current.switchTo(next, now, room, offsetUs(), fromSync = local == null && aligned))
    }

    fun move(step: BackStep, forward: Boolean) {
        if (!canMove || !desk.current) return
        val now = Clock.nowUs()
        val room = plan
        val latency = offsetUs()
        val map = clockMap ?: return
        val next = local?.move(step, forward, now, 0, room, latency)
            ?: map.detach(room, now, latency).rescue(step, forward, now, room, latency)
        if (next == null || next == local) notify("这一步超出谱面范围")
        else publish(next)
    }

    fun togglePlay() {
        if (!canNavigate || !desk.current) return
        val video = local
        if (video == null) {
            if (host && connected && aligned) {
                if (syncRunning) Session.pause() else Session.play()
            }
            follow()
        } else if (video.mode == VideoMode.FREE || !video.following && connected && syncRunning && aligned && !restricted) {
            publish(video.toggle(Clock.nowUs(), 0, plan, offsetUs()))
        }
    }

    fun currentFileUs() = local?.head(Clock.nowUs(), plan, offsetUs())

    fun seekFile(us: Long, drag: Boolean = false) {
        val video = local ?: return
        if (!desk.current || !canNavigate || drag && video.mode != VideoMode.FREE) return
        val now = Clock.nowUs()
        publish(if (drag) video.seek(us, video.playing, now) else video.jump(us, plan, now, offsetUs()))
    }

    override fun picked(bar: Int, beat: Int, visit: Int) {
        val d = doc ?: return
        if (!canNavigate) return
        if (!d.course.hasBeat(bar, beat)) return
        if (follows && syncRunning) return
        val visits = d.course.visits.getValue(bar)
        pickedBar = bar
        pickedBeat = beat
        pickedVisit = visit.takeIf { it in visits }
            ?: d.course.at(cursor)?.visit?.takeIf { it in visits } ?: visits.first()
        if (!follows) {
            if (visits.size == 1) locate() else pane = GpPane.Locate
        } else pane = GpPane.Align
    }

    fun locate() {
        val d = doc ?: return
        val position = d.course.point(pickedVisit, pickedBeat) ?: return
        seekFile(floor(position * gridForScore().beatUs).toLong())
        pane = null
        follow()
    }

    fun alignAt() {
        val d = doc ?: return
        if (!canNavigate || !desk.isRoom) return
        if (syncRunning) { notify("请等房间暂停后再定位"); return }
        val saved = d.alignment ?: desk.suggested(source.info.id)
        val chosen = if (!follows) d.course.at(cursor) else null
        pickedVisit = chosen?.visit ?: saved?.visit?.takeIf { it in d.course.order.indices } ?: 0
        pickedBar = d.course.order[pickedVisit]
        pickedBeat = chosen?.printedBeat ?: saved?.beat?.takeIf { d.course.hasBeat(pickedBar, it) } ?: 0
        pane = GpPane.Align
    }

    fun align(roomBar: Int, roomBeat: Int, adopt: Boolean) {
        val d = doc ?: return
        if (!desk.current || syncRunning || !canNavigate || !desk.isRoom) return
        val useOriginal = adopt && state.personal && desk.controller?.loaded == false && state.practice == null
        val roomMeter = if (useOriginal && !d.course.continuous) d.course.meter else grid.beatsPerBar
        val offset = (if (grid.arrangement != null && !useOriginal) {
            if (roomBeat !in 1..grid.countAt(grid.firstOf(roomBar.toLong()))) return notify("请核对该小节的拍数")
            d.course.point(pickedVisit, pickedBeat)?.minus(grid.firstOf(roomBar.toLong()) + roomBeat - 1)
        } else d.course.anchor(pickedVisit, pickedBeat, roomBar, roomBeat, roomMeter))
            ?: return notify("请检查小节与拍号")
        if (useOriginal) {
            val g = gridForScore()
            Session.setGrid(grid.copy(beatsPerBar = roomMeter, bpm = g.bpm, autoBpmCenti = g.autoBpmCenti))
        }
        if (grid.beatsPerBar != roomMeter) return notify("请先核对排练房每小节拍数")
        desk.align(GpAlignment(offset, grid.beatsPerBar, grid.effectiveBpm, pickedVisit, pickedBeat))
        desk.refresh(grid)
        resetSync()
        pane = null
        if (offset < 0 && !plan.isPlaying) bridge.reveal(0)
    }

    fun resetSync() {
        rebuild()
        publish(null)
    }
}
