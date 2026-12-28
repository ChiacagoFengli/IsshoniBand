import SwiftUI

struct ArrangementView: View {
    @EnvironmentObject private var model: BandModel
    @EnvironmentObject private var room: Room
    @State private var tempo = ""
    @State private var meter = 4
    @State private var count = 0
    @State private var clicks = ClickMode.every
    @State private var taps: [Micros] = []
    @State private var scanning = false
    @State private var suggestion: TempoResult?
    @State private var scan: Task<Void, Never>?
    @Environment(\.dismiss) private var dismiss

    private var bpm: Double? {
        guard let value = Double(tempo.trimmed.replacingOccurrences(of: ",", with: ".")), (30...325).contains(value) else { return nil }
        return value
    }
    private func adjust(_ change: Double) {
        let v = ((bpm ?? model.grid.tempo) + change).limited(30, 325)
        tempo = String(format: "%.2f", v)
    }
    private func tap() {
        let now = monotonicUs()
        if let last = taps.last {
            if now - last > 2_100_000 { taps.removeAll() }
            if now - last < 120000 { return }
        }
        taps.append(now)
        if taps.count > 9 { taps.removeFirst() }
        if let first = taps.first, taps.count >= 3 {
            let value = 60_000_000 * Double(taps.count - 1) / Double(now - first)
            if (30...325).contains(value) { tempo = String(format: "%.2f", value) }
        }
    }
    var body: some View {
        Form {
            Section("速度 · BPM") {
                HStack {
                    Button { adjust(-1) } label: { Image(systemName: "minus.circle.fill").font(.title) }.buttonStyle(.borderless)
                    TextField("30 – 325", text: $tempo).multilineTextAlignment(.center)
                        .keyboardType(.decimalPad).font(.title.monospacedDigit().bold())
                    Button { adjust(1) } label: { Image(systemName: "plus.circle.fill").font(.title) }.buttonStyle(.borderless)
                }
                Button { tap() } label: { Label(taps.isEmpty ? "跟着节奏点按测速" : "已点按 \(taps.count) 次", systemImage: "hand.tap") }
                if let source = model.source, source.audio != nil {
                    Button {
                        scan?.cancel()
                        scanning = true
                        scan = Task {
                            defer { scanning = false }
                            do {
                                let value = try await taskValue(Task.detached { try TempoResult.detect(source) })
                                if !Task.isCancelled { suggestion = value }
                            } catch { model.warn(error) }
                        }
                    } label: { Label(scanning ? "识别中…" : "从当前分轨识别", systemImage: "waveform") }
                    .disabled(scanning)
                    if let suggestion {
                        Text("参考速度").font(.subheadline).foregroundStyle(.secondary)
                        HStack {
                            ForEach(suggestion.choices, id: \.self) { value in
                                Button(String(format: "%.2f", value)) { tempo = String(format: "%.2f", value) }.buttonStyle(.bordered)
                            }
                        }
                    }
                }
                if let base = model.originalScoreGrid {
                    let continuous = model.course?.meter == 1
                    let suffix = continuous ? "" : " · \(base.meterText)"
                    Button("采用 GP 谱的 \(base.tempoText) BPM\(suffix)") {
                        tempo = base.tempoText
                        if !continuous { meter = base.beatsPerBar }
                    }
                }
                if bpm == nil { Text("请输入 30 到 325 之间的速度。").foregroundStyle(.red) }
            }
            Section("节拍") {
                Picker("每小节拍数", selection: $meter) {
                    ForEach(1...12, id: \.self) { value in Text(value == 1 ? "单拍" : "\(value) 拍").tag(value) }
                }
                Stepper(count == 0 ? "无预备" : "预备 \(count) 拍", value: $count, in: 0...96)
                HStack {
                    ForEach([0, 1, 2, 4], id: \.self) { n in
                        Button(n == 0 ? "无" : "\(n * meter) 拍") { count = n * meter }
                            .buttonStyle(.bordered)
                    }
                }
                if room.role == .host {
                    Picker("全队节拍器", selection: $clicks) {
                        ForEach(ClickMode.allCases) { Text($0.rawValue).tag($0) }
                    }
                }
            }
            Button("应用编排") {
                guard let bpm else { return }
                let centi = Int((bpm * 100).rounded())
                let grid = BeatGrid(bpm: Int(bpm.rounded()), beatsPerBar: meter,
                                    active: room.role == .solo || clicks != .muted, countInBars: min(8, count / meter),
                                    autoBpmCenti: centi % 100 == 0 ? nil : centi, countOnly: room.role != .solo && clicks == .count,
                                    countInBeats: count)
                model.setGrid(grid)
                dismiss()
            }.buttonStyle(BandButton()).listRowBackground(Color.clear)
                .disabled(bpm == nil || !model.mayEdit || !room.authority)
        }
        .onAppear {
            let g = model.grid
            tempo = g.tempoText
            meter = g.beatsPerBar
            count = g.count
            clicks = !g.active ? .muted : (g.countOnly ? .count : .every)
        }
        .onDisappear { scan?.cancel() }
    }
}

struct MembersView: View {
    @EnvironmentObject private var room: Room
    @ObservedObject var discovery: Bonjour
    @State private var naming = false
    var body: some View {
        List {
            Section {
                if room.role == .host {
                    Button("修改房间名") { naming = true }
                    if let address = room.endpoint?.address {
                        LabeledContent("手动加入地址") { Text(address).textSelection(.enabled) }
                        Button("复制地址", systemImage: "doc.on.doc") { UIPasteboard.general.string = address }
                    }
                    if let issue = discovery.issue { Text(issue).foregroundStyle(.orange) }
                } else {
                    LabeledContent("状态", value: room.status)
                    if room.ready {
                        LabeledContent("网络往返", value: String(format: "%.1f ms", Double(room.latency) / 1000))
                    }
                }
            } header: { Text(room.title) }
            Section("队友 · \(room.members.count)") {
                ForEach(room.members) { person in
                    HStack {
                        Image(systemName: person.id == "host" ? "crown.fill" : "person.fill")
                            .foregroundStyle(person.ready ? Color.accentColor : .secondary)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(person.name + (room.selfID == person.id ? "（我）" : ""))
                            if !person.trackName.isEmpty {
                                Text(person.trackName).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                            }
                        }
                        Spacer()
                        Text(person.detail).font(.caption).foregroundStyle(person.review || !person.ready ? Color.orange : .secondary)
                    }
                }
            }
        }.namePrompt("房间名称", open: $naming, initial: room.title) { room.rename($0) }
    }
}

struct MixerView: View {
    @EnvironmentObject private var prefs: Preferences
    @EnvironmentObject private var room: Room
    var body: some View {
        Form {
            Section("节拍器") {
                Picker("拍声", selection: room.role == .solo ? $prefs.mix.practiceClicks : $prefs.mix.roomClicks) {
                    ForEach(ClickMode.allCases) { Text($0.rawValue).tag($0) }
                }.pickerStyle(.segmented)
                if !room.plan.grid.active { Text("主机已关闭全队拍声。").font(.footnote) }
                else if room.plan.grid.countOnly { Text("主机设置为仅预备时响。").font(.footnote) }
                volume($prefs.mix.clickVolume, gain: $prefs.mix.clickGain)
                Toggle("首拍重音", isOn: $prefs.mix.accent).disabled(room.plan.grid.beatsPerBar == 1)
                Toggle("节拍震动", isOn: $prefs.mix.haptics)
            }
            Section("音视频分轨") {
                Toggle("静音", isOn: $prefs.mix.muteTrack)
                volume($prefs.mix.trackVolume, gain: $prefs.mix.trackGain)
            }
            NavigationLink("耳机与延迟") { OutputSettings() }.disabled(room.plan.playing)
        }
    }
    @ViewBuilder private func volume(_ value: Binding<Double>, gain: Binding<Int>) -> some View {
        HStack {
            Image(systemName: "speaker.wave.2")
            Slider(value: value, in: 0...100, step: 1).accessibilityLabel("音量")
            Text("\(Int(value.wrappedValue))%").monospacedDigit().frame(width: 52)
        }
        Picker("增益", selection: gain) {
            ForEach([0, 3, 6, 9, 12], id: \.self) { d in Text(d == 0 ? "原声" : "+\(d) dB").tag(d) }
        }
    }
}
