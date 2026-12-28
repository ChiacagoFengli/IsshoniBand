import Foundation

struct TrackTiming: Equatable {
    var fileUs: Micros = 0
    var scoreUs: Micros = 0
    var rate = 1.0

    func file(at us: Micros) -> Micros { fileUs + Micros((Double(us - scoreUs) * rate).rounded()) }
    func score(at us: Micros) -> Micros { scoreUs + Micros((Double(us - fileUs) / rate).rounded()) }
    func end(_ duration: Micros) -> Micros { duration > 0 ? max(0, score(at: duration)) : 0 }
}

struct SecondPoint: Codable, Equatable {
    var fileUs: Micros
    var bar: Int
    var beat: Int
    var valid: Bool {
        (0...86_400_000_000).contains(fileUs) && (1...1_000_000).contains(bar) && (1...12).contains(beat)
    }
    func index(_ meter: Int) -> Int { (bar - 1) * meter + beat.limited(1, meter) - 1 }
    func mapped(from: Int, to: Int) -> Self {
        let k = index(from)
        return Self(fileUs: fileUs, bar: k / to + 1, beat: k % to + 1)
    }
}

struct ScorePoint: Codable, Equatable {
    var fileUs: Micros = 0
    var bar = 1
    var beat = 1
    var second: SecondPoint?
    var savedBeatsPerBar: Int?

    var valid: Bool {
        (-86_400_000_000...86_400_000_000).contains(fileUs) && (1...1_000_000).contains(bar) &&
        (1...12).contains(beat) && (1...12).contains(savedBeatsPerBar ?? 1) &&
        (second.map { $0.valid && $0.fileUs > fileUs } ?? true)
    }
    private var first: SecondPoint { SecondPoint(fileUs: fileUs, bar: bar, beat: beat) }
    func resolved(_ grid: BeatGrid) -> Self {
        let to = grid.beatsPerBar
        guard let from = savedBeatsPerBar, from != to, from == 1 || to == 1 else { return self }
        let a = first.mapped(from: from, to: to)
        return Self(fileUs: fileUs, bar: a.bar, beat: a.beat, second: second?.mapped(from: from, to: to),
                    savedBeatsPerBar: to)
    }
    func correctionIssue(_ grid: BeatGrid) -> String? {
        guard valid && grid.valid else { return "请核对定位时间、小节和拍号。" }
        let a = resolved(grid)
        guard let b = a.second else { return nil }
        let n = grid.beatsPerBar
        guard a.beat <= n && b.beat <= n else { return "拍号已变化，请重新核对两处定位。" }
        let start = a.first.index(n)
        let end = b.index(n)
        let minimum = n == 1 ? 4 : n.limited(2, 4)
        guard b.fileUs > a.fileUs && end > start else { return "第二点必须在第一点之后。" }
        guard end - start >= minimum else { return "两点至少要隔开 \(minimum) 拍。" }
        let ratio = Double(b.fileUs - a.fileUs) / Double(grid.time(end) - grid.time(start))
        return (0.95...1.05).contains(ratio) ? nil : "速度相差超过 5%，请核对小节和 BPM。"
    }
    func timing(_ grid: BeatGrid, followCenti: Int? = nil) -> TrackTiming {
        let a = resolved(grid)
        let start = grid.time(a.first.index(grid.beatsPerBar))
        var rate = 1.0
        if let b = a.second, a.correctionIssue(grid) == nil {
            rate = Double(b.fileUs - fileUs) / Double(grid.time(b.index(grid.beatsPerBar)) - start)
        } else if let tempo = followCenti, (3000...32500).contains(tempo) {
            let ratio = grid.tempo * 100 / Double(tempo)
            if (0.95...1.05).contains(ratio) { rate = ratio }
        }
        return TrackTiming(fileUs: fileUs, scoreUs: start, rate: rate)
    }
}
