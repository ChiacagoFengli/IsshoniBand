package com.isshoniband.v2.rehearsal

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.isshoniband.v2.audio.Gain
import com.isshoniband.v2.audio.TrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.isshoniband.v2.audio.HapticScheduler
import com.isshoniband.v2.audio.RehearsalPlayer
import com.isshoniband.v2.prefs.LocalPrefs
import com.isshoniband.v2.sync.Clock
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.ScorePoint
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.sync.RoomPlan
import com.isshoniband.v2.sync.Session
import java.io.File

/**
 * 排练房里「本机」这一侧的全部状态与逻辑（界面只负责显示和转发点击）。
 *
 * - 持有本机唯一的 [RehearsalPlayer]（音乐 + 节拍器）和 [HapticScheduler]（震动）；
 * - 把 Session 的房间计划和时钟偏移交给它们（实现 [RehearsalPlayer.TimeBase]）；
 * - 管理本机参数：音量 / 增益 / 静音、延迟补偿、乐谱定位、震动，改了立即生效并持久化；
 * - 负责把本机分轨信息（名字、在时间轴上的结束位置）上报给房间。
 *
 * 生命周期：进房 [start]，离房 [release]。
 */
class RoomController(context: Context) : RehearsalPlayer.TimeBase {

    private val prefs = LocalPrefs(context)
    private val store = PresetStore(context)
    val player = RehearsalPlayer()
    val haptics = HapticScheduler(context)

    // ---------- 分轨 ----------
    private val imports = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loadId = 0
    var loading by mutableStateOf(false)
        private set
    var trackFile by mutableStateOf<File?>(null)
        private set
    var hasVideo by mutableStateOf(false)
        private set
    var videoMuted by mutableStateOf(false)
        private set
    val trackMuted: Boolean get() = musicMuted || (hasVideo && videoMuted)

    fun muteVideo(mute: Boolean) {
        videoMuted = mute
        applyAll()
    }

    var fileName by mutableStateOf("")
        private set
    var loaded by mutableStateOf(false)
        private set
    var trackDurationUs by mutableLongStateOf(0L)
        private set
    var errorText by mutableStateOf("")

    // ---------- 本机参数 ----------
    var audioOffsetMs by mutableIntStateOf(prefs.audioOffsetMs)
        private set
    // null 表示使用默认的 0 秒 = 第 1 小节第 1 拍，直接可以播放。
    var savedPoint by mutableStateOf<ScorePoint?>(null)
        private set
    val scorePoint get() = savedPoint ?: ScorePoint()
    var trackOffsetUs by mutableLongStateOf(0L)
        private set
    var musicVolume by mutableIntStateOf(prefs.audioVolume)
        private set
    var musicGainDb by mutableIntStateOf(prefs.audioGainDb)
        private set
    var musicMuted by mutableStateOf(prefs.audioMuted)
        private set
    var metroVolume by mutableIntStateOf(prefs.metronomeVolume)
        private set
    var metroGainDb by mutableIntStateOf(prefs.metronomeGainDb)
        private set
    var accentEnabled by mutableStateOf(prefs.accentEnabled)
        private set

    fun toggleAccent() {
        accentEnabled = !accentEnabled
        prefs.accentEnabled = accentEnabled
        applyAll()
    }

    var metroMuted by mutableStateOf(prefs.metronomeMuted)
        private set
    var hapticEnabled by mutableStateOf(prefs.hapticEnabled)
        private set
    var hapticStrength by mutableIntStateOf(prefs.hapticStrength)
        private set
    var hapticOffsetMs by mutableIntStateOf(prefs.hapticOffsetMs)
        private set

    // ---------- TimeBase ----------
    override fun plan(): RoomPlan = Session.plan.value
    override fun offsetUs(): Double = Session.offsetUs()
    override fun ready(): Boolean = Session.clockReady()

    /** 此刻耳朵（应当）听到的房间时间轴位置，界面进度 / 拍点显示用 */
    fun timelineNowUs(): Double = plan().timelineAtHostUs(Clock.nowUs() - offsetUs())

    fun start() {
        player.timeBase = this
        haptics.timeBase = this
        applyAll()
        player.start()
        haptics.start()
        reportTrack()
    }

    /** 释放要等线程退出（最多约 1 秒），放后台做，不卡界面 */
    fun release() {
        imports.cancel()
        loadId++
        player.timeBase = null
        haptics.timeBase = null
        Thread({
            haptics.release()
            player.release()
        }, "band-teardown").start()
    }

    private fun applyAll() {
        player.audioOffsetMs = audioOffsetMs
        player.musicGain = Gain.linear(musicVolume, musicGainDb, trackMuted)
        // 节拍器静音只压音量，震动照样按拍走
        player.accentEnabled = accentEnabled
        haptics.accentEnabled = accentEnabled
        player.clickGain = Gain.linear(metroVolume, metroGainDb, metroMuted)
        haptics.enabled = hapticEnabled
        haptics.strength = hapticStrength / 100f
        haptics.offsetMs = hapticOffsetMs
    }

    // ---------- 分轨 ----------

    /** 先在后台打开并解出第一块。快速换歌、清除或离房后丢弃迟到的结果。 */
    fun loadTrack(file: File, onReady: () -> Unit = {}) {
        val id = ++loadId
        loading = true
        errorText = ""
        imports.launch {
            var pending: TrackSource? = null
            try {
                withContext(Dispatchers.IO) { pending = TrackSource.open(file) }
                if (loadId != id || Session.controller.value !== this@RoomController) return@launch
                val source = checkNotNull(pending)
                val point = store.point(file)
                player.setPreparedSource(source, point?.offsetUs(plan().grid) ?: 0L)
                pending = null
                trackFile = file
                fileName = file.name
                loaded = true
                trackDurationUs = source.durationUs
                hasVideo = source.canShowVideo
                videoMuted = false
                savedPoint = point
                updateTiming(plan().grid)
                applyAll()
                errorText = if (source.videoUnavailable) "本机无法显示这个视频，仍可播放音轨。" else ""
                onReady()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("IsshoniRoom", "加载失败", e)
                if (loadId == id) errorText = e.message ?: "无法打开这个文件"
            } finally {
                pending?.release()
                if (id == loadId) loading = false
            }
        }
    }

    fun clearTrack() {
        loadId++
        loading = false
        trackFile = null
        hasVideo = false
        videoMuted = false
        errorText = ""
        applyAll()
        try {
            player.setSource(null)
        } catch (_: Exception) {
        }
        fileName = ""
        loaded = false
        trackDurationUs = 0L
        savedPoint = null
        updateTiming(plan().grid)
    }

    fun setPoint(point: ScorePoint?) {
        val file = trackFile ?: return
        if (plan().isPlaying || loading) return
        store.setPoint(file, point)
        savedPoint = point
        updateTiming(plan().grid)
    }

    fun updateTiming(grid: Grid) {
        val point = scorePoint
        trackOffsetUs = point.offsetUs(grid)
        player.trackOffsetUs = trackOffsetUs
        reportTrack(grid)
    }

    private fun reportTrack(grid: Grid = plan().grid) {
        val endUs = if (loaded) scorePoint.endUs(trackDurationUs, grid) else 0L
        Session.reportTrack(fileName, endUs, savedPoint != null)
    }

    // ---------- 本机参数 ----------

    fun updateAudioOffset(v: Int) {
        audioOffsetMs = v.coerceIn(0, 2500)
        prefs.audioOffsetMs = audioOffsetMs
        applyAll()
    }

    fun updateMusicVolume(v: Int) {
        musicVolume = v.coerceIn(0, 100); prefs.audioVolume = musicVolume; applyAll()
    }

    fun updateMusicGain(db: Int) {
        musicGainDb = db.coerceIn(0, 12); prefs.audioGainDb = musicGainDb; applyAll()
    }

    fun updateMusicMuted(m: Boolean) {
        musicMuted = m; prefs.audioMuted = m; applyAll()
    }

    fun updateMetroVolume(v: Int) {
        metroVolume = v.coerceIn(0, 100); prefs.metronomeVolume = metroVolume; applyAll()
    }

    fun updateMetroGain(db: Int) {
        metroGainDb = db.coerceIn(0, 12); prefs.metronomeGainDb = metroGainDb; applyAll()
    }

    fun updateMetroMuted(m: Boolean) {
        metroMuted = m; prefs.metronomeMuted = m; applyAll()
    }

    fun updateHapticEnabled(on: Boolean) {
        hapticEnabled = on; prefs.hapticEnabled = on; applyAll()
    }

    fun updateHapticStrength(v: Int) {
        hapticStrength = v.coerceIn(0, 100); prefs.hapticStrength = hapticStrength; applyAll()
    }

    fun updateHapticOffset(v: Int) {
        hapticOffsetMs = v.coerceIn(-300, 300); prefs.hapticOffsetMs = hapticOffsetMs; applyAll()
    }
}
