import AVFoundation
import Foundation

struct MediaSource: @unchecked Sendable {
    let url: URL
    let asset: AVURLAsset
    let audio: AVAssetTrack?
    let video: Bool
    let duration: Micros
    let token: Int64

    static func open(_ url: URL) async throws -> MediaSource {
        let asset = AVURLAsset(url: url, options: [AVURLAssetPreferPreciseDurationAndTimingKey: true])
        let time = try await asset.load(.duration)
        guard time.isNumeric, time.seconds > 0, time.seconds <= 86400,
              try await asset.load(.isPlayable), !(try await asset.load(.hasProtectedContent)) else {
            throw BandError("无法播放此文件，请使用不含版权保护的本地音视频，时长不超过 24 小时。")
        }
        let audio = try await asset.loadTracks(withMediaType: .audio).first
        let video = !(try await asset.loadTracks(withMediaType: .video)).isEmpty
        guard audio != nil || video else { throw BandError("找不到可用的音视频轨。") }
        return MediaSource(url: url, asset: asset, audio: audio, video: video,
                           duration: Micros((time.seconds * 1e6).rounded()), token: .random(in: 1...Int64.max))
    }
}

// AVAssetReader is used only on a serial decoder queue. A sequential request
// consumes the existing stream, while a large jump opens a precise time range.
final class PCMStream {
    static let rate = 48_000
    static let frames = 24_000
    let source: MediaSource
    private var reader: AVAssetReader?
    private var output: AVAssetReaderAudioMixOutput?
    private var start: Int64 = 0
    private var pending: [Float] = []
    private var next: Int64 = -1

    init(_ source: MediaSource) { self.source = source }
    deinit { reader?.cancelReading() }

    private func seek(_ frame: Int64) throws {
        reader?.cancelReading()
        guard let audio = source.audio else { throw BandError("文件没有音频。") }
        let reader = try AVAssetReader(asset: source.asset)
        let settings: [String: Any] = [
            AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: Self.rate,
            AVNumberOfChannelsKey: 2, AVLinearPCMBitDepthKey: 32,
            AVLinearPCMIsFloatKey: true, AVLinearPCMIsNonInterleaved: false, AVLinearPCMIsBigEndianKey: false
        ]
        let output = AVAssetReaderAudioMixOutput(audioTracks: [audio], audioSettings: settings)
        output.alwaysCopiesSampleData = false
        guard reader.canAdd(output) else { throw BandError("无法解码这条音轨。") }
        reader.add(output)
        let time = CMTime(value: frame, timescale: CMTimeScale(Self.rate))
        reader.timeRange = CMTimeRange(start: time, duration: .positiveInfinity)
        guard reader.startReading() else { throw reader.error ?? BandError("无法开始解码。") }
        self.reader = reader
        self.output = output
        pending = []
        start = frame
        next = frame
    }

    private func advance() throws -> Bool {
        guard let sample = output?.copyNextSampleBuffer() else {
            if let reader, reader.status == .failed { throw reader.error ?? BandError("音频解码中断。") }
            return false
        }
        guard let description = CMSampleBufferGetFormatDescription(sample),
              let format = CMAudioFormatDescriptionGetStreamBasicDescription(description)?.pointee,
              format.mSampleRate == Double(Self.rate), format.mChannelsPerFrame == 2,
              format.mBytesPerFrame == 8, (format.mFormatFlags & kAudioFormatFlagIsFloat) != 0,
              let buffer = CMSampleBufferGetDataBuffer(sample) else { throw BandError("这条音轨不支持立体声解码。") }
        let frames = CMSampleBufferGetNumSamples(sample)
        let pts = CMSampleBufferGetPresentationTimeStamp(sample)
        guard frames > 0, frames <= Self.rate * 10, pts.isNumeric, abs(pts.seconds) < 172800 else {
            throw BandError("音频时间戳无效。")
        }
        pending = Array(repeating: 0, count: frames * 2)
        let result = pending.withUnsafeMutableBytes { raw in
            CMBlockBufferCopyDataBytes(buffer, atOffset: 0, dataLength: raw.count, destination: raw.baseAddress!)
        }
        guard result == kCMBlockBufferNoErr else { throw BandError("音频数据不完整。") }
        start = CMTimeConvertScale(pts, timescale: CMTimeScale(Self.rate), method: .default).value
        return true
    }

    func read(block: Int64) throws -> [Float] {
        let from = block * Int64(Self.frames)
        let end = from + Int64(Self.frames)
        if next != from { try seek(from) }
        var audio = [Float](repeating: 0, count: Self.frames * 2)
        while true {
            if pending.isEmpty || start + Int64(pending.count / 2) <= from {
                let found = try autoreleasepool { try advance() }
                if !found { break }
            }
            let stop = start + Int64(pending.count / 2)
            let a = max(start, from)
            let b = min(end, stop)
            if b > a {
                let l = Int(a - from) * 2
                let i = Int(a - start) * 2
                let count = Int(b - a) * 2
                audio.replaceSubrange(l..<(l + count), with: pending[i..<(i + count)])
            }
            if stop >= end { break }
            pending.removeAll(keepingCapacity: true)
        }
        next = end
        return audio
    }
}
