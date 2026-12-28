import SwiftUI
import AVKit

struct AlignmentView: View {
    @EnvironmentObject private var model: BandModel
    @EnvironmentObject private var room: Room
    @Environment(\.dismiss) private var dismiss
    @State private var player: AVPlayer?
    @State private var position: Double = 0
    @State private var playing = false
    @State private var first = ScorePoint()
    @State private var second = false
    @State private var follow = false
    @State private var scanning = false
    @State private var activeScan: Task<Void, Never>?
    @State private var peaks: [Double] = []
    @State private var suggestion: TempoResult?
    @State private var sourceTempo = ""
    @State private var problem: String?
    private var length: Double { Double(model.source?.duration ?? 1) }
    private var secondBar: Binding<Int> {
        Binding(get: { first.second?.bar ?? 1 }, set: { first.second?.bar = $0 })
    }
    private var secondBeat: Binding<Int> {
        Binding(get: { first.second?.beat ?? 1 }, set: { first.second?.beat = $0 })
    }
    private var validTempo: Double? {
        guard let d = Double(sourceTempo.replacingOccurrences(of: ",", with: ".")), (30...325).contains(d) else { return nil }
        return d
    }

    var body: some View {
        List {
            Section("本机文件") {
                if model.source?.video == true {
                    VideoPlayer(player: player).frame(height: 165)
                }
                if !peaks.isEmpty {
                    WaveView(values: peaks, fraction: position / length) { scrub($0 * length) }.frame(height: 64)
                }
                Slider(value: $position, in: 0...max(1, length)) { dragging in
                    if !dragging { scrub(position) }
                    else { player?.pause(); playing = false }
                }.accessibilityLabel("分轨位置")
                HStack {
                    Text(timeText(Micros(position), precise: true)).monospacedDigit()
                    Spacer()
                    Button(playing ? "暂停" : "试听", systemImage: playing ? "pause.fill" : "play.fill") {
                        if playing { player?.pause() }
                        else { player?.play() }
                        playing.toggle()
                    }.buttonStyle(.borderless)
                }
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack {
                        ForEach([-100, -10, -1, 1, 10, 100], id: \.self) { ms in
                            Button("\(ms > 0 ? "+" : "")\(ms) ms") { scrub(position + Double(ms) * 1000) }
                                .buttonStyle(.bordered).font(.subheadline)
                        }
                    }
                }
                if let suggestion {
                    Button("试听检测到的拍点 · \(timeText(suggestion.pulseUs, precise: true))") {
                        scrub(Double(suggestion.pulseUs))
                    }
                } else if model.source?.audio != nil {
                    Button(scanning ? "正在查找拍点" : "查找参考拍点") { scan() }.disabled(scanning)
                }
            }
            Section("第一处定位") {
                BarPicker(bar: $first.bar, beat: $first.beat, meter: model.grid.beatsPerBar)
                pointRow(first.fileUs) { first.fileUs = Micros(position.rounded()) }
            }
            Section {
                Toggle("用第二处定位校正漂移", isOn: $second)
                    .onChange(of: second) { _, enabled in
                        if enabled && first.second == nil {
                            let beats = model.grid.beatsPerBar
                            first.second = SecondPoint(fileUs: min(Micros(length), first.fileUs + model.grid.time(beats * 4)),
                                                       bar: min(9999, first.bar.limited(1, 9999) + 4), beat: first.beat)
                        } else if !enabled { first.second = nil }
                    }
                if second {
                    BarPicker(bar: secondBar, beat: secondBeat, meter: model.grid.beatsPerBar)
                    pointRow(first.second?.fileUs ?? 0) { first.second?.fileUs = Micros(position.rounded()) }
                } else {
                    Toggle("跟随房间变速", isOn: $follow)
                    if follow {
                        TextField("文件原速 BPM", text: $sourceTempo).keyboardType(.decimalPad)
                        Text("仅在原速上下 5% 内跟随。").font(.footnote).foregroundStyle(.secondary)
                    }
                }
            }
            if let issue = problem ?? first.correctionIssue(model.grid) {
                Text(issue).font(.subheadline).foregroundStyle(.orange)
            }
            Section {
                Button("保存定位") { commit() }
                    .disabled(!first.valid || first.correctionIssue(model.grid) != nil || !model.mayEdit)
                Button("清除定位", role: .destructive) {
                    if var choice = model.track {
                        choice.point = nil
                        choice.follow = false
                        model.locate(choice)
                        dismiss()
                    }
                }.disabled(!model.mayEdit)
            }
        }
        .task {
            guard let source = model.source, let choice = model.track else { return }
            first = choice.point?.resolved(model.grid) ?? ScorePoint()
            second = first.second != nil
            follow = choice.follow
            sourceTempo = choice.timingBase?.tempoText ?? model.grid.tempoText
            try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default)
            player = AVPlayer(url: source.url)
            scrub(Double(first.fileUs))
            if source.audio != nil {
                peaks = (try? await taskValue(Task.detached { try WaveView.render(source) })) ?? []
            }
        }
        .task {
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(60))
                guard let player else { continue }
                if (playing || player.rate > 0), player.currentTime().isNumeric {
                    position = (player.currentTime().seconds * 1e6).limited(0, length)
                    if position >= length - 5000 { playing = false }
                }
            }
        }
        .onChange(of: room.plan.playing) { _, running in if running { player?.pause(); dismiss() } }
        .onChange(of: model.track?.id) { _, _ in player?.pause(); dismiss() }
        .onDisappear { activeScan?.cancel(); player?.pause(); player = nil }
    }
    private func pointRow(_ point: Micros, set: @escaping () -> Void) -> some View {
        HStack {
            Button(timeText(point, precise: true)) { scrub(Double(point)) }.monospacedDigit()
            Spacer()
            Button("取当前时间", action: set)
        }.buttonStyle(.borderless)
    }
    private func scrub(_ value: Double) {
        player?.pause()
        playing = false
        position = value.limited(0, length)
        player?.seek(to: CMTime(value: Micros(position), timescale: 1_000_000), toleranceBefore: .zero, toleranceAfter: .zero)
    }
    private func scan() {
        guard let source = model.source else { return }
        scanning = true
        problem = nil
        activeScan?.cancel()
        activeScan = Task {
            defer { scanning = false }
            do {
                let result = try await taskValue(Task.detached { try TempoResult.detect(source) })
                suggestion = result
                sourceTempo = String(format: "%.2f", result.bpm)
            } catch { problem = (error as? BandError)?.message ?? "没有检测到稳定拍点。" }
        }
    }
    private func commit() {
        guard var choice = model.track, first.valid, first.fileUs < Micros(length),
              (first.second?.fileUs ?? 0) < Micros(length), first.beat <= model.grid.beatsPerBar else {
            problem = "请检查时间和小节。"
            return
        }
        if follow && !second && validTempo == nil { problem = "请输入文件原速。"; return }
        first.savedBeatsPerBar = model.grid.beatsPerBar
        choice.point = first
        choice.follow = follow && !second
        choice.sourceCenti = Int(((validTempo ?? model.grid.tempo) * 100).rounded())
        choice.sourceBeatsPerBar = model.grid.beatsPerBar
        model.locate(choice)
        dismiss()
    }
}

struct WaveView: View {
    let values: [Double]
    let fraction: Double
    let scrub: (Double) -> Void
    var body: some View {
        GeometryReader { box in
            Canvas { context, size in
                let dx = size.width / CGFloat(max(1, values.count))
                for (i, v) in values.enumerated() {
                    let h = max(2, CGFloat(v) * size.height)
                    let rect = CGRect(x: CGFloat(i) * dx, y: (size.height - h) / 2, width: max(1, dx - 0.5), height: h)
                    context.fill(Path(rect), with: .color(.accentColor.opacity(0.65)))
                }
                context.fill(Path(CGRect(x: fraction * size.width, y: 0, width: 2, height: size.height)), with: .color(.orange))
            }.contentShape(Rectangle())
                .gesture(DragGesture(minimumDistance: 0).onChanged { value in scrub((value.location.x / max(1, box.size.width)).limited(0, 1)) })
        }.accessibilityLabel("波形")
    }
    nonisolated static func render(_ source: MediaSource) throws -> [Double] {
        guard source.duration <= 900_000_000 else { return [] }
        let stream = PCMStream(source)
        var peaks = [Double](repeating: 0, count: 200)
        let total = Int((source.duration + 499999) / 500000)
        for block in 0..<total {
            try Task.checkCancellation()
            let buffer = try stream.read(block: Int64(block))
            for i in stride(from: 0, to: buffer.count, by: 32) {
                let index = min(199, (block * buffer.count + i) * 200 / (total * buffer.count))
                peaks[index] = max(peaks[index], Double(abs(buffer[i])), Double(abs(buffer[i+1])))
            }
        }
        let scale = max(0.0001, peaks.max() ?? 0)
        return peaks.map { sqrt($0 / scale) }
    }
}
