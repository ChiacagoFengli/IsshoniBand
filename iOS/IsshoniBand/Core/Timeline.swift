import Foundation

// All positions and timestamps are signed microseconds. Count-ins can start below zero.
typealias Micros = Int64
// Synchronize elapsed intervals since this app clock was created. Neither
// device uptime nor wall-clock time needs to travel in the rehearsal protocol.
private let sessionOriginUs = Micros(DispatchTime.now().uptimeNanoseconds / 1_000)
func elapsedUs(_ timestamp: Micros) -> Micros { max(1, timestamp - sessionOriginUs) }
func monotonicUs() -> Micros { elapsedUs(Micros(DispatchTime.now().uptimeNanoseconds / 1_000)) }
func identifier() -> String { UUID().uuidString.lowercased() }

extension Comparable {
    func limited(_ lo: Self, _ hi: Self) -> Self { min(max(self, lo), max(lo, hi)) }
}

struct BeatGrid: Codable, Equatable {
    var bpm = 120
    var beatsPerBar = 4
    var anchorUs: Micros = 0
    var active = true
    var countInBars = 0
    var autoBpmCenti: Int?
    var countOnly = false
    var countInBeats: Int?

    var valid: Bool {
        (30...325).contains(bpm) && (1...12).contains(beatsPerBar) && anchorUs == 0 &&
        (0...8).contains(countInBars) && (0...96).contains(countInBeats ?? 0) &&
        (3000...32500).contains(autoBpmCenti ?? 12000)
    }
    var tempo: Double { autoBpmCenti.map { Double($0) / 100 } ?? Double(bpm) }
    var step: Double { 60_000_000 / tempo }
    var count: Int { (countInBeats ?? countInBars * beatsPerBar).limited(0, 96) }
    var tempoText: String { autoBpmCenti == nil ? "\(bpm)" : String(format: "%.2f", tempo) }
    var meterText: String { beatsPerBar == 1 ? "单拍" : "每小节 \(beatsPerBar) 拍" }

    func adopting(_ source: Self, continuous: Bool) -> Self {
        var copy = self
        copy.bpm = source.bpm
        copy.autoBpmCenti = source.autoBpmCenti
        if !continuous { copy.beatsPerBar = source.beatsPerBar }
        return copy
    }
    var practice: Self {
        var copy = self
        copy.active = true
        copy.countOnly = false
        return copy
    }
    func time(_ index: Int) -> Micros { anchorUs + Micros(floor(Double(index) * step)) }
    func index(at timeUs: Micros) -> Int {
        let k = Int(floor(Double(timeUs - anchorUs) / step))
        if time(k + 1) <= timeUs { return k + 1 }
        return time(k) > timeUs ? k - 1 : k
    }
    func beatInBar(_ k: Int) -> Int { (k % beatsPerBar + beatsPerBar) % beatsPerBar }
    func barStart(_ us: Micros) -> Micros {
        let k = index(at: max(0, us))
        return time(k - beatInBar(k))
    }
    func countStart(_ entry: Micros) -> Micros {
        guard count > 0 else { return entry }
        let first = Int(ceil(Double(entry - anchorUs) / step - 1e-9)) - count
        return max(time(first - 1) + 1, min(entry - Micros(floor(step * Double(count))), time(first)))
    }
    func label(_ us: Micros) -> String {
        let k = index(at: max(0, us))
        return beatsPerBar == 1 ? "第 \(k + 1) 拍" : "\(k / beatsPerBar + 1) 小节 · \(beatInBar(k) + 1) 拍"
    }
    func move(_ us: Micros, by beats: Int, playing: Bool) -> Micros {
        guard beats != 0 else { return us }
        let k = index(at: us - (beats < 0 && !playing ? 1 : 0))
        let unit = abs(beats) > 1 ? beatsPerBar : 1
        let origin = unit == 1 ? k : k - beatInBar(k)
        let target = origin + beats + (beats < 0 && !playing ? unit : 0)
        return max(0, time(target))
    }
}

struct Mark: Codable, Equatable, Identifiable {
    var id = identifier()
    var positionMs: Micros
    var name = ""
    var bar: Int?
    var beat: Int?
    var valid: Bool {
        !id.isEmpty && id.utf8.count <= 256 && name.utf16.count <= 256 &&
        (0...86_400_000).contains(positionMs) && (bar == nil) == (beat == nil) &&
        (1...1_000_000).contains(bar ?? 1) && (1...12).contains(beat ?? 1)
    }
    func exact(_ grid: BeatGrid) -> Micros {
        guard let bar, let beat else { return positionMs * 1000 }
        return max(0, grid.time((bar - 1) * grid.beatsPerBar + min(beat, grid.beatsPerBar) - 1))
    }
    mutating func remap(from: BeatGrid, to: BeatGrid) {
        guard let b = bar, let n = beat else { return }
        if (from.beatsPerBar == 1) != (to.beatsPerBar == 1) {
            let k = (b - 1) * from.beatsPerBar + min(n, from.beatsPerBar) - 1
            bar = k / to.beatsPerBar + 1
            beat = k % to.beatsPerBar + 1
        }
        positionMs = exact(to) / 1000
    }
}

struct RoomMarks: Codable, Equatable {
    var revision: Int64 = 0
    var presetName = ""
    var items: [Mark] = []
    var songId = ""
    var valid: Bool {
        items.count <= 4096 && items.allSatisfy(\.valid) && Set(items.map(\.id)).count == items.count
    }
}

struct PracticeLoop: Codable, Equatable {
    var a: String
    var b: String
    var startUs: Micros
    var endUs: Micros
    var valid: Bool {
        !a.isEmpty && a != b && startUs >= 0 && endUs <= 2_500_000_000_000 && endUs - startUs >= 5000
    }
    static func between(_ a: Mark, _ b: Mark, _ grid: BeatGrid, duration: Micros = 0) -> Self? {
        let result = Self(a: a.id, b: b.id, startUs: a.exact(grid), endUs: b.exact(grid))
        guard result.valid, duration == 0 || result.endUs <= duration else { return nil }
        return result
    }
}

struct RoomPlan: Codable, Equatable {
    enum State: String, Codable { case stopped = "STOPPED", paused = "PAUSED", playing = "PLAYING" }
    var epoch: Int64 = 0
    var state: State = .stopped
    var positionUs: Micros = 0
    var startAtHostUs: Micros = 0
    var musicFromUs: Micros = 0
    var clicksFromUs: Micros = 0
    var grid = BeatGrid()
    var loop: PracticeLoop?
    var targetUs: Micros = 0
    var playing: Bool { state == .playing }
    var valid: Bool {
        guard grid.valid, loop?.valid != false, (0...1_000_000_000_000_000).contains(startAtHostUs),
              (0...1_000_000_000_000_000).contains(epoch) else { return false }
        return [positionUs, musicFromUs, clicksFromUs, targetUs].allSatisfy { (-200_000_000...2_500_000_000_000).contains($0) }
    }

    struct Moment: Equatable {
        let us: Micros
        let turn: Micros
        let music: Micros
        let clicks: Micros
        let target: Micros
        var video: Micros { max(us, music) }
    }

    func moment(_ host: Micros) -> Moment {
        guard playing else {
            return Moment(us: positionUs, turn: 0, music: positionUs, clicks: positionUs, target: positionUs)
        }
        let elapsed = positionUs + host - startAtHostUs
        guard let loop, elapsed >= loop.endUs else {
            return Moment(us: elapsed, turn: 0, music: musicFromUs, clicks: clicksFromUs, target: targetUs)
        }
        let start = grid.countStart(loop.startUs)
        let length = max(1, loop.endUs - start)
        let after = elapsed - loop.endUs
        return Moment(us: start + after % length, turn: 1 + after / length,
                      music: start, clicks: start, target: loop.startUs)
    }

    static func lead(_ milliseconds: Int) -> Micros { Micros(max(600, milliseconds.limited(0, 4000) + 200)) * 1000 }
    func started(at host: Micros, point: Micros, range: PracticeLoop? = nil, direct: Bool = false) -> Self {
        let clamped = range.map { point.limited($0.startUs, $0.endUs - 1) } ?? max(0, point)
        let target = direct ? clamped : max(grid.barStart(clamped), range?.startUs ?? 0)
        let origin = direct ? target : grid.countStart(target)
        return Self(epoch: epoch + 1, state: .playing, positionUs: origin, startAtHostUs: host,
                    musicFromUs: origin, clicksFromUs: origin, grid: grid, loop: range, targetUs: target)
    }
    func paused(at host: Micros) -> Self {
        let m = moment(host)
        var result = seek(max(m.target, m.us))
        result.state = .paused
        result.loop = loop
        return result
    }
    func seek(_ us: Micros) -> Self {
        let point = max(0, us)
        return Self(epoch: epoch + 1, state: .paused, positionUs: point, musicFromUs: point,
                    clicksFromUs: point, grid: grid, targetUs: point)
    }
    func withoutLoop(at host: Micros) -> Self {
        guard loop != nil else { return self }
        let m = moment(host)
        var next = self
        next.epoch += 1
        next.loop = nil
        if playing && m.turn > 0 {
            next.positionUs = m.music
            next.startAtHostUs = host - (m.us - m.music)
            next.musicFromUs = m.music
            next.clicksFromUs = m.clicks
            next.targetUs = m.target
        }
        return next
    }
}

// Same sign as Android ClockSync: local time minus host time.
struct ClockFilter {
    private struct Sample { var offset: Micros; var rtt: Micros }
    private var samples: [Sample] = []
    private var jumps: [Sample] = []
    private(set) var roomID = ""
    var ready: Bool { samples.count >= 5 }
    private var best: Sample? { samples.min { $0.rtt < $1.rtt } }
    var offset: Micros { best?.offset ?? 0 }
    var latency: Micros { best?.rtt ?? 0 }
    mutating func connect(_ id: String) {
        if id.isEmpty || roomID != id { samples.removeAll() }
        jumps.removeAll()
        roomID = id
    }
    mutating func measure(_ t1: Micros, _ t2: Micros, _ t3: Micros, _ t4: Micros) {
        guard t1 >= 0, t1 <= t4, t4 - t1 <= 4_000_000, t2 > 0, t3 >= t2, t3 < 1_000_000_000_000_000 else { return }
        let rtt = (t4 - t1) - (t3 - t2)
        guard (0...3_000_000).contains(rtt) else { return }
        let offset = ((t1 - t2) + (t4 - t3)) / 2
        let sample = Sample(offset: offset, rtt: rtt)
        if ready, let best, abs(offset - best.offset) > 100_000 + (rtt + best.rtt) / 2 {
            if let first = jumps.first, abs(first.offset - offset) > 30_000 + (rtt + first.rtt) / 2 {
                jumps.removeAll()
            }
            jumps.append(sample)
            guard jumps.count >= 3 else { return }
            samples = jumps
        } else {
            samples.append(sample)
            if samples.count > 16 { samples.removeFirst() }
        }
        jumps.removeAll()
    }
}
