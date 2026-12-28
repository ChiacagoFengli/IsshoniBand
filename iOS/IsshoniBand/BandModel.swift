import SwiftUI
import AVFoundation

enum ViewerKind: String, Identifiable {
    case video, gp
    var id: String { rawValue }
    var title: String { self == .gp ? "GP 谱" : "视频谱" }
}

@MainActor final class BandModel: ObservableObject {
    let prefs: Preferences
    let room: Room
    let library: Library
    let exchange: RoomFiles
    let output = Playback()
    @Published private(set) var openedID: String?
    @Published private(set) var track: TrackChoice?
    @Published private(set) var score: ScoreChoice?
    @Published private(set) var source: MediaSource?
    @Published private(set) var course: GpCourse?
    @Published private(set) var loading = false
    @Published var viewer: ViewerKind?
    @Published private(set) var motion: ScoreMotion?
    @Published var warning: String?
    private var operation = identifier()
    private var personalEnd: Task<Void, Never>?
    private var lastPlan: RoomPlan?
    private var lastLead = 0
    private var appActive = true

    init(preferences: Preferences? = nil, library: Library? = nil) {
        let r = Room()
        let storage = library ?? Library()
        room = r
        self.library = storage
        prefs = preferences ?? Preferences()
        exchange = RoomFiles(room: r, library: storage)
        output.failed = { [weak self] reason in self?.warning = reason }
        output.routeChanged = { [weak self] in self?.report() }
        prefs.changed = { [weak self] in
            self?.screen()
            self?.refresh()
        }
        room.didUpdate = { [weak self] in self?.refresh() }
        room.didChangeSong = { [weak self] in
            guard let self else { return }
            let hadFiles = self.track != nil || self.score != nil
            self.resetSelection()
            if hadFiles { self.warning = "主机已换曲，请重新选择本机分轨或 GP 谱。" }
        }
        room.didLeave = { [weak self] in
            self?.resetSelection()
            UIApplication.shared.isIdleTimerDisabled = false
        }
    }

    var trackFile: LocalFile? { library.catalog.file(track?.id) }
    var scoreFile: LocalFile? { library.catalog.file(score?.id) }
    var opened: Song? { library.catalog.song(openedID) }
    var name: String { prefs.view.name.label(limit: 60).isEmpty ? "乐手" : prefs.view.name.label(limit: 60) }
    var grid: BeatGrid { room.plan.grid }
    var timing: TrackTiming { track?.timing(grid, initialOffset: prefs.mix.initialOffset) ?? TrackTiming() }
    // Keep the parsed repeat map out of the 30 Hz render loop.
    var originalScoreGrid: BeatGrid? {
        guard let course else { return nil }
        return scoreFile?.sourceGrid(course)
    }
    var alignment: GpAlignment? {
        guard let course, let a = score?.alignment, a.fits(grid, course) else { return nil }
        return a
    }
    var scoreEnd: Micros {
        guard let alignment, let course else { return 0 }
        return course.endUs(grid, offset: alignment.offset)
    }
    var scoreReady: Bool { alignment != nil }
    var lead: Micros { RoomPlan.lead(prefs.mix.lead(output.queueMS)) }
    var mayEdit: Bool { !loading && !library.importing && !room.plan.playing && !exchange.busy }

    func screen(_ active: Bool? = nil) {
        if let active { appActive = active }
        UIApplication.shared.isIdleTimerDisabled = appActive && room.joined && prefs.view.keepAwake
    }
    func beginPractice() {
        room.practice(name: name)
        refresh()
    }
    func startHost(_ title: String) async {
        do {
            try await room.host(name: name, title: title)
            refresh()
        } catch is CancellationError { }
        catch { warn(error) }
    }
    func warn(_ error: Error) {
        if error is CancellationError { return }
        warning = (error as? BandError)?.message ?? "操作未完成。\(error.localizedDescription.prefix(110))"
    }
    func perform(_ body: () throws -> Void) {
        do { try body() } catch { warn(error) }
    }
    private func resetSelection() {
        operation = identifier()
        loading = false
        openedID = nil
        track = nil
        score = nil
        source = nil
        course = nil
        viewer = nil
        motion = nil
        lastPlan = nil
        personalEnd?.cancel()
        personalEnd = nil
        output.stop()
    }

    func report() {
        guard room.role != .idle else { return }
        let title = [trackFile?.name, scoreFile?.name].compactMap { $0 }.joined(separator: " + ")
        let lead = prefs.mix.lead(output.queueMS)
        lastLead = lead
        let located = (track == nil || track?.point != nil) && (score == nil || scoreReady) && !title.isEmpty
        let review = track?.review(grid) == true || (score?.alignment != nil && !scoreReady)
        let trackEnd = timing.end(source?.duration ?? 0)
        room.report(LocalTrack(name: title, endUs: max(trackEnd, scoreEnd), located: located, review: review, leadMs: lead))
    }
    func refresh() {
        guard room.role != .idle else { return }
        if lastPlan != room.plan {
            let old = lastPlan
            lastPlan = room.plan
            if old?.grid != grid, let viewer {
                motion = makeMotion(viewer)
            } else { motion?.roomChanged(room.plan) }
            if room.plan.playing && exchange.busy { exchange.cancel() }
            report()
            watchPersonalEnd()
        } else if lastLead != prefs.mix.lead(output.queueMS) { report() }
        var state = AudioPlan(plan: room.plan, offset: room.offset, ready: room.ready,
                              timing: timing, mix: prefs.mix, personal: room.role == .solo)
        if viewer == .video, let motion, motion.mode != .sync {
            if let mapping = motion.timing(room.plan) { state.timing = mapping }
            else { state.independent = motion.free }
        }
        output.apply(state)
    }
    private func watchPersonalEnd() {
        personalEnd?.cancel()
        personalEnd = nil
        guard room.role == .solo, room.plan.playing, room.plan.loop == nil, room.duration > 0 else { return }
        let epoch = room.plan.epoch
        personalEnd = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(50))
                guard let self, !Task.isCancelled, self.room.plan.epoch == epoch else { return }
                let end = self.room.duration
                if end > 0 && self.room.position() >= end {
                    self.room.pause()
                    self.room.seek(end)
                    return
                }
            }
        }
    }
    func toggleRoom() {
        guard room.authority else { return }
        if room.plan.playing { room.pause() }
        else if mayEdit { room.play() }
    }
    func context(_ now: Micros = monotonicUs()) -> ScoreContext {
        ScoreContext(room: room.plan, now: now, offset: room.offset, lead: lead)
    }
    func makeMotion(_ kind: ViewerKind) -> ScoreMotion? {
        switch kind {
        case .video:
            guard let source, source.video, let track else { return nil }
            return ScoreMotion(duration: source.duration, fileGrid: .video(track, room: grid), mapping: timing)
        case .gp:
            guard let course else { return nil }
            let base = originalScoreGrid ?? grid
            let anchor = Micros(((alignment?.offset ?? 0) * base.step).rounded())
            let local = FileGrid(anchor: anchor, step: base.step, meter: course.meter)
            let map = TrackTiming(fileUs: anchor, scoreUs: 0, rate: base.step / grid.step)
            return ScoreMotion(duration: course.endUs(base, offset: 0), fileGrid: local, mapping: map)
        }
    }
    func openViewer(_ kind: ViewerKind) {
        guard let value = makeMotion(kind) else { return }
        motion = value
        viewer = kind
    }
    func closeViewer() {
        viewer = nil
        motion = nil
        refresh()
    }
    func moveScore(_ action: (inout ScoreMotion, ScoreContext) -> Void) {
        guard var value = motion else { return }
        action(&value, context())
        motion = value
        refresh()
    }
    func stepScore(_ beats: Int) {
        guard let current = motion else { return }
        if current.mode == .sync && !room.plan.playing {
            if room.authority { room.step(beats) }
            return
        }
        moveScore { motion, context in
            if !motion.move(by: beats, context) {
                warning = room.plan.loop != nil ? "循环中请先结束循环。" : "已到谱面边界。"
            }
        }
    }

    // MARK: Song and track selection

    func openSong(_ song: Song?) async {
        guard room.authority, mayEdit else { return }
        let key = identifier()
        operation = key
        loading = true
        defer { if operation == key { loading = false } }
        do {
            var media: MediaSource?
            var part: TrackChoice?
            var gp: ScoreChoice?
            var path: GpCourse?
            if let song {
                if let id = song.selectedTrack, let file = library.catalog.file(id) {
                    part = song.tracks.first { $0.id == id }
                    media = try await MediaSource.open(library.disk.url(file))
                }
                if let id = song.selectedScore, let file = library.catalog.file(id) {
                    gp = song.scores.first { $0.id == id }
                    path = try file.gp?.course()
                }
            }
            guard operation == key, !Task.isCancelled, room.authority, !room.plan.playing else { return }
            track = part
            score = gp
            source = media
            course = path
            openedID = song?.id
            output.select(media)
            room.load(song?.preset ?? TrackPreset(name: ""))
            report()
            if let ids = song?.loopIDs, ids.count == 2, room.canLoop {
                room.setLoop(ids[0], ids[1])
            }
            refresh()
        } catch { warn(error) }
    }
    func pick(_ file: LocalFile) async {
        guard mayEdit, library.catalog.file(file.id) != nil else { return }
        let key = identifier()
        operation = key
        loading = true
        defer { if operation == key { loading = false } }
        do {
            if let gp = file.gp {
                let path = try gp.course()
                let useScoreGrid = room.role == .solo && track == nil && openedID == nil
                if useScoreGrid, let base = file.sourceGrid(path), room.range == nil {
                    room.updateGrid(grid.adopting(base, continuous: path.meter == 1))
                }
                var choice = opened?.scores.first(where: { $0.id == file.id }) ??
                    ScoreChoice(id: file.id, alignment: file.alignment)
                if choice.alignment == nil && path.accepts(grid.beatsPerBar) && path.warning == nil {
                    choice.alignment = path.align(visit: 0, beat: 0, bar: 1, count: 1, grid: grid)
                }
                course = path
                score = choice
            } else {
                let media = try await MediaSource.open(library.disk.url(file))
                guard key == operation, !room.plan.playing, !Task.isCancelled else { return }
                let choice = opened?.tracks.first(where: { $0.id == file.id }) ?? file.track ?? TrackChoice(id: file.id)
                if room.role == .solo && openedID == nil && score == nil, var base = choice.timingBase {
                    base.countInBeats = grid.count
                    room.updateGrid(base)
                }
                source = media
                track = choice
                output.select(media)
            }
            changedSelection()
        } catch { warn(error) }
    }

    func unpick(score isScore: Bool) {
        guard mayEdit else { return }
        if isScore { score = nil; course = nil }
        else { track = nil; source = nil; output.select(nil) }
        changedSelection()
    }
    private func changedSelection() {
        if let viewer { motion = makeMotion(viewer) }
        persistOpened()
        report()
        refresh()
    }
    func locate(_ choice: TrackChoice) {
        guard choice.id == track?.id, mayEdit else { return }
        if let point = choice.point, !point.valid { warning = "定位信息无效。"; return }
        track = choice
        if openedID == nil { perform { try library.modify(choice.id) { $0.track = choice } } }
        changedSelection()
    }
    func align(_ alignment: GpAlignment?) {
        guard var choice = score, !room.plan.playing else { return }
        choice.alignment = alignment
        score = choice
        if openedID == nil { perform { try library.modify(choice.id) { $0.alignment = alignment } } }
        changedSelection()
    }
    func changeView(_ value: GpViewState) {
        guard let id = score?.id, value.valid else { return }
        perform { try library.modify(id) { $0.display = value } }
    }
    func setGrid(_ newGrid: BeatGrid) {
        guard room.authority, mayEdit else { return }
        room.updateGrid(newGrid)
        persistOpened()
    }
    func changeMarks(_ marks: [Mark]) {
        guard room.authority else { return }
        room.edit(marks)
        persistOpened()
    }
    func currentSong(named name: String, copy: Bool = false) -> Song {
        var value = opened ?? Song(preset: TrackPreset(name: name))
        if copy { value.id = identifier() }
        value.preset = room.preset(named: name)
        value.choose(track)
        value.choose(score)
        if let range = room.range { value.loopIDs = [range.a, range.b] }
        else if room.canLoop { value.loopIDs = [] }
        // Solo playback uses local click preferences and leaves the saved
        // rehearsal-wide click policy intact for the next host session.
        if room.role == .solo, let previous = opened?.preset {
            value.preset.clickEnabled = previous.clickEnabled
            value.preset.countOnly = previous.countOnly
        }
        return value
    }
    func persistOpened() {
        guard let opened, room.authority else { return }
        let value = currentSong(named: opened.name)
        perform { try library.storeSong(value) }
    }
    func save(as name: String) {
        guard mayEdit, room.authority, !name.label().isEmpty else { return }
        let value = currentSong(named: name, copy: true)
        perform {
            try library.storeSong(value)
            openedID = value.id
            room.edit(room.book.items, name: opened?.name)
        }
    }
}

extension View {
    @MainActor func bandEnvironment(_ model: BandModel) -> some View {
        environmentObject(model)
            .environmentObject(model.room)
            .environmentObject(model.prefs)
            .environmentObject(model.library)
            .environmentObject(model.exchange)
    }
}

func timeText(_ us: Micros, precise: Bool = false) -> String {
    let value = max(0, us) / 1000
    let base = String(format: "%lld:%02lld", value / 60000, value / 1000 % 60)
    return precise ? base + String(format: ".%03lld", value % 1000) : base
}
