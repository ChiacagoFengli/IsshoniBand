import SwiftUI

extension Color {
    static let ice = Color(red: 0.54, green: 0.80, blue: 1.00)
    static let mintBeat = Color(red: 0.47, green: 0.90, blue: 0.85)
    static let ink = Color(red: 0.08, green: 0.17, blue: 0.28)
}

struct BeatFace: View {
    let plan: RoomPlan
    let hostUs: Micros

    var body: some View {
        let grid = plan.grid
        let tick = plan.moment(hostUs)
        let waiting = plan.playing && tick.us < tick.music
        let counting = plan.playing && tick.us < tick.target
        let k = grid.index(at: tick.video)
        let beat = grid.beatInBar(k)
        let remain = max(1, Int(ceil(Double(tick.target - tick.video) / grid.step - 1e-8)))
        VStack(alignment: .leading, spacing: 18) {
            HStack {
                Label(grid.tempoText + " BPM", systemImage: "metronome.fill")
                Spacer()
                Text(grid.meterText)
            }.font(.subheadline.weight(.medium)).foregroundStyle(.white.opacity(0.8))
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                if waiting {
                    Text("准备").font(.largeTitle.bold())
                } else if counting {
                    Text("预备").font(.title3)
                    number(remain)
                    Text("拍")
                } else if grid.beatsPerBar == 1 {
                    number(k + 1)
                    Text("拍")
                } else {
                    number(k / grid.beatsPerBar + 1)
                    Text("小节")
                    number(beat + 1)
                    Text("拍")
                }
                Spacer(minLength: 0)
                if tick.turn > 0 { Text("第 \(tick.turn + 1) 遍").font(.caption.bold()).foregroundStyle(Color.mintBeat) }
            }
            .frame(minHeight: 60, alignment: .center)
            .minimumScaleFactor(0.6).lineLimit(1)
            HStack(spacing: 6) {
                ForEach(0..<grid.beatsPerBar, id: \.self) { index in
                    Capsule().fill(index == beat && !waiting ? (counting ? Color.orange : Color.mintBeat) : Color.white.opacity(0.19))
                        .frame(height: 9)
                }
            }
            .accessibilityHidden(true)
        }
        .padding(22).foregroundStyle(.white)
        .background(LinearGradient(colors: [.ink, Color(red: 0.10, green: 0.24, blue: 0.34)],
                                   startPoint: .leading, endPoint: .bottomTrailing),
                    in: RoundedRectangle(cornerRadius: 24, style: .continuous))
    }

    private func number(_ n: Int) -> some View {
        Text(String(n)).font(.system(size: 52, weight: .bold, design: .rounded)).monospacedDigit()
    }
}
