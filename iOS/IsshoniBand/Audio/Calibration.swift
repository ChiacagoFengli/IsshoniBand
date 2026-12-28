import Foundation

// A single tempo only identifies a phase. The 750/1000 ms pair resolves the
// whole-beat ambiguity throughout the Android compensation range.
struct LatencyMeter {
    struct Estimate: Equatable { var delay: Int; var jitter: Int }
    private struct Cluster { var phase: Int; var jitter: Int; var count: Int }
    private var taps: [Int] = []
    private var first: Cluster?
    private(set) var progress = 0
    private(set) var complete = false
    private(set) var result: Estimate?
    var bpm: Int { first == nil ? 80 : 60 }
    var round: Int { first == nil ? 1 : 2 }
    static let goal = 6

    mutating func retryRound() { taps = []; progress = 0 }

    mutating func tap(_ elapsed: Int) {
        guard !complete, (-100...30000).contains(elapsed), elapsed - (taps.last ?? -1000) >= 120 else { return }
        taps.append(elapsed)
        if taps.count > 14 { taps.removeFirst() }
        let period = 60_000 / bpm
        func median(_ samples: [Int]) -> Int {
            let values = samples.sorted()
            return (values[(values.count - 1) / 2] + values[values.count / 2]) / 2
        }
        let clusters = taps.map { center -> Cluster in
            let grouped = Dictionary(grouping: taps) { Int((Double($0 - center) / Double(period)).rounded()) }
            var phases = [Int]()
            for k in grouped.keys.sorted() {
                let values = (grouped[k] ?? []).map { $0 - k * period }
                if let value = values.min(by: { abs($0 - center) < abs($1 - center) }), abs(value - center) <= 80 {
                    phases.append(value)
                }
            }
            let used = phases.count > 3 ? Array(phases.dropFirst(3)) : phases
            let phase = median(used)
            return Cluster(phase: phase, jitter: median(used.map { abs($0 - phase) }), count: phases.count)
        }
        guard let best = clusters.max(by: { ($0.count, -$0.jitter) < ($1.count, -$1.jitter) }) else { return }
        let stable = best.count * 3 >= taps.count * 2 && best.jitter <= 40
        progress = stable ? (best.count - 3).limited(0, Self.goal) : 0
        guard progress == Self.goal else { return }
        guard let first else { self.first = best; taps = []; progress = 0; return }
        complete = true
        func candidates(_ phase: Int, _ period: Int) -> [Int] {
            let start = (phase + 100) % period - 100
            return Array(stride(from: start, through: 2600, by: period))
        }
        var matches: [Estimate] = []
        for a in candidates(first.phase, 750) {
            for b in candidates(best.phase, 1000) where abs(a - b) <= 90 {
                let value = ((a + b + 1) / 2).limited(0, 2500)
                matches.append(Estimate(delay: value, jitter: max(first.jitter, best.jitter, abs(a - b) / 2)))
            }
        }
        result = matches.count == 1 ? matches[0] : nil
    }
}
