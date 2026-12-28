import AVFoundation
import Combine
import UIKit

private final class InputFrames: @unchecked Sendable {
    private let worker = DispatchQueue(label: "band.pitch", qos: .userInitiated)
    private var samples: [Float] = []
    private var tracker = PitchTracker()
    private let group: Int
    private let rate: Double
    private let output: (Double?) -> Void

    init(_ inputRate: Double, output: @escaping (Double?) -> Void) {
        group = max(1, Int((inputRate / 12000).rounded()))
        rate = inputRate / Double(group)
        self.output = output
    }
    func append(_ buffer: AVAudioPCMBuffer) {
        guard let channel = buffer.floatChannelData?[0], buffer.frameLength > 0 else { return }
        let copy = Array(UnsafeBufferPointer(start: channel, count: Int(buffer.frameLength)))
        worker.async { [self] in
            samples.append(contentsOf: copy)
            let frames = Int(rate / 10)
            while frames > 0 && samples.count >= frames * group {
                var mono = [Float](repeating: 0, count: frames)
                for i in 0..<frames {
                    var sum: Float = 0
                    for j in 0..<group { sum += samples[i * group + j] }
                    mono[i] = sum / Float(group)
                }
                samples.removeFirst(frames * group)
                output(tracker.feed(PitchTracker.estimate(mono, rate: rate)))
            }
        }
    }
}

@MainActor final class TunerInput: ObservableObject {
    @Published private(set) var measured: Double?
    @Published private(set) var status = ""
    @Published private(set) var running = false
    @Published private(set) var denied = false
    private var engine: AVAudioEngine?
    private var ticket = identifier()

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
            guard format.sampleRate >= 8000, format.channelCount > 0 else { throw BandError("未找到可用的麦克风。") }
            let collector = InputFrames(format.sampleRate) { [weak self] hz in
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
