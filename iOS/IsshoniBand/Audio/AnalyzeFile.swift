import Foundation

extension TempoResult {
    static func detect(_ media: MediaSource) throws -> Self {
        let stream = PCMStream(media)
        var values = [Double]()
        var baseline = 0.0
        // Do not retain decoded PCM, or let a long video hold the UI thread.
        for block in 0..<min(240, (media.duration + 499999) / 500000) {
            try Task.checkCancellation()
            let samples = try stream.read(block: block)
            samples.withUnsafeBufferPointer { buffer in
                for start in stride(from: 0, to: buffer.count, by: 480) {
                    var power = 0.0
                    for i in start..<(start + 480) { power += abs(Double(buffer[i])) }
                    power /= 480
                    let attack = log1p(power * 700) - log1p(baseline * 700)
                    values.append(max(0, min(5, attack)))
                    baseline += 0.25 * (power - baseline)
                }
            }
        }
        guard let result = estimate(values) else { throw BandError("没有检测到稳定节奏，可改用点按测速。") }
        return result
    }
}
