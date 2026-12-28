import SwiftUI

struct SettingsView: View {
    @EnvironmentObject private var prefs: Preferences
    @EnvironmentObject private var library: Library
    @EnvironmentObject private var model: BandModel
    @State private var naming = false

    var body: some View {
        Form {
            Section("个人设置") {
                Button { naming = true } label: { LabeledContent("我的名字", value: model.name) }
                Toggle("排练时保持亮屏", isOn: $prefs.view.keepAwake)
                NavigationLink("全屏看谱与手势") { LayoutSettings() }
                NavigationLink("耳机与延迟") { OutputSettings() }
            }
            Section("外观") {
                Picker("主题", selection: $prefs.view.theme) {
                    ForEach(Theme.allCases) { Text($0.rawValue).tag($0) }
                }.pickerStyle(.segmented)
                HStack(spacing: 12) {
                    ForEach(Palette.allCases) { palette in
                        Button { prefs.view.accent = palette } label: {
                            ZStack {
                                Circle().fill(LinearGradient(
                                    stops: [.init(color: palette.primary, location: 0.5), .init(color: palette.secondary, location: 0.5)],
                                    startPoint: .topLeading, endPoint: .bottomTrailing))
                                if prefs.view.accent == palette { Image(systemName: "checkmark").bold().foregroundStyle(Color.ink) }
                            }.frame(width: 48, height: 48)
                                .overlay(Circle().stroke(Color.ink.opacity(0.22), lineWidth: 1))
                        }.buttonStyle(.borderless).accessibilityLabel(palette.rawValue)
                        if palette != .leaf { Spacer(minLength: 0) }
                    }
                }.padding(.vertical, 5)
            }
            Section("本机存储") {
                let count = library.catalog.files.reduce(Int64(0)) { $0 + $1.bytes }
                let received = library.catalog.mail.reduce(Int64(0)) { $0 + $1.bytes }
                LabeledContent("曲库文件", value: ByteCountFormatter.string(fromByteCount: count, countStyle: .file))
                NavigationLink { InboxView() } label: {
                    LabeledContent("收件箱", value: ByteCountFormatter.string(fromByteCount: received, countStyle: .file))
                }
            }
            Section {
                NavigationLink { AboutView() } label: { LabeledContent("关于软件", value: Wire.app) }
            }
        }.namePrompt("我的名字", open: $naming, initial: model.name) { prefs.view.name = $0.label(limit: 60) }
    }
}

struct LayoutSettings: View {
    @EnvironmentObject private var prefs: Preferences
    var body: some View {
        Form {
            Section("视频谱和 GP 谱") {
                Toggle("左手布局", isOn: $prefs.view.leftHanded)
                Toggle("大号控制键", isOn: $prefs.view.largeControls)
                Toggle("顶部显示拍位", isOn: $prefs.view.showPosition)
                Toggle("显示进度条", isOn: $prefs.view.showSeconds)
                Toggle("进退一拍", isOn: $prefs.view.showBeatSteps)
                Toggle("进退小节", isOn: $prefs.view.showBarSteps)
                Toggle("显示书签", isOn: $prefs.view.showMarks)
            }
            Section {
                Toggle("播放时自动隐藏控制条", isOn: $prefs.view.autoHide)
                if prefs.view.autoHide {
                    Stepper("\(prefs.view.hideSeconds) 秒后隐藏", value: $prefs.view.hideSeconds, in: 2...15)
                }
                Toggle("手势打开看谱设置", isOn: $prefs.view.gestures)
            } footer: {
                Text("轻点视频或谱面空白处可显示控制条。开启手势后，单指长按、双指轻点或双指下滑能打开设置。")
            }
        }.navigationTitle("全屏看谱与手势")
    }
}

private struct AboutView: View {
    var body: some View {
        List {
            Section {
                HStack(spacing: 14) {
                    BandLogo().frame(width: 60, height: 60)
                    VStack(alignment: .leading, spacing: 3) {
                        Text("一休尼帮多").font(.title2.bold())
                        Text("iOS \(Wire.app) · 开发草稿").foregroundStyle(.secondary)
                    }
                }
                LabeledContent("联机协议", value: String(Wire.version))
                NavigationLink { HelpView() } label: { Label("使用帮助", systemImage: "book") }
            }
            Section("项目") {
                Link("反馈问题", destination: URL(string: "https://github.com/ChiacagoFengli/IsshoniBand/issues")!)
                NavigationLink("开源许可") {
                    List {
                        license("alphaTab · MPL 2.0", file: "LICENSE")
                        license("Bravura · SIL OFL 1.1", file: "Bravura-OFL.txt")
                    }.navigationTitle("开源许可")
                }
            }
        }.navigationTitle("关于软件")
    }
    private func license(_ title: String, file: String) -> some View {
        NavigationLink(title) {
            ScrollView {
                if let url = Bundle.main.resourceURL?.appendingPathComponent("gp").appendingPathComponent(file),
                   let text = try? String(contentsOf: url, encoding: .utf8) {
                    Text(text).font(.footnote).textSelection(.enabled).padding()
                }
            }.navigationTitle(title)
        }
    }
}
