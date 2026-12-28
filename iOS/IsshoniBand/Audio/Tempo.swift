import Foundation

// Onsets are measured at 200 Hz. Evaluate several multiples of each lag and
// refine the winner using phase coherence across the complete excerpt.
struct TempoResult: Equatable {
    var bpm: Double
    var pulseUs: Micros
    var choices: [Double] {
        [bpm, bpm / 2, bpm * 2].filter { (30...325).contains($0) }
    }
    static func estimate(_ envelope: [Double]) -> Self? {
        guard envelope.count >= 800, let maxValue = envelope.max(), maxValue > 0.001 else { return nil }
        var hits = [(time: Int, energy: Double)]()
        for (i, value) in envelope.enumerated() where value > 0.12 * maxValue {
            if let last = hits.last, i - last.time < 10 {
                if value > last.energy { hits[hits.count - 1] = (i, value) }
            } else { hits.append((i, value)) }
        }
        guard hits.count >= 6 else { return nil }
        var lags = [Double](repeating: 0, count: 2401)
        for i in hits.indices {
            for j in (i + 1)..<hits.count {
                let dt = hits[j].time - hits[i].time
                if dt >= lags.count { break }
                lags[dt] += hits[i].energy * hits[j].energy
            }
        }
        var smooth = [Double](repeating: 0, count: lags.count)
        for k in lags.indices where lags[k] > 0 {
            for n in max(0, k - 8)...min(k + 8, lags.count - 1) {
                smooth[n] += lags[k] * exp(-Double((n-k)*(n-k)) / 22)
            }
        }
        var peak = 0.0, period = 0.0
        for tenth in 300...3250 {
            let tempo = Double(tenth) / 10
            let p = 12000 / tempo
            let count = min(16, max(1, Int(Double(min(2400, envelope.count / 2)) / p)))
            var sum = 0.0
            for k in 1...count { sum += smooth[min(2400, Int((Double(k) * p).rounded()))] }
            let strength = sum / Double(count) + 0.25 * smooth[Int(p.rounded())]
            let score = strength * exp(-0.25 * pow(log(tempo / 130), 2))
            if score > peak { peak = score; period = p }
        }
        guard period > 0, peak > 0 else { return nil }
        let center = Int((1_200_000 / period).rounded())
        var best = 0.0, winner = center, phase = 0.0
        for candidate in max(3000, center - 45)...min(32500, center + 45) {
            let angle = Double(candidate) * 2 * .pi / 1_200_000
            var x = 0.0, y = 0.0
            for hit in hits {
                x += cos(Double(hit.time) * angle) * hit.energy
                y += sin(Double(hit.time) * angle) * hit.energy
            }
            let value = x*x + y*y
            if value > best {
                winner = candidate
                best = value
                phase = atan2(y, x) / angle
            }
        }
        guard sqrt(best) > hits.reduce(0.0, { $0 + $1.energy }) * 0.15 else { return nil }
        let beat = 1_200_000 / Double(winner)
        let start = Double(hits[0].time)
        let first = max(0, phase + ((start - phase) / beat).rounded() * beat)
        return Self(bpm: Double(winner) / 100, pulseUs: Micros((first * 5000).rounded()))
    }
}
