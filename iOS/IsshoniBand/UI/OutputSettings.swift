import SwiftUI
import AVFoundation

struct OutputPreset: Identifiable, Codable, Equatable {
    var id = identifier()
    var name: String
    var audio: Int
    var haptic: Int
}

struct OutputSettings: View {
    @EnvironmentObject private var model: BandModel
    @EnvironmentObject private var room: Room
    @EnvironmentObject private var prefs: Preferences
    @State private var save = false
    @State private var calibrate = false
    @State private var route = ""
    @State private var presets = [OutputPreset]()
    @AppStorage("devicePresets") private var stored = Data()
    private func refresh() {
        route = AVAudioSession.sharedInstance().currentRoute.outputs.map(\.portName).joined(separator: " · ")
    }
    var body: some View {
        Form {
            Section {
                if !route.isEmpty { LabeledContent("当前输出", value: route) }
                OffsetEditor(label: "声音补偿", value: $prefs.mix.audioDelay, range: 0...2500)
                Button("点按校准", systemImage: "hand.tap") { calibrate = true }
                    .disabled(room.plan.playing || room.role == .member)
            } header: { Text("耳机与扬声器") } footer: { Text("声音偏晚时调大。已经合拍就保持 0 ms。") }
            Section {
                Toggle("节拍震动", isOn: $prefs.mix.haptics)
                if prefs.mix.haptics {
                    LabeledContent("力度", value: "\(Int(prefs.mix.hapticStrength))%")
                    Slider(value: $prefs.mix.hapticStrength, in: 0...100, step: 1).accessibilityLabel("震动力度")
                    OffsetEditor(label: "震动补偿", value: $prefs.mix.hapticDelay, range: -300...300)
                }
            } footer: { Text("震动偏晚就减小，偏早就调大。") }
            Section("设备预设") {
                ForEach(presets) { item in
                    Button {
                        prefs.mix.audioDelay = item.audio
                        prefs.mix.hapticDelay = item.haptic
                    } label: {
                        LabeledContent(item.name, value: "\(item.audio) / \(item.haptic) ms")
                    }
                }.onDelete { offsets in presets.remove(atOffsets: offsets) }
                Button("保存当前补偿", systemImage: "plus") { save = true }
            }
            Section("默认分轨起点") {
                OffsetEditor(label: "文件起点", value: $prefs.mix.initialOffset, range: -15000...15000)
            }
        }.navigationTitle("耳机与延迟")
        .namePrompt("设备预设", open: $save, initial: route) { name in
            presets.removeAll { $0.name == name }
            presets.insert(OutputPreset(name: name.label(limit: 60), audio: prefs.mix.audioDelay, haptic: prefs.mix.hapticDelay), at: 0)
        }
        .onAppear { refresh(); presets = (try? JSONDecoder().decode([OutputPreset].self, from: stored)) ?? [] }
        .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.routeChangeNotification)) { _ in refresh() }
        .onChange(of: presets) { _, values in if let data = try? JSONEncoder().encode(values) { stored = data } }
        .sheet(isPresented: $calibrate) { Modal(title: "耳机校准") { CalibrationView() } }
    }
}

struct OffsetEditor: View {
    let label: String
    @Binding var value: Int
    let range: ClosedRange<Int>
    var body: some View {
        VStack(spacing: 8) {
            HStack {
                Text(label).font(.headline)
                Spacer()
                Text("\(value) ms").monospacedDigit()
            }
            Slider(value: Binding(get: { Double(value) }, set: { value = Int($0.rounded()) }),
                   in: Double(range.lowerBound)...Double(range.upperBound), step: 1).accessibilityLabel(label)
            HStack {
                ForEach([-100,-10,-1,1,10,100], id: \.self) { amount in
                    Button("\(amount > 0 ? "+" : "")\(amount)") {
                        value = (value + amount).limited(range.lowerBound, range.upperBound)
                    }.font(.caption.bold()).lineLimit(1).minimumScaleFactor(0.7).frame(maxWidth: .infinity, minHeight: 40)
                }
            }.buttonStyle(.borderless)
        }
    }
}

private struct CalibrationView: View {
    @EnvironmentObject private var prefs: Preferences
    @EnvironmentObject private var model: BandModel
    @State private var meter = LatencyMeter()
    @StateObject private var engine = Playback()
    @State private var started: Micros = 0
    @State private var down = false
    @State private var candidate = 0
    @State private var testing = false
    @State private var phase = 0
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        ScrollView {
            VStack(spacing: 22) {
                if meter.complete {
                    if let estimate = meter.result {
                        Text("建议补偿 \(estimate.delay) ms").font(.title2.bold())
                        Text("点按波动约 \(estimate.jitter) ms").foregroundStyle(.secondary)
                        OffsetEditor(label: "试听微调", value: $candidate, range: 0...2500)
                        Button(testing ? "停止试听" : "试听") {
                            if testing { engine.stop(); testing = false }
                            else { beginRound(offset: candidate); testing = true }
                        }
                        Button("使用 \(candidate) ms") { prefs.mix.audioDelay = candidate; dismiss() }
                            .buttonStyle(BandButton())
                    } else {
                        Text("两次节奏不一致，请再试一次。")
                    }
                    Button("重新校准") { engine.stop(); testing = false; meter = LatencyMeter(); started = 0 }
                } else {
                    Text("第 \(meter.round) / 2 轮 · \(meter.bpm) BPM").font(.title2.bold())
                    Text("听到每声拍子就点一下，先跟三拍热身。").foregroundStyle(.secondary)
                    ProgressView(value: Double(meter.progress), total: Double(LatencyMeter.goal))
                    if started == 0 {
                        Button(meter.round == 1 ? "开始校准" : "开始第二轮") { beginRound() }
                            .buttonStyle(BandButton())
                    } else {
                        Text("跟拍点按").font(.title.bold()).foregroundStyle(Color.ink)
                            .frame(maxWidth: .infinity, minHeight: 230).background(Color.ice, in: RoundedRectangle(cornerRadius: 28))
                            .contentShape(Rectangle())
                            .gesture(DragGesture(minimumDistance: 0).onChanged { _ in
                                if !down { down = true; tap() }
                            }.onEnded { _ in down = false })
                            .accessibilityAddTraits(.isButton).accessibilityAction { tap() }
                        Button("重来本轮") { beginRound() }
                    }
                }
            }.frame(maxWidth: 560).padding(24).frame(maxWidth: .infinity)
        }
        .onAppear { engine.failed = { [weak model] in model?.warning = $0 } }
        .onChange(of: engine.needsResume) { _, resume in
            if resume { engine.stop(); testing = false; started = 0; down = false }
        }
        .onDisappear { engine.failed = nil; engine.stop() }
        .onChange(of: candidate) { _, value in if testing { beginRound(offset: value) } }
    }

    private func beginRound(offset: Int = 0) {
        if !meter.complete { meter.retryRound() }
        down = false
        phase += 1
        started = monotonicUs() + RoomPlan.lead(offset + engine.queueMS)
        var mix = MixSettings()
        mix.audioDelay = offset
        mix.clickVolume = max(20, prefs.mix.clickVolume)
        let start = RoomPlan(epoch: Int64(phase), grid: BeatGrid(bpm: meter.bpm, beatsPerBar: 1))
        engine.apply(AudioPlan(plan: start.started(at: started, point: 0), mix: mix))
    }
    private func tap() {
        let before = meter.round
        let elapsed = Int((monotonicUs() - started) / 1000)
        if elapsed > 30000 { beginRound(); return }
        meter.tap(elapsed)
        if before != meter.round || meter.complete {
            engine.stop()
            started = 0
            down = false
            candidate = meter.result?.delay ?? 0
        }
    }
}

struct LocalAudioResume: View {
    @ObservedObject var output: Playback
    var body: some View {
        if output.needsResume {
            Button("恢复本机声音", systemImage: "speaker.wave.2.fill") { output.resumeLocalOutput() }
                .buttonStyle(.borderedProminent)
                .padding(10).background(.regularMaterial, in: Capsule()).padding(4)
        }
    }
}
