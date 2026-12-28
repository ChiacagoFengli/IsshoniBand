import AVFoundation
import Combine
import UIKit

private final class InputFrames: @unchecked Sendable {
    private let worker = DispatchQueue(label: "band.pitch", qos: .userInitiated)
    private let timer: DispatchSourceTimer
    private let ring: OpaquePointer
    private let frameSize: Int
    private var tracker = PitchTracker()
    private let group: Int
    private let rate: Double
    private let output: (Double?) -> Void

    init(_ inputRate: Double, output: @escaping (Double?) -> Void) throws {
        guard (8000...384000).contains(inputRate),
              let queue = ib_capture_create(UInt32(inputRate * 0.4)) else { throw BandError("录音格式暂不可用。") }
        ring = queue
        let divisor = max(1, Int((inputRate / 12000).rounded()))
        group = divisor
        rate = inputRate / Double(divisor)
        frameSize = Int(rate / 10) * divisor
        self.output = output
        timer = DispatchSource.makeTimerSource(queue: worker)
        timer.schedule(deadline: .now() + .milliseconds(100), repeating: .milliseconds(40))
        timer.setEventHandler { [weak self] in self?.process() }
        timer.resume()
    }
    deinit {
        timer.cancel()
        ib_capture_destroy(ring)
    }
    func append(_ buffer: AVAudioPCMBuffer) {
        guard let channel = buffer.floatChannelData?[0], buffer.frameLength > 0 else { return }
        _ = ib_capture_push(ring, channel, buffer.frameLength, UInt32(buffer.stride))
    }

    private func process() {
        var samples = [Float](repeating: 0, count: frameSize)
        let filled = samples.withUnsafeMutableBufferPointer { buffer -> Bool in
            guard ib_capture_pop(ring, buffer.baseAddress, UInt32(frameSize)) else { return false }
            // If analysis fell behind, skip stale frames and show the newest pitch.
            for _ in 0..<3 {
                if !ib_capture_pop(ring, buffer.baseAddress, UInt32(frameSize)) { break }
            }
            return true
        }
        guard filled else { return }
        var mono = [Float](repeating: 0, count: frameSize / group)
        for i in mono.indices {
            var sum: Float = 0
            for j in 0..<group { sum += samples[i * group + j] }
            mono[i] = sum / Float(group)
        }
        output(tracker.feed(PitchTracker.estimate(mono, rate: rate)))
    }
}

@MainActor final class TunerInput: ObservableObject {
    @Published private(set) var measured: Double?
    @Published private(set) var status = ""
    @Published private(set) var running = false
    @Published private(set) var denied = false
    private var engine: AVAudioEngine?
    private var ticket = identifier()

    func paused() {
        guard running else { return }
        stop()
        status = "录音已中断"
    }

    func reloadDevice() async {
        guard running else { return }
        stop()
        await start(ask: false)
    }

    func start(ask: Bool) async {
        guard engine == nil else { return }
        let token = identifier()
        ticket = token
        if AVAudioApplication.shared.recordPermission != .granted {
            guard ask else {
                denied = AVAudioApplication.shared.recordPermission == .denied
                return
            }
            let permitted = await AVAudioApplication.requestRecordPermission()
            guard ticket == token else { return }
            guard permitted else { denied = true; return }
        }
        guard ticket == token else { return }
        denied = false
        let device = AVAudioEngine()
        let session = AVAudioSession.sharedInstance()
        do {
            try session.setCategory(.record, mode: .measurement)
            try session.setActive(true)
            let input = device.inputNode
            let format = input.outputFormat(forBus: 0)
            guard format.commonFormat == .pcmFormatFloat32, format.sampleRate >= 8000, format.channelCount > 0 else { throw BandError("未找到可用的麦克风。") }
            let collector = try InputFrames(format.sampleRate) { [weak self] hz in
                Task { @MainActor in
                    guard let self, self.ticket == token else { return }
                    self.measured = hz
                }
            }
            input.installTap(onBus: 0, bufferSize: 2048, format: format) { data, _ in collector.append(data) }
            engine = device
            device.prepare()
            try device.start()
            running = true
            status = ""
        } catch {
            stop()
            try? session.setActive(false, options: .notifyOthersOnDeactivation)
            status = "麦克风暂时不可用，请稍后重试。"
        }
    }
    func stop() {
        ticket = identifier()
        if let engine {
            engine.stop()
            engine.inputNode.removeTap(onBus: 0)
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        }
        engine = nil
        running = false
        measured = nil
    }
}
