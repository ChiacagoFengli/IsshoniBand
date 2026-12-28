import Foundation

enum FollowMode: String, CaseIterable, Identifiable {
    case sync = "同步"
    case beat = "对拍"
    case free = "自由"
    var id: String { rawValue }
}

struct FileGrid: Equatable {
    var anchor: Micros
    var step: Double
    var meter: Int

    static func video(_ choice: TrackChoice, room: BeatGrid) -> Self {
        var base = choice.timingBase ?? room
        base.beatsPerBar = choice.sourceBeatsPerBar ?? choice.point?.savedBeatsPerBar ?? room.beatsPerBar
        let point = choice.point?.resolved(base) ?? ScorePoint()
        let step = base.step * point.timing(base).rate
        let k = (point.bar - 1) * base.beatsPerBar + min(point.beat, base.beatsPerBar) - 1
        return Self(anchor: point.fileUs - Micros(floor(Double(k) * step)), step: step, meter: base.beatsPerBar)
    }
    func time(_ k: Int) -> Micros { anchor + Micros(floor(Double(k) * step)) }
    func index(_ timeUs: Micros) -> Int {
        let guess = Int(floor(Double(timeUs - anchor) / step))
        if time(guess + 1) <= timeUs { return guess + 1 }
        return time(guess) > timeUs ? guess - 1 : guess
    }
    func move(_ head: Micros, beats: Int, playing: Bool) -> Micros {
        let back = !playing && beats < 0
        let k = index(head - (back ? 1 : 0))
        let unit = abs(beats) > 1 ? meter : 1
        let first = k - (k % unit + unit) % unit
        return time(first + beats + (back ? unit : 0))
    }
}

struct ScoreContext: Equatable {
    let room: RoomPlan
    let now: Micros
    let offset: Micros
    var lead: Micros = 0
    var host: Micros { now - offset }
    var moment: RoomPlan.Moment { room.moment(host) }
}

struct FreeHead: Equatable {
    var point: Micros = 0
    var starts: Micros = 0
    var playing = false
    func at(_ now: Micros) -> Micros { point + (playing ? max(0, now - starts) : 0) }
}

// The two viewers use the same state machine. A zero beat shift is still following.
// No method on this type mutates a Room or sends a transport command.
struct ScoreMotion: Equatable {
    var duration: Micros
    var fileGrid: FileGrid
    var mapping: TrackTiming
    private(set) var mode = FollowMode.sync
    private(set) var shift: Int?
    private(set) var free = FreeHead()

    var following: Bool { mode == .beat && shift != nil }
    var detached: Bool { mode == .free || (mode == .beat && shift != 0) }
    func playing(_ c: ScoreContext) -> Bool {
        mode == .sync || following ? c.room.playing : free.playing && free.at(c.now) < duration
    }
    func timing(_ room: RoomPlan) -> TrackTiming? {
        if mode == .sync { return mapping }
        guard let shift, mode == .beat else { return nil }
        return locked(shift, room)
    }
    private func locked(_ beats: Int, _ room: RoomPlan) -> TrackTiming {
        TrackTiming(fileUs: fileGrid.anchor + Micros((Double(beats) * fileGrid.step).rounded()),
                    scoreUs: room.grid.anchorUs, rate: fileGrid.step / room.grid.step)
    }
    func raw(_ c: ScoreContext) -> Micros {
        if let timing = timing(c.room) { return timing.file(at: c.moment.video) }
        return free.at(c.now)
    }
    func head(_ c: ScoreContext) -> Micros { raw(c).limited(0, duration) }

    private func snap(_ position: Micros, _ c: ScoreContext, lead: Micros = 0) -> Int? {
        let roomUs = c.room.moment(c.host + lead).video
        let x = Double(position - fileGrid.anchor) / fileGrid.step
        let y = Double(roomUs - c.room.grid.anchorUs) / c.room.grid.step
        let diff = Int(floor(x - y + 0.5))
        let target = locked(diff, c.room).file(at: roomUs)
        if target >= 0 && target < duration { return diff }
        let other = diff + (target < 0 ? 1 : -1)
        let check = locked(other, c.room).file(at: roomUs)
        return check >= 0 && check < duration ? other : nil
    }

    private mutating func park(_ file: Micros, running: Bool = false, start: Micros = 0) {
        let clamped = file.limited(0, duration)
        shift = nil
        free = FreeHead(point: clamped, starts: start, playing: running && clamped < duration)
    }
    mutating func select(_ next: FollowMode, _ c: ScoreContext) {
        guard next != mode else { return }
        let previous = mode
        let file = c.room.state == .stopped && previous == .sync ? 0 : head(c)
        let running = playing(c)
        mode = next
        switch next {
        case .sync: park(0)
        case .free: park(file, running: running, start: c.now)
        case .beat:
            park(file)
            if previous == .sync && c.room.state != .stopped && file < duration {
                if file == 0 && locked(0, c.room).file(at: c.moment.video) < 0 { shift = 0 }
                else { shift = snap(file, c) }
            } else if running && c.room.playing { shift = snap(file, c) }
        }
    }
    mutating func roomChanged(_ plan: RoomPlan) {
        if following && plan.state == .stopped { park(0) }
    }

    mutating func toggle(_ c: ScoreContext) {
        guard mode != .sync, !following else { return }
        let file = head(c)
        if playing(c) && file < duration { park(file); return }
        let start = file == duration ? 0 : file
        if mode == .free { park(start, running: true, start: c.now + c.lead) }
        else if c.room.playing { shift = snap(start, c, lead: c.lead) }
    }

    @discardableResult mutating func move(by beats: Int, _ c: ScoreContext) -> Bool {
        guard beats != 0 else { return false }
        if mode == .sync {
            guard c.room.playing, c.room.loop == nil else { return false }
            var candidate = self
            candidate.select(.beat, c)
            guard candidate.following, candidate.move(by: beats, c) else { return false }
            self = candidate
            return true
        }
        if mode == .beat, let shift {
            let next = locked(shift + beats, c.room).file(at: c.moment.video)
            if next >= duration || next < 0 && (beats < 0 || raw(c) >= 0) { return false }
            self.shift = shift + beats
            return true
        }
        let position = head(c)
        if mode == .beat {
            let target = position + Micros((Double(beats) * fileGrid.step).rounded())
            guard (0...duration).contains(target) else { return false }
            park(target)
            return true
        }
        let running = playing(c)
        let next = fileGrid.move(position, beats: beats, playing: running).limited(0, duration)
        if next == position { return false }
        park(next, running: running, start: c.now + c.lead)
        return true
    }

    mutating func jump(_ file: Micros, _ c: ScoreContext, resume: Bool = false) {
        guard mode != .sync else { return }
        if following { if let next = snap(file, c) { shift = next } }
        else { park(file, running: mode == .free && resume && playing(c), start: c.now) }
    }
}

extension GpCourse {
    func frame(_ motion: ScoreMotion, _ c: ScoreContext, offset: Double, source: BeatGrid,
               browsing: Bool, resume: Bool, enabled: Bool) -> GpFrame {
        let synced = motion.mode == .sync || motion.following
        guard warning == nil, !synced || enabled else { return GpFrame() }
        let delta = offset + Double(motion.shift ?? 0)
        func position(_ us: Micros) -> Double { GpCourse.beat(us, c.room.grid) + delta }
        let point = synced ? position(c.moment.video) : GpCourse.beat(motion.head(c), source)
        var loop: [Double]?
        if synced, let cycle = c.room.loop {
            let a = position(cycle.startUs), end = position(cycle.endUs)
            let from = position(c.room.grid.countStart(cycle.startUs))
            if a < length && end > 0 && end > from { loop = [max(0, from), end, max(0, a)] }
        }
        let moving = synced ? c.moment.us >= c.moment.music : c.now >= motion.free.starts
        let step = motion.playing(c) && moving ? (synced ? c.room.grid.step : source.step) : 0
        return GpFrame(place: at(point), follow: !browsing, resume: resume, step: step,
                       waiting: point < 0, loop: loop, wrapped: synced && c.moment.turn > 0)
    }
}
