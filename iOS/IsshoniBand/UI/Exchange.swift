import SwiftUI

struct TransferView: View {
    @EnvironmentObject private var model: BandModel
    @StateObject private var desk: TransferDesk
    @State private var pick = false
    @State private var pickingLibrary = false
    @State private var generating = false
    @State private var selected: Nearby?
    @State private var closing = false
    @Environment(\.dismiss) private var dismiss

    init(library: Library) { _desk = StateObject(wrappedValue: TransferDesk(library: library)) }

    var body: some View {
        List {
            Section {
                LabeledContent(model.name) { Text(desk.code).font(.title2.monospaced().bold()) }
                if !desk.active { Button("重新开启") { Task { await desk.start(name: model.name) } } }
                NavigationLink { InboxView() } label: { Label("收件箱", systemImage: "tray") }
                    .disabled(desk.busy)
            } header: { Text("本机 · 核对四位识别码") }
            if desk.busy || !desk.detail.isEmpty || generating {
                Section {
                    if generating { ProgressView("正在打包") }
                    else if let status = desk.progress {
                        Text(status.name).font(.subheadline).lineLimit(2)
                        ProgressView(value: status.fraction)
                    } else { Text(desk.detail).foregroundStyle(desk.failed ? Color.orange : .primary) }
                    if desk.busy { Button("取消传输", role: .destructive) { desk.cancel() } }
                }
            }
            Section("待发送 · \(desk.items.count) / 32") {
                ForEach(desk.items) { item in
                    LabeledContent(item.info.name, value: ByteCountFormatter.string(fromByteCount: item.info.size, countStyle: .file))
                }.onDelete { desk.items.remove(atOffsets: $0) }
                Button("从「文件」选择", systemImage: "folder") { pick = true }
                Button("从曲库选择", systemImage: "music.note.list") { pickingLibrary = true }
            }.disabled(desk.busy || generating)
            Peers(discovery: desk.discovery, disabled: desk.items.isEmpty || desk.busy || generating) { selected = $0 }
        }
        .navigationTitle("文件传输")
        .task { await desk.start(name: model.name) }
        .onDisappear { if !pick && !pickingLibrary && !desk.busy { desk.stop() } }
        .onChange(of: closing) { _, value in if value { desk.stop(); dismiss() } }
        .background(TransferLifetime(desk: desk))
        .fileImporter(isPresented: $pick, allowedContentTypes: [.data], allowsMultipleSelection: true) { result in
            do {
                let items = try result.get().map { try Outgoing($0) }
                append(items)
            } catch { desk.error("无法读取文件，请确认它已下载到本机。") }
        }
        .sheet(isPresented: $pickingLibrary) {
            Modal(title: "选择发送内容") { chooseItems }
        }
        .alert("接收文件？", isPresented: Binding(get: { desk.pending != nil }, set: { _ in }), presenting: desk.pending) { _ in
            Button("拒绝", role: .cancel) { desk.respond(false) }
            Button("接收") { desk.respond(true) }
        } message: { offer in
            let list = offer.files.prefix(4).map(\.name).joined(separator: "\n")
            let size = ByteCountFormatter.string(fromByteCount: offer.bytes, countStyle: .file)
            Text("来自 \(offer.sender) · 共 \(offer.files.count) 份 · \(size)\n\(list)")
        }
        .confirmationDialog("发送给 \(selected?.name ?? "") · \(selected?.code ?? "")？",
                            isPresented: Binding(get: { selected != nil }, set: { if !$0 { selected = nil } }),
                            titleVisibility: .visible, presenting: selected) { peer in
            Button("发送 \(desk.items.count) 份") { desk.send(to: peer) }
            Button("取消", role: .cancel) {}
        }
        .interactiveDismissDisabled(desk.busy)
    }

    private func append(_ items: [Outgoing]) {
        let added = desk.items + items
        guard added.count <= 32, added.reduce(Int64(0), { $0 + $1.info.size }) <= FileOffer.limit else {
            desk.error("每批最多 32 份，共 17 GB。")
            return
        }
        desk.items = added
    }
    private var chooseItems: some View {
        List {
            Section("文件 · 含 GP 谱") {
                ForEach(desk.library.catalog.files) { file in
                    Button {
                        model.perform {
                            append([try Outgoing(desk.library.disk.url(file), name: file.name)])
                            pickingLibrary = false
                        }
                    } label: { LocalRow(file: file) }.buttonStyle(.plain)
                }
            }
            Section {
                ForEach(desk.library.catalog.songs) { song in
                    Button {
                        pickingLibrary = false
                        generating = true
                        Task {
                            defer { generating = false }
                            do {
                                let export = try desk.library.export(song)
                                let stage = try await taskValue(Task.detached { try export.export() })
                                append([try Outgoing(stage.url, stage: stage)])
                            } catch { desk.error("生成曲目包失败，请检查本机文件和可用空间。") }
                        }
                    } label: { SongRow(song: song) }.buttonStyle(.plain)
                }
            } header: { Text("曲目包") } footer: { Text("GP 谱需单独勾选发送。") }
        }
    }
}

private struct TransferLifetime: UIViewRepresentable {
    let desk: TransferDesk
    final class Keeper: UIView {}
    func makeUIView(context: Context) -> Keeper { Keeper() }
    func updateUIView(_ view: Keeper, context: Context) {}
    func makeCoordinator() -> TransferDesk { desk }
    static func dismantleUIView(_ view: Keeper, coordinator: TransferDesk) { coordinator.stop() }
}

private struct Peers: View {
    @ObservedObject var discovery: Bonjour
    let disabled: Bool
    let select: (Nearby) -> Void
    var body: some View {
        Section("选择接收设备") {
            if discovery.nearby.isEmpty {
                Text(discovery.issue ?? "请队友在同一 Wi-Fi 打开「文件传输」。").foregroundStyle(.secondary)
            }
            ForEach(discovery.nearby) { peer in
                Button { select(peer) } label: {
                    HStack {
                        Image(systemName: "iphone.gen3")
                        Text(peer.name)
                        Spacer()
                        Text(peer.compatible ? peer.code : "版本不兼容").font(.body.monospaced())
                    }
                }.disabled(disabled || !peer.compatible)
            }
        }
    }
}

struct InboxView: View {
    @EnvironmentObject private var library: Library
    @EnvironmentObject private var model: BandModel
    @State private var remove: Mail?
    @State private var status = ""
    var body: some View {
        List {
            if library.importing { ProgressView(library.progress) }
            else if !status.isEmpty { Text(status).foregroundStyle(.secondary) }
            if library.catalog.mail.isEmpty {
                ContentUnavailableView("收件箱为空", systemImage: "tray")
            }
            ForEach(library.catalog.mail) { item in
                VStack(alignment: .leading, spacing: 8) {
                    Text(item.name).font(.headline)
                    Text("\(item.sender) · \(item.sizeText) · \(item.received.formatted())").font(.caption).foregroundStyle(.secondary)
                    HStack {
                        Button(item.name.isSongZip ? "导入曲目" : "导入曲库") {
                            Task {
                                do {
                                    let result = try await library.importURLs([library.disk.url(item)])
                                    status = result.message
                                } catch { model.warn(error) }
                            }
                        }.disabled(library.importing || item.bytes == 0)
                        Spacer()
                        ShareLink(item: library.disk.url(item)) { Label("存到文件", systemImage: "square.and.arrow.up") }
                    }.buttonStyle(.borderless)
                }.swipeActions { Button("删除", role: .destructive) { remove = item } }
            }
        }.navigationTitle("收件箱")
        .confirmationDialog("从收件箱删除「\(remove?.name ?? "")」？已导入曲库的副本会保留。",
                            isPresented: Binding(get: { remove != nil }, set: { if !$0 { remove = nil } }),
                            titleVisibility: .visible, presenting: remove) { item in
            Button("删除", role: .destructive) { model.perform { try library.removeMail(item) } }
        }
    }
}

struct ExchangeView: View {
    @EnvironmentObject private var library: Library
    @EnvironmentObject private var model: BandModel
    @EnvironmentObject private var exchange: RoomFiles
    @EnvironmentObject private var room: Room
    @State private var picked = Set<String>()
    @State private var whole = false
    @State private var activity: Task<Void, Never>?
    private var scope: Song {
        var song = model.currentSong(named: room.book.presetName)
        if !whole {
            song.tracks = library.catalog.files.filter { !$0.isScore && picked.contains($0.id) }.map { file in
                song.tracks.first(where: { $0.id == file.id }) ?? file.track ?? TrackChoice(id: file.id)
            }
        }
        return song
    }
    private var available: [LocalFile] {
        library.catalog.files.filter { file in !file.isScore && (!whole || scope.tracks.contains { $0.id == file.id }) }
    }
    var body: some View {
        List {
            if !exchange.detail.isEmpty {
                Section {
                    Text(exchange.detail).foregroundStyle(exchange.failed ? Color.orange : .primary)
                    if exchange.busy {
                        ProgressView(value: exchange.progress)
                        Button("取消", role: .destructive) { activity?.cancel(); exchange.cancel() }
                    }
                }
            }
            if !room.canShare { Text("请连接到房间，并在暂停时共享。").foregroundStyle(.secondary) }
            Section("队友的共享") {
                let offers = room.listings.filter { $0.owner != room.selfID }
                if offers.isEmpty { Text("暂无共享").foregroundStyle(.secondary) }
                ForEach(offers) { listing in
                    NavigationLink { DownloadView(item: listing) } label: {
                        VStack(alignment: .leading) {
                            Text(listing.song ? listing.data.song.name : "共享分轨")
                            Text("\(listing.author) · \(listing.data.tracks.count) 条分轨").font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
            }
            Section("我正在共享") {
                ForEach(room.listings.filter { $0.owner == room.selfID }) { mine in
                    Button(mine.song ? "撤回曲目" : "撤回分轨", role: .destructive) { exchange.withdraw(mine.song) }
                }
            }
            Section {
                if room.role == .host {
                    Picker("分享范围", selection: $whole) {
                        Text("分轨").tag(false)
                        Text("当前曲目").tag(true)
                    }.pickerStyle(.segmented)
                        .onChange(of: whole) { _, _ in picked = Set(available.map(\.id)) }
                }
                if whole && model.opened == nil { Text("请先把当前编排存为曲目。").foregroundStyle(.secondary) }
                ForEach(available) { file in
                    Button {
                        if !picked.insert(file.id).inserted { picked.remove(file.id) }
                    } label: {
                        HStack {
                            LocalRow(file: file)
                            Image(systemName: picked.contains(file.id) ? "checkmark.circle.fill" : "circle")
                        }
                    }.buttonStyle(.plain)
                }
                Button(whole ? "共享曲目" : "共享所选分轨") {
                    let value = scope
                    activity = Task { await exchange.publish(value, ids: picked, whole: whole) }
                }.disabled(whole ? model.opened == nil : picked.isEmpty)
            } header: { Text("添加共享") } footer: {
                Text("仅队友可见。曲目包含编排和所选音视频分轨。GP 谱请使用首页的「文件传输」。")
            }.disabled(!room.canShare || exchange.busy)
        }
        .onAppear { if picked.isEmpty, let track = model.track { picked.insert(track.id) } }
        .onDisappear { activity?.cancel() }
    }
}

private struct DownloadView: View {
    let item: ShareListing
    @EnvironmentObject private var room: Room
    @EnvironmentObject private var exchange: RoomFiles
    @EnvironmentObject private var model: BandModel
    @Environment(\.dismiss) private var dismiss
    @State private var selection: Set<Int> = []
    @State private var download: Task<Void, Never>?
    private var available: Bool { room.canShare && room.listings.contains(item) }
    var body: some View {
        List {
            Section(item.author) {
                if item.song { Text(item.data.song.name).font(.headline) }
                ForEach(item.data.tracks.indices, id: \.self) { i in
                    let part = item.data.tracks[i]
                    Button {
                        if !selection.insert(i).inserted { selection.remove(i) }
                    } label: {
                        HStack {
                            Image(systemName: selection.contains(i) ? "checkmark.circle.fill" : "circle")
                            Text(part.name)
                            Spacer()
                            Text(ByteCountFormatter.string(fromByteCount: part.bytes, countStyle: .file))
                                .font(.caption).foregroundStyle(.secondary)
                        }
                    }.buttonStyle(.plain)
                }
            }
            if !available { Text("共享已失效，或房间正在播放。") }
            else if exchange.busy {
                ProgressView(value: exchange.progress)
                Button("取消", role: .destructive) { download?.cancel(); exchange.cancel() }
            } else {
                if item.song { Button("收藏曲目与所选分轨") { save(song: true) } }
                Button("保存到本机曲库") { save(song: false) }.disabled(selection.isEmpty)
                if selection.count == 1 {
                    Button("保存并使用当前分轨") { save(song: false, use: true) }
                }
            }
            if exchange.failed { Text(exchange.detail).foregroundStyle(.orange) }
        }.navigationTitle("接收共享")
        .onAppear { selection = Set(item.data.tracks.indices) }
        .onDisappear { download?.cancel(); if exchange.busy { exchange.cancel() } }
    }
    private func save(song: Bool, use: Bool = false) {
        let ids = selection.sorted()
        download = Task {
            if let receipt = await exchange.get(item, indices: ids, saveSong: song) {
                if use, let file = receipt.files.first { await model.pick(file) }
                dismiss()
            }
        }
    }
}
