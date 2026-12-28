import SwiftUI

struct HomeView: View {
    @EnvironmentObject private var model: BandModel
    @EnvironmentObject private var room: Room
    @EnvironmentObject private var library: Library
    @EnvironmentObject private var prefs: Preferences
    @State private var naming = false
    @State private var creating = false
    @State private var starting = false
    @State private var title = ""
    @State private var controls: Sheet?
    private enum Sheet: String, Identifiable {
        case join, library, output, tools, settings
        var id: String { rawValue }
    }

    var body: some View {
        GeometryReader { size in
            ScrollView {
                VStack(spacing: 24) {
                    header
                    if let error = library.loadError {
                        BandPanel {
                            Text(error)
                            Button("重新读取") { library.retry() }
                        }
                    }
                    if size.size.width > 760 {
                        HStack(alignment: .top, spacing: 20) {
                            actions
                            rows
                        }
                    } else {
                        actions
                        rows
                    }
                }.frame(maxWidth: size.size.width > 760 ? 1024 : 580).padding(.horizontal, 20)
                    .padding(.top, 24).padding(.bottom, 32).frame(maxWidth: .infinity)
            }
        }.paper()
        .sheet(item: $controls) { sheet in
            switch sheet {
            case .join: JoinView(discovery: room.discovery)
            case .library: Modal(title: "本地曲库") { LibraryView() }
            case .output: Modal(title: "耳机与延迟") { OutputSettings() }
            case .settings: Modal(title: "软件设置") { SettingsView() }
            case .tools:
                Modal(title: "辅助小功能") {
                    List {
                        NavigationLink { TransferView(library: library) } label: {
                            Label("文件传输", systemImage: "arrow.left.arrow.right")
                        }
                        NavigationLink { InboxView() } label: {
                            Label("收件箱", systemImage: "tray").badge(library.catalog.mail.count)
                        }
                        NavigationLink { TunerView() } label: {
                            Label("吉他调音", systemImage: "tuningfork")
                        }
                    }
                }
            }
        }
        .namePrompt("我的名字", open: $naming, initial: model.name) { prefs.view.name = $0.label(limit: 60) }
        .alert("创建排练房", isPresented: $creating) {
            TextField("房间名称", text: $title)
            Button("取消", role: .cancel) {}
            Button("创建") {
                starting = true
                Task { await model.startHost(title); starting = false }
            }.disabled(title.label().isEmpty)
        }
        .disabled(starting)
        .overlay { if starting { ProgressView("正在建房").padding().background(.regularMaterial, in: RoundedRectangle(cornerRadius: 20)) } }
    }

    private var header: some View {
        HStack(spacing: 10) {
            BandLogo().frame(width: 46, height: 46)
            VStack(alignment: .leading, spacing: 1) {
                Text("一休尼帮多").font(.title2.bold()).lineLimit(1).minimumScaleFactor(0.72)
                Text("IsshoniBand").font(.subheadline.weight(.medium)).foregroundStyle(.secondary)
            }
            Spacer(minLength: 8)
            Button { naming = true } label: {
                HStack(spacing: 8) {
                    Text(model.name).lineLimit(1).truncationMode(.tail)
                    Image(systemName: "pencil").foregroundStyle(.secondary)
                }.padding(.horizontal, 14).frame(minHeight: 44)
                    .background(Color(uiColor: .secondarySystemGroupedBackground), in: Capsule())
            }.buttonStyle(.plain).frame(maxWidth: 145, alignment: .trailing).accessibilityLabel("我的名字，\(model.name)")
        }
    }
    private var actions: some View {
        VStack(spacing: 14) {
            HStack(spacing: 12) {
                card(personal: false)
                card(personal: true)
            }
            Button { controls = .join } label: {
                HStack(spacing: 12) {
                    Image(systemName: "dot.radiowaves.left.and.right").font(.title2)
                    Text("加入排练房").font(.headline)
                    Spacer()
                    Image(systemName: "arrow.right").font(.headline)
                }.padding(.horizontal, 20).frame(minHeight: 62)
                    .background(Color(uiColor: .secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 24))
            }.buttonStyle(.plain)
        }
    }
    private func card(personal: Bool) -> some View {
        let palette = prefs.view.accent
        return Button {
            if personal { model.beginPractice() }
            else {
                title = "排练房 " + Date().formatted(.dateTime.hour(.twoDigits(amPM: .omitted)).minute(.twoDigits))
                creating = true
            }
        } label: {
            GeometryReader { box in
                ZStack(alignment: .bottomTrailing) {
                    (personal ? palette.secondary : palette.primary)
                    Record(label: personal ? palette.primary : palette.secondary)
                        .frame(width: min(145, box.size.width * 0.72)).offset(x: 23, y: 29)
                    VStack(alignment: .leading) {
                        Text(personal ? "个人练习" : "创建排练房")
                            .font(.title3.bold()).foregroundStyle(.black).lineLimit(1).minimumScaleFactor(0.7)
                        Spacer()
                        Image(systemName: personal ? "person" : "person.2")
                            .font(.title3.weight(.medium))
                            .foregroundStyle(personal ? palette.secondary : palette.primary)
                            .frame(width: 42, height: 42).background(.black, in: Circle()).accessibilityHidden(true)
                    }.padding(16).frame(maxWidth: .infinity, alignment: .leading)
                }.clipShape(RoundedRectangle(cornerRadius: 30))
                    .overlay(RoundedRectangle(cornerRadius: 30).stroke(Color.ink.opacity(0.3), lineWidth: 1))
            }.frame(height: 154)
        }.buttonStyle(.plain)
    }
    private var rows: some View {
        BandPanel(spacing: 4) {
            row(.library, "本地曲库", "music.note.list", "\(library.catalog.songs.count) 首曲目")
            Divider().padding(.leading, 40)
            row(.output, "耳机与延迟", "headphones", "\(prefs.mix.audioDelay) ms")
            Divider().padding(.leading, 40)
            row(.tools, "辅助小功能", "square.grid.2x2", "文件传输、调音")
            Divider().padding(.leading, 40)
            row(.settings, "软件设置", "gearshape", "")
        }
    }
    private func row(_ sheet: Sheet, _ text: String, _ symbol: String, _ value: String) -> some View {
        Button { controls = sheet } label: {
            IconRow(label: text, symbol: symbol, detail: value)
        }.buttonStyle(.plain)
    }
}

struct JoinView: View {
    @EnvironmentObject private var model: BandModel
    @EnvironmentObject private var room: Room
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var discovery: Bonjour
    @State private var manual = ""
    @State private var issue: String?
    private var connecting: Bool { room.role == .member && !room.joined }

    var body: some View {
        NavigationStack {
            List {
                if connecting {
                    Section {
                        HStack {
                            ProgressView().padding(.trailing, 10)
                            VStack(alignment: .leading) {
                                Text(room.status)
                                Text(room.endpoint?.address ?? "").font(.caption).foregroundStyle(.secondary)
                            }
                        }
                        Button("取消连接") { room.leave(); discovery.search(Wire.room) }
                    }
                } else {
                    Section("附近的排练房") {
                        if discovery.nearby.isEmpty {
                            Label(discovery.issue ?? "正在同一 Wi-Fi 下搜索", systemImage: "wifi")
                                .foregroundStyle(.secondary)
                        }
                        ForEach(discovery.nearby) { peer in
                            Button { room.join(peer.endpoint, name: model.name) } label: {
                                HStack {
                                    VStack(alignment: .leading, spacing: 4) {
                                        Text(peer.name).font(.headline)
                                        Text([peer.owner, peer.endpoint.address].filter { !$0.isEmpty }.joined(separator: " · "))
                                            .font(.caption).foregroundStyle(.secondary)
                                    }
                                    Spacer()
                                    Text(peer.compatible ? "加入" : "版本不兼容").font(.subheadline)
                                }
                            }.disabled(!peer.compatible)
                        }
                    }
                    Section("手动加入") {
                        TextField("主机地址，例如 192.168.1.8:9090", text: $manual)
                            .keyboardType(.numbersAndPunctuation).textInputAutocapitalization(.never).autocorrectionDisabled()
                        Button("连接") {
                            guard let address = Endpoint(manual: manual) else { issue = "请输入局域网地址和有效端口。"; return }
                            issue = nil
                            room.join(address, name: model.name)
                        }.disabled(manual.trimmed.isEmpty)
                        if let issue { Text(issue).foregroundStyle(.red) }
                    }
                    NavigationLink { HelpView(initial: "join") } label: { Text("搜不到房间？") }
                }
            }.navigationTitle("加入排练房").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .topBarLeading) { Button("取消") { dismiss() } }
                    ToolbarItem(placement: .topBarTrailing) { Button("刷新") { discovery.search(Wire.room) }.disabled(connecting) }
                }
        }
        .bandAlert()
        .onAppear { if room.role == .idle { discovery.search(Wire.room) } }
        .onDisappear {
            discovery.stopSearch()
            if connecting { room.leave() }
        }
        .onChange(of: room.role) { _, role in if role == .idle { discovery.search(Wire.room) } }
    }
}
