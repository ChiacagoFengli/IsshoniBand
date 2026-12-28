import SwiftUI

struct PracticeView: View {
    @State private var plan = RoomPlan(grid: BeatGrid(countInBars: 1))
    var body: some View {
        NavigationStack {
            Form {
                TimelineView(.periodic(from: .now, by: plan.playing ? 0.03 : 1)) { _ in
                    BeatFace(plan: plan, hostUs: monotonicUs())
                }.listRowInsets(EdgeInsets()).listRowBackground(Color.clear)
                Section {
                    Stepper("速度 \(plan.grid.bpm) BPM", value: $plan.grid.bpm, in: 30...325)
                    Stepper(plan.grid.meterText, value: $plan.grid.beatsPerBar, in: 1...12)
                    Stepper("预备 \(plan.grid.countInBars) 小节", value: $plan.grid.countInBars, in: 0...8)
                }.disabled(plan.playing)
                Section {
                    Button {
                        let now = monotonicUs()
                        plan = plan.playing ? plan.paused(at: now) : plan.started(at: now + 600_000, point: plan.positionUs)
                    } label: {
                        Label(plan.playing ? "暂停" : "开始", systemImage: plan.playing ? "pause.fill" : "play.fill")
                            .font(.headline).frame(maxWidth: .infinity)
                    }
                    Button("回到开头") { plan = plan.seek(0) }.frame(maxWidth: .infinity)
                }
            }.navigationTitle("个人练习")
        }
    }
}
