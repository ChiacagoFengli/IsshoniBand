import XCTest
import AVFoundation
@testable import IsshoniBand

final class AudioTests: XCTestCase {
    func testOutputLeadAndGain() {
        var mix = MixSettings()
        mix.audioDelay = 2500
        mix.haptics = true
        mix.hapticDelay = -300
        XCTAssertEqual(mix.lead(2000), 4000)
        mix.audioDelay = 0
        XCTAssertEqual(mix.lead(20), 300)
        mix.hapticDelay = 200
        XCTAssertEqual(mix.lead(20), 20)
        mix.trackGain = 6
        XCTAssertEqual(mix.trackLevel, 1.99526, accuracy: 0.001)
        mix.muteTrack = true
        XCTAssertEqual(mix.trackLevel, 0)
    }
    func testTwoTemposResolveWholeBeat() {
        for delay in stride(from: 0, through: 2500, by: 25) {
            var meter = LatencyMeter()
            for n in 0..<9 { meter.tap(n * 750 + delay) }
            XCTAssertEqual(meter.round, 2)
            for n in 0..<9 { meter.tap(n * 1000 + delay) }
            XCTAssertEqual(meter.result?.delay, delay)
        }
    }
    func testBadTapsDontReplaceCompensation() {
        var m = LatencyMeter()
        for n in 0..<20 { m.tap(n * 375) }
        XCTAssertNil(m.result)
        XCTAssertEqual(m.round, 1)
        var conflict = LatencyMeter()
        for n in 0..<9 { conflict.tap(n * 750) }
        for n in 0..<9 { conflict.tap(n * 1000 + 125) }
        XCTAssertTrue(conflict.complete)
        XCTAssertNil(conflict.result)
    }
    func testDecodeAndRandomAccess() async throws {
        // A synthetic impulse train tests packet boundaries and mono conversion.
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(identifier() + ".wav")
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 1))
        do {
            let file = try AVAudioFile(forWriting: url, settings: format.settings)
            let data = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 88200))
            data.frameLength = 88200
            let samples = try XCTUnwrap(data.floatChannelData?[0])
            for index in 0..<88200 { samples[index] = index % 2205 < 25 ? 0.3 : 0 }
            try file.write(from: data)
        }
        let media = try await MediaSource.open(url)
        XCTAssertNotNil(media.audio)
        XCTAssertFalse(media.video)
        XCTAssertEqual(media.duration, 2_000_000, accuracy: 1_000)
        let stream = PCMStream(media)
        for n: Int64 in [0, 1, 3, 0] {
            let pcm = try stream.read(block: n)
            XCTAssertEqual(pcm.count, 48000)
            XCTAssertGreaterThan(pcm.max() ?? 0, 0.1)
            XCTAssertLessThan(abs(pcm[500]), 0.05)
        }
    }
}
