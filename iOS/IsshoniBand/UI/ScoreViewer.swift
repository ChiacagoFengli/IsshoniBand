import SwiftUI

private enum ReaderPanel: String, Identifiable {
    case options = "看谱设置"
    case point = "选择谱面拍点"
    case marks = "跳转书签"
    case mix = "本机混音"
    case layout = "控制条布局"
    var id: String { rawValue }
}

struct ScoreViewer: View {
    let kind: ViewerKind
    @EnvironmentObject private var model: BandModel
    @EnvironmentObject private var room: Room
    @EnvironmentObject private var prefs: Preferences
    @EnvironmentObject private var library: Library
    @State private var visible = true
    @State private var browsing = false
    @State private var resume = false
    @State private var ready = false
    @State private var missing = false
    @State private var failure: String?
    @State private var panel: ReaderPanel?
    @State private var confirmExit = false
    @State private var pickedBar = 0
    @State private var pickedBeat = 0
    @State private var pickedVisit = 0
    @State private var hideTask: Task<Void, Never>?
    @State private var drag: Double?
    @State private var fill = false
    @State private var scale = 1.0
    @State private var origin = CGSize.zero
    @GestureState private var zoom = 1.0
    @GestureState private var pan = CGSize.zero

    private var gp: Bool { kind == .gp }
    private var file: LocalFile? { gp ? model.scoreFile : model.trackFile }
    private var mode: FollowMode { model.motion?.mode ?? .sync }
    private var free: Bool { mode == .free }
    private var local: Bool { mode != .sync }
    private var following: Bool { model.motion?.following == true }
    private var controllable: Bool { local || room.authority }
    private var gpOptions: GpViewState { file?.display ?? GpViewState() }
    private var manual: Bool { gp && (missing || model.course?.warning != nil) }
    private var usable: Bool { !manual && (!gp || ready) && room.ready && (local || !gp || model.scoreReady) }
    private var canSeek: Bool { usable && (free || !local && room.authority && !room.plan.playing) }
    private var canStep: Bool {
        usable && (local || (!room.plan.playing ? room.authority : room.plan.loop == nil))
    }
    private var canPlay: Bool { usable && controllable && !following && (mode != .beat || room.plan.playing) }
    private var frameHeight: CGFloat { prefs.view.largeControls ? 54 : 44 }

    var body: some View {
        ZStack {
            (gp ? Color.white : Color.black).ignoresSafeArea()
            if let motion = model.motion {
                TimelineView(.animation(minimumInterval: 1.0 / 30)) { _ in
                    let c = model.context()
                    canvas(motion, c)
                        .overlay(alignment: .top) { if visible { header(motion, c) } }
                        .overlay(alignment: .bottom) {
                            if visible { bottom(motion, c) }
                            else if browsing && !manual {
                                Button("跟回当前拍", systemImage: "scope") { follow() }
                                    .padding(10).background(.regularMaterial, in: Capsule()).padding()
                            }
                        }
                }
            }
            if let failure {
                ContentUnavailableView {
                    Label("无法打开谱面", systemImage: "exclamationmark.triangle")
                } description: { Text(failure) } actions: { Button("关闭") { model.closeViewer() } }
                .background(.regularMaterial)
            }
        }
        .overlay { LocalAudioResume(output: model.output) }
        .background(ScoreGestures(enabled: prefs.view.gestures && panel == nil) { show(.options) })
        .statusBarHidden(!visible)
        .persistentSystemOverlays(visible ? .automatic : .hidden)
        .onAppear { ready = !gp; restartHide() }
        .onDisappear { hideTask?.cancel() }
        .onChange(of: room.plan.playing) { _, running in
            if running { follow() } else { visible = true }
            restartHide()
        }
        .onChange(of: panel) { _, _ in restartHide() }
        .onChange(of: prefs.view.autoHide) { _, _ in restartHide() }
        .confirmationDialog("退出后本机将恢复同步", isPresented: $confirmExit, titleVisibility: .visible) {
            Button("恢复同步并退出") { model.closeViewer() }
            Button("继续看谱", role: .cancel) {}
        }
        .sheet(item: $panel) { choice in
            Modal(title: choice.rawValue) { sheet(choice) }.presentationDetents([.medium, .large])
        }
        .bandAlert()
    }

    @ViewBuilder private func canvas(_ motion: ScoreMotion, _ c: ScoreContext) -> some View {
        if gp, let course = model.course, let file {
            let frame = course.frame(motion, c, offset: model.alignment?.offset ?? 0,
                                     source: model.originalScoreGrid ?? model.grid, browsing: browsing, resume: resume,
                                     enabled: model.scoreReady && room.ready && !missing)
            GpReaderView(url: library.disk.url(file), options: gpOptions, frame: frame, receive: event)
                .overlay { if !ready { ProgressView("正在排版").padding().background(.thinMaterial, in: Capsule()) } }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else if let source = model.source {
            let running = motion.playing(c) && room.ready
            let speed = motion.timing(c.room)?.rate ?? 1.0
            let raw = motion.raw(c)
            let start = motion.mode == .free ? c.now >= motion.free.starts : c.moment.us >= c.moment.music
            VideoSurface(source: source, fileUs: raw, rate: running && start ? speed : 0,
                         fill: fill, movement: room.plan.epoch) { failure = $0 }
                .scaleEffect((scale * zoom).limited(1, 4))
                .offset(x: origin.width + pan.width, y: origin.height + pan.height)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .clipped().contentShape(Rectangle())
                .onTapGesture { toggleDeck() }
                .simultaneousGesture(MagnifyGesture().updating($zoom) { event, state, _ in
                    state = event.magnification
                }.onEnded { event in
                    scale = (scale * event.magnification).limited(1, 4)
                    if scale == 1 { origin = .zero }
                })
                .simultaneousGesture(DragGesture().updating($pan) { event, state, _ in
                    if scale > 1 { state = event.translation }
                }.onEnded { event in
                    if scale > 1 {
                        origin.width = (origin.width + event.translation.width).limited(-320, 320)
                        origin.height = (origin.height + event.translation.height).limited(-320, 320)
                    }
                })
        }
    }

    private func header(_ motion: ScoreMotion, _ c: ScoreContext) -> some View {
        HStack(spacing: 10) {
            Button {
                if motion.detached { confirmExit = true } else { model.closeViewer() }
            } label: { Image(systemName: "chevron.down").frame(width: 44, height: 44) }.accessibilityLabel("退出全屏")
            if prefs.view.showPosition {
                VStack(alignment: .leading, spacing: 2) {
                    Text(file?.name ?? kind.title).font(.subheadline.bold()).lineLimit(1).truncationMode(.middle)
                    Text(positionLabel(motion, c)).font(.caption.monospacedDigit()).lineLimit(1).minimumScaleFactor(0.7)
                }
            }
            Spacer(minLength: 0)
            if gp && browsing && !manual { Button("跟回") { follow() }.font(.subheadline.bold()) }
            Button { show(.options) } label: { Image(systemName: "slider.horizontal.3").frame(width: 44, height: 44) }
                .accessibilityLabel("看谱设置")
        }.padding(.horizontal, 8).frame(minHeight: 56)
            .foregroundStyle(.white).background(Color.black.opacity(0.77))
    }

    private func positionLabel(_ motion: ScoreMotion, _ c: ScoreContext) -> String {
        if gp, let course = model.course, !manual {
            let position = !local || following ? GpCourse.beat(c.moment.video, c.room.grid) +
                (model.alignment?.offset ?? 0) + Double(motion.shift ?? 0) :
                GpCourse.beat(motion.head(c), model.originalScoreGrid ?? model.grid)
            if let place = course.at(position) { return place.label }
        }
        return timeText(motion.head(c)) + " · " + model.grid.label(c.moment.video)
    }

    private func bottom(_ motion: ScoreMotion, _ c: ScoreContext) -> some View {
        let running = motion.playing(c)
        return VStack(spacing: 5) {
            if manual {
                Button("看谱设置", systemImage: "slider.horizontal.3") { show(.options) }.frame(height: frameHeight)
            } else {
                HStack(spacing: 10) {
                    Picker("跟随模式", selection: Binding(get: { mode }, set: { value in
                        model.moveScore { $0.select(value, $1) }
                        follow()
                        restartHide()
                    })) {
                        ForEach(FollowMode.allCases) { Text($0.rawValue).tag($0) }
                    }.pickerStyle(.segmented).frame(maxWidth: 295)
                    Spacer(minLength: 0)
                    if !local && gp && !model.scoreReady {
                        Button("定位首拍") { showAlign() }.disabled(room.plan.playing)
                    } else {
                        Text(scope(motion)).font(.caption.weight(.medium)).lineLimit(2)
                            .minimumScaleFactor(0.72).foregroundStyle(Color.mintBeat)
                    }
                }
                let end = local ? motion.duration : room.duration
                if end > 0 && prefs.view.showSeconds {
                    let point = local ? motion.head(c) : c.moment.video.limited(0, end)
                    HStack {
                        Text(timeText(Micros(drag ?? Double(point))))
                        Slider(value: Binding(get: { drag ?? Double(point) }, set: { drag = $0 }), in: 0...Double(end),
                               onEditingChanged: { editing in
                            hideTask?.cancel()
                            if !editing, let value = drag {
                                if free { model.moveScore { $0.jump(Micros(value), $1, resume: true) } }
                                else if !local { room.seek(Micros(value)) }
                                drag = nil
                                follow()
                                restartHide()
                            }
                        }).disabled(!canSeek).accessibilityLabel("进度")
                        Text(timeText(end))
                    }.font(.caption.monospacedDigit())
                }
                actionStrip(motion, running: running)
            }
        }.padding(.horizontal, 12).padding(.vertical, 8).frame(maxWidth: 860)
            .background(Color.black.opacity(0.80), in: RoundedRectangle(cornerRadius: 18))
            .environment(\.colorScheme, .dark).foregroundStyle(.white).tint(.mintBeat)
            .padding(.horizontal, 6).padding(.bottom, 5)
    }

    private func scope(_ motion: ScoreMotion) -> String {
        if let shift = motion.shift {
            let sign = shift > 0 ? "+" : ""
            return "本机 \(sign)\(shift) 拍"
        }
        if mode == .beat { return room.plan.playing ? "本机待进场" : "等待起拍" }
        if free { return "仅本机" }
        if room.role == .solo { return "个人练习" }
        if room.plan.playing { return "移拍仅本机" }
        return room.authority ? "全队" : "跟随主机"
    }
    private func actionStrip(_ motion: ScoreMotion, running: Bool) -> some View {
        HStack(spacing: 5) {
            if prefs.view.leftHanded { playButton(running) }
            if prefs.view.showBarSteps { step(-1, bar: true, motion) }
            if prefs.view.showBeatSteps { step(-1, bar: false, motion) }
            if !prefs.view.leftHanded { playButton(running) }
            if prefs.view.showBeatSteps { step(1, bar: false, motion) }
            if prefs.view.showBarSteps { step(1, bar: true, motion) }
            if prefs.view.showMarks && !room.book.items.isEmpty {
                Button { show(.marks) } label: { Image(systemName: "bookmark.fill").frame(width: 40, height: frameHeight) }
                    .accessibilityLabel("跳转书签")
            }
        }
    }
    private func playButton(_ running: Bool) -> some View {
        Button {
            if !local { model.toggleRoom() }
            else { model.moveScore { $0.toggle($1) } }
            follow()
            restartHide()
        } label: {
            Image(systemName: following || !controllable ? "link" : (running ? "pause.fill" : "play.fill"))
                .font(.title3).frame(maxWidth: .infinity, minHeight: frameHeight)
                .background(canPlay ? Color.mintBeat : .gray, in: Capsule()).foregroundStyle(Color.ink)
        }.disabled(!canPlay).accessibilityLabel(following ? "跟随主机" : (running ? "暂停" : "播放"))
    }
    private func step(_ direction: Int, bar: Bool, _ motion: ScoreMotion) -> some View {
        let meter = local ? motion.fileGrid.meter : model.grid.beatsPerBar
        let amount = bar ? (meter == 1 ? 4 : meter) : 1
        let unit = bar && meter > 1 ? "1节" : "\(amount)拍"
        return Button {
            model.stepScore(direction * amount)
            follow()
            restartHide()
        } label: {
            Text((direction < 0 ? "−" : "+") + unit).font(.subheadline.bold()).lineLimit(1).minimumScaleFactor(0.65)
                .frame(maxWidth: .infinity, minHeight: frameHeight)
                .background(.white.opacity(0.14), in: RoundedRectangle(cornerRadius: 11))
        }.disabled(!canStep).opacity(canStep ? 1 : 0.4)
    }

    @ViewBuilder private func sheet(_ option: ReaderPanel) -> some View {
        switch option {
        case .options: optionsView
        case .point: alignView
        case .marks: markList
        case .mix: MixerView()
        case .layout: LayoutSettings()
        }
    }
    private var optionsView: some View {
        Form {
            if gp, let score = file?.gp {
                Section("GP 乐谱") {
                    Picker("声部", selection: binding(\.track)) {
                        ForEach(score.tracks.indices, id: \.self) { i in
                            Text("\(score.tracks[i].name) · \(score.tracks[i].detail)").tag(i)
                        }
                    }
                    if score.tracks.indices.contains(gpOptions.track) {
                        let track = score.tracks[gpOptions.track]
                        if !track.tuning.isEmpty { Text(track.tuning).font(.footnote).foregroundStyle(.secondary) }
                        if track.canTab {
                            Picker("谱表", selection: binding(\.profile)) {
                                Text("默认").tag(0)
                                Text("仅六线谱").tag(1)
                                Text("五线谱与六线谱").tag(2)
                            }
                        }
                    }
                    Picker("排版", selection: binding(\.layout)) {
                        ForEach(GpLayout.allCases) { Text($0.label).tag($0) }
                    }
                    Stepper("缩放 \(gpOptions.zoom)%", value: binding(\.zoom), in: 55...180, step: 5)
                    if manual {
                        Text((model.course?.warning ?? "当前视图没有可跟随的拍位") + "，可手动浏览。")
                            .font(.footnote).foregroundStyle(.secondary)
                    } else {
                        Button("定位首拍或指定小节") { showAlign() }.disabled(room.plan.playing)
                        if model.alignment != nil {
                            Button("清除 GP 定位", role: .destructive) { model.align(nil); panel = nil }.disabled(room.plan.playing)
                        }
                    }
                }
            } else {
                Section("画面") {
                    Toggle("铺满屏幕", isOn: $fill)
                    Button("还原画面") { fill = false; scale = 1; origin = .zero; panel = nil }
                    Toggle("视频声音", isOn: Binding(get: { !prefs.mix.muteTrack }, set: { prefs.mix.muteTrack = !$0 }))
                }
            }
            Section("控制") {
                NavigationLink("本机混音") { MixerView() }
                NavigationLink("控制条布局") { LayoutSettings() }
                if room.authority {
                    Button(room.role == .solo ? "个人练习回到开头" : "全队回到开头") { room.rewind(); panel = nil; follow() }
                    if room.plan.playing && local {
                        Button(room.role == .solo ? "暂停节拍器" : "暂停全队") { room.pause(); panel = nil }
                    }
                }
                if !room.book.items.isEmpty { NavigationLink("跳转书签") { markList } }
                NavigationLink("看谱帮助") { HelpView(initial: gp ? "gpview" : "mode") }
            }
        }
    }

    private func binding<T>(_ key: WritableKeyPath<GpViewState, T>) -> Binding<T> {
        Binding(get: { gpOptions[keyPath: key] }, set: { value in
            var copy = gpOptions
            copy[keyPath: key] = value
            if copy.track != gpOptions.track || copy.layout != gpOptions.layout || copy.profile != gpOptions.profile {
                missing = false
            }
            model.changeView(copy)
        })
    }

    @ViewBuilder private var alignView: some View {
        if let course = model.course, course.visits.indices.contains(pickedBar) {
            GpPointForm(course: course, startBar: pickedBar, startBeat: pickedBeat,
                        startVisit: pickedVisit, independent: local) { visit, beat, bar, count, adopt in
                if local {
                    if let point = course.point(visit, beat) {
                        jumpOnScore(point)
                    }
                } else {
                    guard !room.plan.playing else { return }
                    if adopt, let base = model.originalScoreGrid, room.role == .solo,
                       room.range == nil, model.track == nil {
                        let next = model.grid.adopting(base, continuous: course.meter == 1)
                        model.setGrid(next)
                        guard model.grid == next else { return }
                    }
                    guard let value = course.align(visit: visit, beat: beat, bar: bar, count: count, grid: model.grid) else {
                        model.warning = "请核对小节和拍号。"
                        return
                    }
                    model.align(value)
                }
                panel = nil
                follow()
            }
        }
    }
    private var markList: some View {
        List(room.book.items) { mark in
            Button {
                let us = mark.exact(model.grid)
                if local {
                    model.moveScore { value, c in
                        let target = value.mapping.file(at: us)
                        value.jump(target, c)
                    }
                } else { room.jump(us) }
                follow()
                panel = nil
            } label: {
                LabeledContent(mark.name, value: timeText(mark.exact(model.grid)))
            }.disabled(!controllable)
        }
    }
    private func event(_ event: GpEvent) {
        switch event {
        case .loaded: break
        case .ready: ready = true
        case .error(let issue): failure = issue
        case .zoom(let zoom):
            var next = gpOptions
            next.zoom = zoom
            model.changeView(next)
        case .blank: toggleDeck()
        case .browse: browsing = true
        case .missing: missing = true
        case let .picked(bar, beat, visit):
            guard !manual, let course = model.course, course.visits.indices.contains(bar) else { return }
            if !local && room.plan.playing { toggleDeck(); return }
            let visits = course.visits[bar]
            guard let first = visits.first, course.point(first, beat) != nil else { return }
            pickedBar = bar
            pickedBeat = beat
            pickedVisit = visits.contains(visit) ? visit : first
            if local && visits.count == 1, let point = course.point(first, beat) {
                jumpOnScore(point)
                follow()
            } else { show(.point) }
        }
    }
    private func jumpOnScore(_ point: Double) {
        let grid = model.originalScoreGrid ?? model.grid
        let time = grid.anchorUs + Micros(floor(point * grid.step))
        model.moveScore { $0.jump(time, $1) }
    }

    private func showAlign() {
        if let a = model.alignment, let c = model.course, c.order.indices.contains(a.visit) {
            pickedVisit = a.visit
            pickedBar = c.order[a.visit]
            pickedBeat = a.beat
        } else { pickedVisit = 0; pickedBar = 0; pickedBeat = 0 }
        panel = .point
    }
    private func show(_ option: ReaderPanel) { visible = true; panel = option }
    private func restartHide() {
        hideTask?.cancel()
        guard panel == nil, prefs.view.autoHide, visible, !manual,
              model.motion?.playing(model.context()) == true else { return }
        hideTask = Task {
            try? await Task.sleep(for: .seconds(prefs.view.hideSeconds))
            if !Task.isCancelled && panel == nil && drag == nil { visible = false }
        }
    }
    private func follow() {
        browsing = false
        resume = true
        Task {
            try? await Task.sleep(for: .milliseconds(100))
            resume = false
        }
    }
    private func toggleDeck() { visible.toggle(); restartHide() }
}

struct GpPointForm: View {
    let course: GpCourse
    let startBar: Int
    let startBeat: Int
    let startVisit: Int
    let independent: Bool
    let save: (Int, Int, Int, Int, Bool) -> Void
    @EnvironmentObject private var model: BandModel
    @EnvironmentObject private var room: Room
    @State private var bar = 0
    @State private var visit = 0
    @State private var beat = 0
    @State private var roomBar = 1
    @State private var roomBeat = 1
    @State private var adopt = false
    private var mayAdopt: Bool { room.role == .solo && model.track == nil && room.range == nil }
    private var meter: Int { adopt && mayAdopt && course.meter != 1 ? course.meter : model.grid.beatsPerBar }
    private var differs: Bool {
        model.originalScoreGrid?.tempo != model.grid.tempo || !course.accepts(model.grid.beatsPerBar)
    }
    private var valid: Bool {
        guard course.point(visit, beat) != nil else { return false }
        return independent || !room.plan.playing && course.accepts(meter) && (1...9999).contains(roomBar) && (1...meter).contains(roomBeat)
    }

    var body: some View {
        Form {
            Section("谱面位置") {
                Picker("印刷小节", selection: $bar) {
                    ForEach(course.visits.indices, id: \.self) { i in Text(course.number(i)).tag(i) }
                }.onChange(of: bar) { old, value in
                    if course.visits[value].contains(visit) { return }
                    visit = course.visits[value].first ?? 0
                    beat = 0
                }
                if course.visits[bar].count > 1 {
                    Picker("演奏遍次", selection: $visit) {
                        ForEach(course.visits[bar], id: \.self) { v in Text("第 \(course.passes[v]) 遍").tag(v) }
                    }
                }
                let maximum = max(0, (course.durations[bar] - 1) / course.units[bar])
                Stepper("第 \(beat + 1) 拍", value: $beat, in: 0...maximum)
            }
            if !independent {
                Section("对应房间位置") {
                    if let base = model.originalScoreGrid {
                        let units = course.meter == 1 ? "四分音符算一拍" : base.meterText
                        LabeledContent("原谱", value: "\(base.tempoText) BPM · \(units)")
                    }
                    LabeledContent("房间", value: "\(model.grid.tempoText) BPM · \(model.grid.meterText)")
                    if mayAdopt && differs {
                        Toggle(course.meter == 1 ? "采用原谱速度" : "采用原谱速度和拍号", isOn: $adopt)
                    }
                    BarPicker(bar: $roomBar, beat: $roomBeat, meter: meter)
                    if !course.accepts(meter) {
                        Text("这份谱每小节 \(course.meter) 拍，请先核对房间编排。").foregroundStyle(.orange)
                    }
                }
            }
            Button(independent ? "跳到这一拍" : (roomBar == 1 && roomBeat == 1 ? "设为首拍" : "保存定位")) {
                save(visit, beat, roomBar, roomBeat, adopt && mayAdopt && differs)
            }.disabled(!valid)
            if !independent, roomBar != 1 || roomBeat != 1 {
                Button("将选中拍设为首拍") { save(visit, beat, 1, 1, adopt && mayAdopt && differs) }
                    .disabled(room.plan.playing || !course.accepts(meter))
            }
        }.onAppear {
            bar = startBar
            visit = startVisit
            beat = startBeat
            adopt = mayAdopt && differs
            if !independent, let saved = model.alignment, let position = course.point(saved.visit, saved.beat) {
                let n = max(0, Int((position - saved.offset).rounded()))
                roomBar = n / meter + 1
                roomBeat = n % meter + 1
            }
        }.onChange(of: meter) { old, new in
            guard (1...9999).contains(roomBar), (1...old).contains(roomBeat) else { roomBeat = 1; return }
            let n = (roomBar - 1) * old + roomBeat - 1
            roomBar = n / new + 1
            roomBeat = n % new + 1
        }
    }
}
