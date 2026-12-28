import Foundation

struct GuitarString: Identifiable, Equatable {
    let id: Int
    let name: String
    let midi: Int
    var hz: Double { 440 * pow(2, Double(midi - 69) / 12) }
    func cents(_ measured: Double) -> Double { 1200 * log2(measured / hz) }
    static let standard = [
        Self(id: 6, name: "E2", midi: 40), Self(id: 5, name: "A2", midi: 45),
        Self(id: 4, name: "D3", midi: 50), Self(id: 3, name: "G3", midi: 55),
        Self(id: 2, name: "B3", midi: 59), Self(id: 1, name: "E4", midi: 64)
    ]
    static func nearest(_ hz: Double) -> Self {
        standard.min { abs($0.cents(hz)) < abs($1.cents(hz)) } ?? standard[0]
    }
}

struct PitchTracker {
    private var previous: Double?
    private var stable: Double?
    mutating func feed(_ value: Double?) -> Double? {
        defer { previous = value }
        guard let value, let previous, abs(1200 * log2(value / previous)) <= 45 else {
            stable = nil
            return nil
        }
        stable = stable.map { $0 + 0.45 * (value - $0) } ?? ((value + previous) / 2)
        return stable
    }

    // YIN with equal-size comparisons. Inspect high harmonics before accepting
    // a lower fundamental. One frame is 100 ms after the input is downsampled.
    static func estimate(_ samples: [Float], rate: Double) -> Double? {
        guard (8000...16000).contains(rate), samples.count == Int(rate / 10) else { return nil }
        let n = Double(samples.count)
        let sum = samples.reduce(0.0) { $0 + Double($1) }
        let power = samples.reduce(0.0) { $0 + Double($1 * $1) }
        guard (power - sum * sum / n) / n >= 0.00000045 else { return nil }
        let end = Int(ceil(rate / 60)), begin = Int(rate / 1600)
        let window = samples.count - end - 1
        var curve = [Double](repeating: 1, count: end + 2)
        var accumulated = 0.0
        for lag in 1...(end + 1) {
            var difference = 0.0
            for i in 0..<window {
                let d = Double(samples[i] - samples[i + lag])
                difference += d * d
            }
            accumulated += difference
            if accumulated > 0 { curve[lag] = difference * Double(lag) / accumulated }
        }
        func minimum(_ lag: Int) -> Double {
            let a = curve[lag - 1], b = curve[lag], c = curve[lag + 1]
            guard b <= a, b < c else { return .infinity }
            return max(0, b - (a - c) * (a - c) / (8 * (a + c - 2 * b)))
        }
        guard let best = (begin...end).map(minimum).min(), best <= 0.16 else { return nil }
        let cutoff = min(0.16, best * 1.3 + 0.009)
        guard let period = (begin...end).first(where: { minimum($0) <= cutoff }) else { return nil }
        let a = curve[period - 1], c = curve[period + 1], bend = a + c - 2 * curve[period]
        let fine = bend > 0 ? ((a - c) / (2 * bend)).limited(-0.5, 0.5) : 0
        let hz = rate / (Double(period) + fine)
        return (60...420).contains(hz) ? hz : nil
    }
}
