import SwiftUI

struct MarksView: View {
    @EnvironmentObject private var model: BandModel
    @EnvironmentObject private var room: Room
    @Environment(\.dismiss) private var dismiss
    @State private var a = ""
    @State private var b = ""
    @State private var draft: Mark?
    @State private var songID = ""
    private var marks: [Mark] { room.book.items }

    var body: some View {
        List {
            if room.authority {
                Button("在当前位置加书签", systemImage: "bookmark.fill") {
                    songID = room.book.songId
                    draft = Mark(positionMs: max(0, room.position()) / 1000, name: "书签 \(marks.count + 1)")
                }.disabled(marks.count >= 4096)
            }
            if room.canLoop && marks.count >= 2 {
                Section("A/B 循环") {
                    pick("A · 起点", $a)
                    pick("B · 终点", $b)
                    if room.range != nil {
                        Button("结束循环") { room.endLoop(); model.persistOpened() }
                    } else {
                        Button("从 A 点开始练习") {
                            room.setLoop(a, b)
                            if room.range != nil { model.persistOpened(); dismiss() }
                        }.disabled(a.isEmpty || b.isEmpty || a == b || room.plan.playing)
                    }
                }
            }
            Section("书签") {
                if marks.isEmpty { Text("还没有书签").foregroundStyle(.secondary) }
                ForEach(marks) { mark in
                    HStack {
                        Button {
                            room.jump(mark.exact(model.grid))
                            dismiss()
                        } label: {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(mark.name.isEmpty ? "未命名" : mark.name)
                                let us = mark.exact(model.grid)
                                Text("\(timeText(us, precise: true)) · \(model.grid.label(us))")
                                    .font(.caption).foregroundStyle(.secondary)
                            }.frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
                        }.buttonStyle(.plain).disabled(!room.authority)
                        if room.authority {
                            Button {
                                songID = room.book.songId
                                draft = mark
                            } label: { Image(systemName: "pencil") }.buttonStyle(.borderless).accessibilityLabel("编辑书签")
                        }
                    }.swipeActions {
                        if room.authority {
                            Button("删除", role: .destructive) { model.changeMarks(marks.filter { $0.id != mark.id }) }
                        }
                    }
                }
            }
        }
        .onAppear {
            let ids = Set(marks.map(\.id))
            let aID = room.range?.a ?? model.opened?.loopIDs.first ?? ""
            let bID = room.range?.b ?? model.opened?.loopIDs.last ?? ""
            a = ids.contains(aID) ? aID : marks.first?.id ?? ""
            b = ids.contains(bID) ? bID : marks.last?.id ?? ""
        }
        .onChange(of: marks.map(\.id), initial: true) { _, ids in
            if !ids.contains(a) { a = "" }
            if !ids.contains(b) { b = "" }
        }
        .sheet(item: $draft) { item in
            MarkEditor(initial: item, grid: model.grid) { saved in
                guard room.book.songId == songID else { return }
                model.changeMarks(marks.filter { $0.id != saved.id } + [saved])
            }
        }
    }
    private func pick(_ title: String, _ id: Binding<String>) -> some View {
        Picker(title, selection: id) {
            Text("选择书签").tag("")
            ForEach(marks) { mark in Text(mark.name + " · " + timeText(mark.exact(model.grid))).tag(mark.id) }
        }
    }
}

struct MarkEditor: View {
    let initial: Mark
    let grid: BeatGrid
    let save: (Mark) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var precise = false
    @State private var seconds = ""
    @State private var bar = 1
    @State private var beat = 1
    private var result: Mark? {
        var item = initial
        item.name = name.label(limit: 256, bytes: 1024)
        item.bar = precise ? nil : bar
        item.beat = precise ? nil : beat
        if precise {
            guard let value = Double(seconds.replacingOccurrences(of: ",", with: ".")), (0...86400).contains(value) else { return nil }
            item.positionMs = Micros((value * 1000).rounded())
        } else {
            guard (1...1_000_000).contains(bar), (1...grid.beatsPerBar).contains(beat) else { return nil }
            item.positionMs = item.exact(grid) / 1000
        }
        return item.valid ? item : nil
    }
    var body: some View {
        NavigationStack {
            Form {
                TextField("名称", text: $name)
                Picker("位置", selection: $precise) {
                    Text("小节与拍").tag(false)
                    Text("固定时间").tag(true)
                }.pickerStyle(.segmented)
                if precise { TextField("秒", text: $seconds).keyboardType(.decimalPad) }
                else { BarPicker(bar: $bar, beat: $beat, meter: grid.beatsPerBar) }
                if let result { Text(timeText(result.exact(grid), precise: true)).monospacedDigit() }
            }.navigationTitle("编辑书签").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("保存") { if let result { save(result); dismiss() } }.disabled(result == nil)
                    }
                }
        }
        .onAppear {
            let at = initial.exact(grid)
            let k = grid.index(at: at)
            name = initial.name
            precise = initial.bar == nil
            seconds = String(format: "%.3f", Double(at) / 1e6)
            bar = k / grid.beatsPerBar + 1
            beat = grid.beatInBar(k) + 1
        }
    }
}

struct BarPicker: View {
    @Binding var bar: Int
    @Binding var beat: Int
    let meter: Int
    var body: some View {
        HStack {
            Text(meter == 1 ? "第几拍" : "小节")
            Spacer()
            TextField("1", value: Binding(get: { bar }, set: { bar = $0.limited(1, 9999) }),
                      format: .number.grouping(.never)).multilineTextAlignment(.trailing)
                .keyboardType(.numberPad).frame(width: 80)
            Stepper("调整", value: $bar, in: 1...9999).labelsHidden().fixedSize()
        }
        if meter > 1 { Stepper("第 \(beat) 拍", value: $beat, in: 1...meter) }
        if beat > meter || beat < 1 {
            Button("调整到第 1 拍") { beat = 1 }
        }
    }
}
