import SwiftUI
import AVFoundation

struct TunerView: View {
    @StateObject private var input = TunerInput()
    @Environment(\.scenePhase) private var phase
    @Environment(\.openURL) private var open
    @State private var selected: GuitarString?
    private var target: GuitarString? { selected ?? input.measured.map(GuitarString.nearest) }
    private var cents: Double? {
        guard let target, let hz = input.measured else { return nil }
        return target.cents(hz)
    }
    private var tuningText: String {
        guard let cents else { return "拨响一根弦" }
        if abs(cents) <= 3 { return "音准" }
        return cents < 0 ? "偏低 · 调高" : "偏高 · 调低"
    }

    var body: some View {
        ScrollView {
            VStack(spacing: 18) {
                BandPanel(spacing: 22) {
                    HStack {
                        Text(selected == nil ? "自动识别" : "第 \(selected?.id ?? 0) 弦").font(.headline)
                        Spacer()
                        Text("A4 = 440 Hz").font(.subheadline.monospacedDigit()).foregroundStyle(.secondary)
                    }
                    VStack(spacing: 8) {
                        Text(target?.name ?? "—")
                            .font(.system(size: 72, weight: .bold, design: .rounded))
                            .foregroundStyle(abs(cents ?? 999) <= 3 ? Color.green : .primary)
                        Text(input.measured.map { String(format: "%.1f Hz", $0) } ?? "— Hz")
                            .font(.title3.monospacedDigit()).foregroundStyle(.secondary)
                    }.frame(maxWidth: .infinity)
                    gauge
                    Text(tuningText).font(.headline).frame(maxWidth: .infinity)
                    if let cents {
                        Text(String(format: "%+.1f 音分", cents)).font(.subheadline.monospacedDigit())
                            .frame(maxWidth: .infinity).foregroundStyle(.secondary)
                    }
                }
                HStack(spacing: 5) {
                    ForEach(GuitarString.standard) { string in
                        Button {
                            selected = string == selected ? nil : string
                        } label: {
                            VStack(spacing: 6) {
                                Text("\(string.id) 弦").font(.caption)
                                Text(string.name).font(.headline)
                            }.frame(maxWidth: .infinity, minHeight: 68)
                                .background(string == target ? Color.mintBeat : Color(uiColor: .secondarySystemGroupedBackground),
                                            in: RoundedRectangle(cornerRadius: 15))
                                .foregroundStyle(string == target ? Color.ink : .primary)
                        }.buttonStyle(.plain)
                    }
                }
                if selected != nil { Button("恢复自动识别") { selected = nil } }
                if !input.status.isEmpty { Text(input.status).foregroundStyle(.secondary) }
                if input.denied {
                    Button("前往系统设置开启麦克风") { if let url = URL(string: UIApplication.openSettingsURLString) { open(url) } }
                        .buttonStyle(BandButton(color: .ice))
                } else if !input.running {
                    Button(input.status.isEmpty ? "允许使用麦克风" : "重新开始") { Task { await input.start(ask: true) } }.buttonStyle(BandButton(color: .ice))
                }
            }.frame(maxWidth: 580).padding(18).frame(maxWidth: .infinity)
        }
        .paper().navigationTitle("吉他调音")
        .task { await input.start(ask: false) }
        .onChange(of: phase) { _, phase in
            if phase == .active { Task { await input.start(ask: false) } }
            else if phase == .background { input.stop() }
        }
        .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.interruptionNotification)) { note in
            if let value = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
               value == AVAudioSession.InterruptionType.began.rawValue { input.paused() }
        }
        .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.routeChangeNotification)) { note in
            guard let value = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt,
                  let reason = AVAudioSession.RouteChangeReason(rawValue: value),
                  reason == .oldDeviceUnavailable || reason == .newDeviceAvailable else { return }
            Task { if phase == .active { await input.reloadDevice() } }
        }
        .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.mediaServicesWereResetNotification)) { _ in
            input.paused()
        }
        .onDisappear { input.stop() }
    }

    private var gauge: some View {
        VStack {
            Canvas { context, size in
                let w = size.width - 14
                for i in 0...50 {
                    let x = 7 + CGFloat(i) * w / 50
                    let h: CGFloat = i == 25 ? 44 : (i % 5 == 0 ? 30 : 14)
                    let shape = Path(CGRect(x: x - 0.8, y: (size.height - h)/2, width: 1.6, height: h))
                    context.fill(shape, with: .color(abs(i - 25) <= 1 ? .green : .secondary.opacity(0.5)))
                }
                if let cents {
                    let x = 7 + ((cents.limited(-50, 50) + 50) / 100) * w
                    let needle = Path(roundedRect: CGRect(x: x-3, y: 1, width: 6, height: size.height-2), cornerRadius: 3)
                    context.fill(needle, with: .color(abs(cents) <= 3 ? .green : .orange))
                }
            }.frame(height: 58)
            HStack { Text("−50"); Spacer(); Text("0"); Spacer(); Text("+50") }
                .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
        }.animation(.linear(duration: 0.08), value: cents)
    }
}
