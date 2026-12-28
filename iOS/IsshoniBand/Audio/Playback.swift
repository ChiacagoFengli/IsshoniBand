import Foundation
import Combine
import AVFoundation
import UIKit

struct AudioPlan: Equatable {
    var plan: RoomPlan
    var offset: Micros = 0
    var ready = true
    var timing = TrackTiming()
    var independent: FreeHead?
    var running: Bool { plan.playing && ready || independent?.playing == true }
    func fileAt(_ local: Micros) -> Micros {
        let instant = local + Micros(mix.audioDelay) * 1000
        return independent?.at(instant) ?? timing.file(at: plan.moment(instant - offset).video)
    }
    var mix = MixSettings()
    var personal = false
    var clickMode: ClickMode { personal ? mix.practiceClicks : mix.roomClicks }

    func params(_ media: MediaSource?) -> IBParams {
        var state = IBParams()
        state.epoch = plan.epoch
        state.localMinusHost = offset
        state.compensation = Micros(mix.audioDelay.limited(0, 2500)) * 1000
        state.origin = plan.positionUs
        state.startsAt = plan.startAtHostUs
        state.musicFrom = plan.musicFromUs
        state.clicksFrom = plan.clicksFromUs
        state.target = plan.targetUs
        if let loop = plan.loop {
            state.repeatFrom = plan.grid.countStart(loop.startUs)
            state.repeatTarget = loop.startUs
            state.repeatEnd = loop.endUs
        }
        if let media, media.audio != nil { state.asset = media.token }
        state.fileOrigin = timing.fileUs
        state.scoreOrigin = timing.scoreUs
        state.speed = timing.rate
        state.step = plan.grid.step
        state.meter = Int32(plan.grid.beatsPerBar)
        state.running = running
        state.fileEnd = media?.duration ?? 0
        state.roomRunning = plan.playing && ready
        if let independent {
            state.independent = true
            state.fileRunning = independent.playing
            state.freeStarts = independent.starts
            state.freePoint = independent.point
        }
        state.countOnly = plan.grid.countOnly || clickMode == .count
        state.noAccent = !mix.accent || plan.grid.beatsPerBar == 1
        state.media = mix.trackLevel
        state.clicks = plan.grid.active && clickMode != .muted ? mix.clickLevel : 0
        return state
    }
}

@MainActor final class Playback: ObservableObject {
    private let buffer = RenderBuffer()
    private lazy var feeder = BufferFeeder(buffer)
    private var engine: AVAudioEngine?
    private var source: MediaSource?
    private var current = AudioPlan(plan: RoomPlan())
    private var pump: Task<Void, Never>?
    private var pulse: Task<Void, Never>?
    private var observing: [NSObjectProtocol] = []
    private var focus = AudioFocus()
    @Published private(set) var needsResume = false
    private var activated = false
    private var fault = false
    private(set) var queueMS = 350
    var failed: ((String) -> Void)?
    var routeChanged: (() -> Void)?

    init() {
        let center = NotificationCenter.default
        observing.append(center.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) {
            [weak self] note in
            let type = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
            let options = note.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0
            Task { @MainActor in
                guard let self, let type, let phase = AVAudioSession.InterruptionType(rawValue: type) else { return }
                switch phase {
                case .began:
                    self.focus.begin(playing: self.current.running)
                case .ended:
                    let allowed = AVAudioSession.InterruptionOptions(rawValue: options).contains(.shouldResume)
                    self.focus.end(playing: self.current.running, mayResume: allowed)
                @unknown default: return
                }
                self.needsResume = self.focus.needsResume
                self.reconfigure()
            }
        })
        for event in [AVAudioSession.mediaServicesWereResetNotification, AVAudioSession.routeChangeNotification,
                      UIApplication.didBecomeActiveNotification] {
            observing.append(center.addObserver(forName: event, object: nil, queue: .main) { [weak self] note in
                let reason = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
                if reason == AVAudioSession.RouteChangeReason.categoryChange.rawValue { return }
                Task { @MainActor in self?.reconfigure() }
            })
        }
    }

    deinit {
        pump?.cancel()
        pulse?.cancel()
        for item in observing { NotificationCenter.default.removeObserver(item) }
    }

    func resumeLocalOutput() {
        guard needsResume else { return }
        focus.resume()
        needsResume = focus.needsResume
        reconfigure()
    }

    func select(_ source: MediaSource?) {
        guard self.source?.token != source?.token else { return }
        self.source = source
        feeder.reset()
        fault = false
        apply(current, force: true)
    }

    func apply(_ state: AudioPlan, force: Bool = false) {
        guard state != current || force else { return }
        let previous = current
        current = state
        if previous.plan.epoch != state.plan.epoch { fault = false }
        var parameters = state.params(source)
        ib_schedule(buffer.ref, &parameters)
        prefetch()
        if !parameters.running {
            focus.stopped()
            if needsResume { needsResume = false }
        }
        if !parameters.running || focus.blocked {
            halt()
            return
        }
        if pulse == nil || previous.plan.epoch != state.plan.epoch || previous.mix != state.mix ||
            abs(previous.offset - state.offset) > 10_000 || force { schedulePulse() }
        maintain()
        if pump == nil {
            pump = Task { [weak self] in
                while !Task.isCancelled {
                    try? await Task.sleep(for: .milliseconds(100))
                    guard !Task.isCancelled, let self else { return }
                    self.prefetch()
                    self.maintain()
                }
            }
        }
    }

    private func prefetch() {
        guard let source else { return }
        let file = current.fileAt(monotonicUs())
        let from = current.independent != nil ? nil : current.plan.loop.map { current.timing.file(at: current.plan.grid.countStart($0.startUs)) }
        feeder.preload(source, fileUs: file, loopUs: from) { [weak self] reason in
            Task { @MainActor in
                guard let self, self.source?.token == source.token else { return }
                self.failed?(reason)
            }
        }
    }

    private func maintain() {
        guard current.running, !focus.blocked, !fault else { return }
        let params = current.params(source)
        let tick = current.plan.moment(monotonicUs() - current.offset + params.compensation)
        let repeats = current.plan.loop != nil
        let audibleClick = params.roomRunning && params.clicks > 0 && (!params.countOnly || tick.us < tick.target || repeats && current.plan.grid.count > 0)
        let filePlaying = params.independent ? params.fileRunning : params.roomRunning
        let audibleTrack = filePlaying && params.media > 0 && params.asset > 0 &&
            (repeats && !params.independent || current.fileAt(monotonicUs()) < (source?.duration ?? 0))
        guard audibleClick || audibleTrack else { stopEngine(); return }
        guard engine?.isRunning != true else { return }
        do { try startEngine() }
        catch {
            fault = true
            stopEngine()
            failed?("无法启动声音，请检查当前输出设备。")
        }
    }
    private func startEngine() throws {
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.playback, mode: .default)
        try? session.setPreferredIOBufferDuration(0.01)
        try session.setActive(true)
        activated = true
        let pending = Int(ceil((session.outputLatency + session.ioBufferDuration) * 1000))
        let next = max(350, ((pending + 24) / 25) * 25).limited(350, 1500)
        let device = AVAudioEngine()
        guard let format = AVAudioFormat(standardFormatWithSampleRate: 48000, channels: 2) else { throw BandError("音频格式不可用。") }
        let storage = buffer
        let fallback = Micros(pending) * 1000
        let node = AVAudioSourceNode(format: format) { _, stamp, count, target in
            let list = UnsafeMutableAudioBufferListPointer(target)
            guard list.count >= 2, let a = list[0].mData, let b = list[1].mData else { return kAudio_ParamError }
            let time = stamp.pointee.mHostTime
            let outputUs = time == 0 ? monotonicUs() + fallback : elapsedUs(Micros(AVAudioTime.seconds(forHostTime: time) * 1e6))
            ib_render(storage.ref, outputUs, count, a.assumingMemoryBound(to: Float.self), b.assumingMemoryBound(to: Float.self))
            return noErr
        }
        device.attach(node)
        device.connect(node, to: device.mainMixerNode, format: format)
        device.prepare()
        try device.start()
        engine = device
        if next != queueMS { queueMS = next; routeChanged?() }
    }

    private func schedulePulse() {
        pulse?.cancel()
        pulse = nil
        guard current.mix.haptics && current.mix.hapticStrength > 0 && current.plan.grid.active else { return }
        pulse = Task { [weak self] in
            let impact = UIImpactFeedbackGenerator(style: .medium)
            var last: (Micros, Micros, Int)?
            while !Task.isCancelled {
                guard let state = self?.current, state.plan.playing, state.ready else { return }
                let tick = state.plan.moment(monotonicUs() - state.offset - Micros(state.mix.hapticDelay) * 1000)
                let grid = state.plan.grid
                let k = grid.index(at: tick.us)
                let elapsed = tick.us - grid.time(k)
                let id = (state.plan.epoch, tick.turn, k)
                if elapsed < 30_000 && grid.time(k) >= tick.clicks &&
                    (!grid.countOnly || tick.us < tick.target) && last.map({ $0 != id }) != false {
                    last = id
                    impact.impactOccurred(intensity: CGFloat(state.mix.hapticStrength / 100))
                }
                let wait = min(grid.time(k + 1) - tick.us, state.plan.loop.map { $0.endUs - tick.us } ?? 1_000_000)
                if wait < 80_000 { impact.prepare() }
                try? await Task.sleep(for: .microseconds(wait > 80_000 ? min(wait - 70_000, 250_000) : max(1000, wait)))
            }
        }
    }

    private func stopEngine() {
        engine?.stop()
        engine = nil
        if activated {
            activated = false
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        }
    }
    private func halt() {
        pump?.cancel()
        pulse?.cancel()
        pump = nil
        pulse = nil
        stopEngine()
    }
    private func reconfigure() {
        guard current.running else { return }
        fault = false
        halt()
        apply(current, force: true)
    }
    func stop() {
        current = AudioPlan(plan: RoomPlan())
        focus.stopped()
        if needsResume { needsResume = false }
        source = nil
        feeder.reset()
        halt()
    }
}
