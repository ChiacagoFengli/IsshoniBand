import Foundation

enum GpLayout: String, Codable, CaseIterable, Identifiable {
    case automatic = "AUTO"
    case horizontal = "HORIZONTAL"
    case page = "PAGE"
    var id: String { rawValue }
    var label: String {
        switch self { case .automatic: return "自动"; case .horizontal: return "横向滚动"; case .page: return "逐行翻谱" }
    }
}

struct GpTrack: Codable, Equatable {
    var name: String
    var detail: String
    var canTab: Bool
    var active: [Int]
    var tuning: String
}

struct GpScore: Codable, Equatable {
    var bpm: Double
    var tempoChange: Bool
    var bars: [[Int]]
    var tracks: [GpTrack]
    var ticks: [Int]
    var tempoBar: Int
    var numbers: [String]

    func course() throws -> GpCourse {
        guard (1...2400).contains(bars.count), (1...64).contains(tracks.count),
              bars.count * tracks.count <= 24000, ticks.isEmpty || ticks.count == bars.count,
              numbers.isEmpty || numbers.count == bars.count && numbers.allSatisfy({ (1...16).contains($0.utf16.count) }),
              bars.allSatisfy({ $0.count == 5 && (1...255).contains($0[0]) && (1...256).contains($0[1]) }),
              tracks.allSatisfy({ $0.name.utf16.count <= 80 && $0.tuning.utf16.count <= 80 &&
                  $0.detail.utf16.count <= 120 && $0.active.allSatisfy(bars.indices.contains) }) else {
            throw BandError("谱面过大或小节信息无效。")
        }
        func manual(_ reason: String) -> GpCourse {
            GpCourse(meter: 1, order: Array(bars.indices), durations: Array(repeating: 960, count: bars.count),
                     units: Array(repeating: 960, count: bars.count), numbers: numbers, warning: reason)
        }
        func title(_ i: Int) -> String {
            let n = numbers.isEmpty ? String(i + 1) : numbers[i]
            return n == "弱起" ? n : "第 \(n) 小节"
        }
        if tempoChange {
            return manual((1...bars.count).contains(tempoBar) ? title(tempoBar - 1) + "有速度变化" : "谱中有速度变化")
        }
        guard bpm.isFinite, (30...325).contains(bpm) else { return manual("无法确定谱速") }
        var durations = [Int](), units = [Int]()
        var meter = bars[0][0]
        if !(2...4).contains(meter) { meter = 1 }
        var order = [Int]()
        var start: Int?
        var implicit = 0
        for (i, m) in bars.enumerated() {
            let kind = [2: "是自由时值", 3: "有延长记号", 4: "有特殊跳转", 5: "有不同结尾", 6: "的声部超出小节线"]
            if m[4] != 0 { return manual(title(i) + (kind[m[4]] ?? "的时值不明确")) }
            guard m[1].nonzeroBitCount == 1 else { return manual(title(i) + "的拍号无法换算") }
            let unit = 3840 / m[1]
            let span = ticks.isEmpty ? m[0] * unit : ticks[i]
            guard (1...(m[0] * unit)).contains(span) else { return manual(title(i) + "的时值与拍号冲突") }
            if m[0] != meter || m[1] != 4 || span != meter * 960 { meter = 1 }
            durations.append(span)
            units.append(unit)
            if m[2] == 1 {
                guard start == nil else { return manual(title(i) + "有嵌套反复") }
                start = i
            }
            order.append(i)
            if m[3] != 0 {
                let from = start ?? implicit
                guard (2...32).contains(m[3]), from <= i,
                      order.count + (i - from + 1) * (m[3] - 1) <= 8192 else { return manual(title(i) + "反复次数或范围异常") }
                for _ in 1..<m[3] { order.append(contentsOf: from...i) }
                start = nil
                implicit = i + 1
            }
            guard order.count <= 8192 else { return manual("反复段过长") }
        }
        if let start { return manual(title(start) + "的反复记号未闭合") }
        return GpCourse(meter: meter, order: order, durations: durations, units: units, numbers: numbers)
    }
}

struct GpPlace: Equatable {
    var bar: Int
    var visit: Int
    var pass: Int
    var passes: Int
    var beat: Double
    var unit: Int
    var number: String
    var printed: Int { Int(floor((beat * 960 + 1e-7) / Double(unit))) }
    var label: String {
        (number == "弱起" ? number : number + " 小节") + " · \(printed + 1) 拍" + (passes > 1 ? " · 第 \(pass) 遍" : "")
    }
}

// All coordinates are in performed order, in integral ticks until the last conversion.
// A pickup or an odd meter can shorten a measure without losing strict following.
struct GpCourse {
    let meter: Int
    let order: [Int]
    let durations: [Int]
    let units: [Int]
    let starts: [Int]
    let visits: [[Int]]
    let passes: [Int]
    let numbers: [String]
    let warning: String?
    var length: Double { Double(starts.last ?? 0) / 960 }

    init(meter: Int, order: [Int], durations: [Int], units: [Int], numbers: [String], warning: String? = nil) {
        self.meter = meter
        self.order = order
        self.durations = durations
        self.units = units
        self.warning = warning
        self.numbers = numbers
        var cursor = [0], positions = [[Int]](repeating: [], count: durations.count), pass = [Int]()
        for (v, bar) in order.enumerated() {
            cursor.append(cursor[v] + durations[bar])
            positions[bar].append(v)
            pass.append(positions[bar].count)
        }
        starts = cursor
        visits = positions
        passes = pass
    }

    func accepts(_ n: Int) -> Bool { (1...12).contains(n) && (meter == 1 || meter == n) }
    func number(_ bar: Int) -> String { numbers.indices.contains(bar) ? numbers[bar] : String(bar + 1) }
    func point(_ visit: Int, _ printedBeat: Int) -> Double? {
        guard order.indices.contains(visit), (0...254).contains(printedBeat) else { return nil }
        let bar = order[visit]
        let delta = printedBeat * units[bar]
        guard delta < durations[bar] else { return nil }
        return Double(starts[visit] + delta) / 960
    }
    func at(_ position: Double) -> GpPlace? {
        guard position >= 0 && position < length && position.isFinite else { return nil }
        let tick = Int(floor(position * 960 + 1e-7))
        var low = 0, high = order.count
        while low + 1 < high {
            let mid = (low + high) / 2
            if starts[mid] <= tick { low = mid } else { high = mid }
        }
        let bar = order[low]
        return GpPlace(bar: bar, visit: low, pass: passes[low], passes: visits[bar].count,
                       beat: max(0, position - Double(starts[low]) / 960), unit: units[bar], number: number(bar))
    }
    func nextActive(track: GpTrack, after: Int) -> Int? {
        let bars = Set(track.active)
        return order.indices.first { $0 > after && bars.contains(order[$0]) }
    }
    func endUs(_ grid: BeatGrid, offset: Double) -> Micros {
        guard warning == nil, accepts(grid.beatsPerBar), offset.isFinite,
              offset >= -9999 * Double(grid.beatsPerBar), offset < length else { return 0 }
        return Micros(ceil((length - offset) * grid.step))
    }
    func align(visit: Int, beat: Int, bar: Int, count: Int, grid: BeatGrid) -> GpAlignment? {
        guard warning == nil, accepts(grid.beatsPerBar), (1...9999).contains(bar),
              (1...grid.beatsPerBar).contains(count), let here = point(visit, beat) else { return nil }
        let offset = here - Double((bar - 1) * grid.beatsPerBar + count - 1)
        return GpAlignment(offset: offset, meter: grid.beatsPerBar, tempo: grid.tempo, visit: visit, beat: beat)
    }
    static func beat(_ us: Micros, _ grid: BeatGrid) -> Double {
        let raw = Double(us - grid.anchorUs) / grid.step
        let next = ceil(raw * 960) / 960
        return floor(next * grid.step) <= Double(us - grid.anchorUs) ? next : raw
    }
}

struct GpAlignment: Codable, Equatable {
    var offset: Double
    var meter: Int
    var tempo: Double
    var visit: Int
    var beat: Int
    func fits(_ grid: BeatGrid, _ course: GpCourse) -> Bool {
        meter == grid.beatsPerBar && tempo == grid.tempo && course.endUs(grid, offset: offset) > 0 &&
            course.point(visit, beat) != nil
    }
}

struct GpViewState: Codable, Equatable {
    var track = 0
    var zoom = 85
    var layout: GpLayout = .automatic
    var profile = 0
    var valid: Bool { (0...63).contains(track) && (55...180).contains(zoom) && (0...2).contains(profile) }
}
