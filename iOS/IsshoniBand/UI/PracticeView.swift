import SwiftUI

enum RoomSheet: String, Identifiable {
    case arrangement = "编排"
    case songs = "选择曲目"
    case media = "选择分轨"
    case score = "选择 GP 谱"
    case members = "队友"
    case audio = "本机混音"
    case marks = "书签与循环"
    case align = "分轨定位"
    case exchange = "房内共享"
    case help = "排练帮助"
    var id: String { rawValue }
}

struct RehearsalView: View {
    @EnvironmentObject private var model: BandModel
    @EnvironmentObject private var room: Room
    @EnvironmentObject private var prefs: Preferences
    @EnvironmentObject private var library: Library
    @EnvironmentObject private var exchange: RoomFiles
    @State private var panel: RoomSheet?
    @State private var leave = false
    @State private var save = false

    var body: some View {
        NavigationStack {
            GeometryReader { box in
                ScrollView {
                    Group {
                        if box.size.width > 730 {
                            HStack(alignment: .top, spacing: 16) {
                                VStack(spacing: 14) { face; navigation; memberSummary }
                                VStack(spacing: 14) { selection; tools }
                            }
                        } else {
                            VStack(spacing: 14) { face; selection; navigation; tools; memberSummary }
                        }
                    }.padding(16).frame(maxWidth: 1100).frame(maxWidth: .infinity)
                }
            }
            .paper()
            .navigationTitle(room.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button {
                        if room.role == .solo && !room.plan.playing { room.leave() } else { leave = true }
                    } label: { Image(systemName: "chevron.left") }.accessibilityLabel("离开排练")
                }
                ToolbarItem(placement: .topBarTrailing) {
                    if room.role != .solo {
                        Button { panel = .members } label: { Label("\(room.members.count)", systemImage: "person.2") }
                    }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Menu {
                        if room.authority {
                            Button(model.opened == nil ? "存为曲目" : "另存为曲目", systemImage: "square.and.arrow.down") { save = true }
                                .disabled(!model.mayEdit)
                            Button("新建空白曲目", systemImage: "doc.badge.plus") { Task { await model.openSong(nil) } }
                                .disabled(!model.mayEdit)
                        }
                        Button("排练帮助", systemImage: "questionmark.circle") { panel = .help }
                        Button(room.role == .host ? "结束排练" : "离开", systemImage: "rectangle.portrait.and.arrow.right", role: .destructive) { leave = true }
                    } label: { Image(systemName: "ellipsis.circle") }.accessibilityLabel("更多")
                }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                VStack(spacing: 0) {
                    LocalAudioResume(output: model.output)
                    transport
                }
            }
        }
        .sheet(item: $panel) { choice in
            Modal(title: choice.rawValue) { content(choice) }
                .presentationDetents(choice == .audio ? [.medium, .large] : [.large])
        }
        .fullScreenCover(item: $model.viewer, onDismiss: { model.closeViewer() }) { kind in
            ScoreViewer(kind: kind)
        }
        .confirmationDialog(room.role == .host ? "结束所有人的排练？" : "离开当前排练？",
                            isPresented: $leave, titleVisibility: .visible) {
            Button(room.role == .host ? "结束排练" : "离开", role: .destructive) { room.leave() }
            Button("取消", role: .cancel) {}
        }
        .namePrompt("存为曲目", open: $save, initial: model.trackFile?.title ?? model.scoreFile?.title ?? room.book.presetName) {
            model.save(as: $0)
        }
    }

    @ViewBuilder private func content(_ choice: RoomSheet) -> some View {
        switch choice {
        case .arrangement: ArrangementView()
        case .songs: LibraryView(selecting: .songs)
        case .media: LibraryView(selecting: .media)
        case .score: LibraryView(selecting: .score)
        case .members: MembersView(discovery: room.discovery)
        case .audio: MixerView()
        case .marks: MarksView()
        case .align: AlignmentView()
        case .exchange: ExchangeView()
        case .help: HelpView(initial: "play")
        }
    }
    private var face: some View {
        Button { if room.authority && model.mayEdit { panel = .arrangement } } label: {
            TimelineView(.animation(minimumInterval: 1.0 / 30, paused: !room.plan.playing || model.viewer != nil || !room.ready)) { _ in
                BeatFace(plan: room.ready ? room.plan : RoomPlan(grid: room.plan.grid), hostUs: room.hostTime())
            }
        }.buttonStyle(.plain)
    }

    private var selection: some View {
        BandPanel(spacing: 14) {
            if room.authority {
                Button { panel = .songs } label: {
                    IconRow(label: room.book.presetName.isEmpty ? "选择曲目" : room.book.presetName,
                            symbol: "music.note.list", detail: model.opened == nil ? "" : "换曲")
                }.buttonStyle(.plain).disabled(!model.mayEdit)
                Divider()
            } else if !room.book.presetName.isEmpty {
                Label(room.book.presetName, systemImage: "music.note.list").font(.headline)
                Divider()
            }
            choice(file: model.trackFile, isScore: false)
            choice(file: model.scoreFile, isScore: true)
            if model.loading || library.importing { ProgressView(library.progress.isEmpty ? "正在载入" : library.progress) }
            if model.trackFile != nil {
                HStack {
                    Button { panel = .align } label: {
                        Label(model.track?.point == nil ? "定位首拍" : "调整定位", systemImage: "scope")
                    }.disabled(!model.mayEdit)
                    Spacer()
                    Toggle("分轨声音", isOn: Binding(get: { !prefs.mix.muteTrack }, set: { prefs.mix.muteTrack = !$0 }))
                        .fixedSize().tint(prefs.view.accent.primary)
                }.font(.subheadline)
            }
            if model.trackFile?.video == true || model.scoreFile != nil {
                HStack {
                    if model.trackFile?.video == true {
                        Button("全屏视频谱") { model.openViewer(.video) }
                    }
                    if model.scoreFile != nil {
                        Button("全屏 GP 谱") { model.openViewer(.gp) }
                    }
                }.buttonStyle(BandButton(color: prefs.view.accent.primary, height: 46))
            }
        }
    }
    private func choice(file: LocalFile?, isScore: Bool) -> some View {
        HStack(spacing: 8) {
            Button { panel = isScore ? .score : .media } label: {
                if let file {
                    LocalRow(file: file, compact: true)
                } else {
                    Label(isScore ? "选择 GP 谱" : "选择音视频分轨", systemImage: isScore ? "music.note.list" : "waveform")
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                }
            }.buttonStyle(.plain).disabled(!model.mayEdit)
            if let file {
                Button { panel = isScore ? .score : .media } label: {
                    Text("更换").font(.subheadline).frame(minHeight: 44)
                }.disabled(!model.mayEdit)
                Button { model.unpick(score: isScore) } label: {
                    Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary)
                        .frame(width: 35, height: 44)
                }.disabled(!model.mayEdit).accessibilityLabel("移除本次选择的\(file.name)")
            } else { Image(systemName: "plus").foregroundStyle(.secondary).allowsHitTesting(false) }
        }
    }
    private var navigation: some View {
        BandPanel {
            PositionStrip()
            if room.authority {
                HStack(spacing: 6) {
                    step(-model.grid.beatsPerBar, model.grid.beatsPerBar == 1 ? "退 4 拍" : "退 1 节", bar: true)
                    step(-1, "退 1 拍")
                    step(1, "进 1 拍")
                    step(model.grid.beatsPerBar, model.grid.beatsPerBar == 1 ? "进 4 拍" : "进 1 节", bar: true)
                }
            }
            if let range = room.range {
                HStack {
                    Label(timeText(range.startUs) + " – " + timeText(range.endUs), systemImage: "repeat")
                    Spacer()
                    if room.authority { Button("结束循环") { room.endLoop(); model.persistOpened() } }
                }.font(.subheadline)
            }
        }
    }
    private func step(_ beats: Int, _ label: String, bar: Bool = false) -> some View {
        Button(label) { room.step(bar && abs(beats) == 1 ? beats * 4 : beats) }
            .buttonStyle(BandButton(color: Color.ice.opacity(0.82), height: 44)).disabled(!room.authority || model.loading)
    }
    private var tools: some View {
        BandPanel(spacing: 2) {
            if room.authority { tool(.arrangement, "slider.horizontal.3", model.grid.tempoText + " BPM").disabled(!model.mayEdit) }
            tool(.marks, "bookmark", "\(room.book.items.count)")
            tool(.audio, "slider.vertical.3", "")
            if room.role != .solo {
                tool(.exchange, "square.and.arrow.up", "\(room.listings.count)").disabled(!room.canShare)
            }
        }
    }
    private func tool(_ sheet: RoomSheet, _ symbol: String, _ detail: String) -> some View {
        Button { panel = sheet } label: { IconRow(label: sheet.rawValue, symbol: symbol, detail: detail) }.buttonStyle(.plain)
    }
    @ViewBuilder private var memberSummary: some View {
        if room.role != .solo {
            BandPanel {
                Button { panel = .members } label: {
                    IconRow(label: "队友", symbol: "person.2", detail: "\(room.members.filter(\.ready).count) / \(room.members.count) 已同步")
                }.buttonStyle(.plain)
                if room.role == .host, let address = room.endpoint?.address {
                    Text(address).font(.body.monospacedDigit()).textSelection(.enabled)
                }
            }
        }
    }
    private var transport: some View {
        HStack(spacing: 12) {
            if room.authority {
                Button { room.rewind() } label: {
                    Label(room.range == nil ? "回到开头" : "回 A 点", systemImage: "backward.end.fill")
                }.buttonStyle(BandButton(color: Color(red: 0.88, green: 0.90, blue: 0.94), height: 56))
                Button { model.toggleRoom() } label: {
                    Label(room.plan.playing ? "暂停" : "播放", systemImage: room.plan.playing ? "pause.fill" : "play.fill")
                }.buttonStyle(BandButton(color: prefs.view.accent.secondary, height: 56))
                    .disabled(!room.plan.playing && !model.mayEdit)
            } else {
                Label(room.status, systemImage: room.connected && room.ready ? "checkmark.circle.fill" : "wifi.exclamationmark")
                    .foregroundStyle(room.connected && room.ready ? Color.green : Color.orange)
                    .font(.headline)
                Spacer()
                Text(room.plan.playing ? "跟随主机演奏" : "等待主机播放").font(.subheadline)
            }
        }.padding(.horizontal, 18).padding(.vertical, 10).background(.regularMaterial)
    }
}

struct PositionStrip: View {
    @EnvironmentObject private var room: Room
    @State private var drag: Double?
    var body: some View {
        TimelineView(.animation(minimumInterval: 0.1, paused: !room.plan.playing)) { _ in
            let current = max(0, room.position())
            let end = max(1, room.duration)
            let pos = Micros(drag ?? Double(current))
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text(timeText(pos))
                    Spacer()
                    Text(room.plan.grid.label(pos))
                    if room.duration > 0 { Spacer(); Text(timeText(end)) }
                }.font(.subheadline.monospacedDigit()).foregroundStyle(.secondary)
                if room.duration > 0 {
                    Slider(value: Binding(get: { drag ?? Double(current.limited(0, end)) }, set: { drag = $0 }),
                           in: 0...Double(end)) { changing in
                        if !changing, let value = drag { room.seek(Micros(value)); drag = nil }
                    }.disabled(!room.authority || room.plan.playing).accessibilityLabel("全队进度")
                }
                if !room.plan.playing {
                    let entry = room.nextEntry(pos)
                    let count = room.plan.grid.count
                    let prefix = count > 0 ? "预备 \(count) 拍后" : "播放后"
                    Text(prefix + "从 " + room.plan.grid.label(entry) + " 进").font(.footnote.weight(.medium))
                }
            }
        }
    }
}
