import SwiftUI
import AVKit

enum Shelf: String, Identifiable, CaseIterable {
    case songs = "曲目"
    case media = "音视频"
    case score = "GP 谱"
    var id: String { rawValue }
}

struct LibraryView: View {
    @EnvironmentObject private var library: Library
    @EnvironmentObject private var model: BandModel
    @EnvironmentObject private var room: Room
    @Environment(\.dismiss) private var dismiss
    let selecting: Shelf?
    @State private var tab: Shelf
    @State private var search = ""
    @State private var importing = false
    @State private var status = ""
    @State private var adding = false
    @State private var preview: LocalFile?

    init(selecting: Shelf? = nil) {
        self.selecting = selecting
        _tab = State(initialValue: selecting ?? .songs)
    }
    private var songs: [Song] {
        library.catalog.songs.filter { search.trimmed.isEmpty || $0.name.localizedCaseInsensitiveContains(search.trimmed) }
    }
    private var files: [LocalFile] {
        library.catalog.files.filter { $0.isScore == (tab == .score) &&
            (search.trimmed.isEmpty || $0.name.localizedCaseInsensitiveContains(search.trimmed)) }
    }
    private var relevant: Set<String> {
        guard let song = model.opened else { return [] }
        return Set(song.tracks.map(\.id) + song.scores.map(\.id))
    }
    var body: some View {
        List {
            if selecting == nil {
                Picker("曲库分类", selection: $tab) {
                    ForEach(Shelf.allCases) { Text($0.rawValue).tag($0) }
                }.pickerStyle(.segmented).listRowBackground(Color.clear).listRowInsets(.init())
            }
            Section {
                Button("从「文件」导入", systemImage: "square.and.arrow.down") { importing = true }
                if selecting == nil && tab == .songs {
                    Button("新建曲目", systemImage: "plus") { adding = true }
                }
                if library.importing { ProgressView(library.progress) }
                else if !status.isEmpty { Text(status).font(.subheadline).foregroundStyle(.secondary) }
            }.disabled(library.importing || model.loading)
            if tab == .songs {
                Section("曲目 · \(songs.count)") {
                    ForEach(songs) { song in
                        if selecting == .songs {
                            Button { pick(song) } label: { SongRow(song: song) }.buttonStyle(.plain).disabled(!model.mayEdit)
                        } else {
                            NavigationLink { SongDetail(id: song.id) } label: { SongRow(song: song) }
                        }
                    }
                }
            } else {
                if selecting != nil {
                    let local = files.filter { relevant.contains($0.id) }
                    if !local.isEmpty {
                        Section("当前曲目") { ForEach(local) { file in fileButton(file) } }
                    }
                }
                Section("本机 · \(files.count)") {
                    ForEach(files) { file in
                        if selecting != nil { fileButton(file) }
                        else { NavigationLink { FileDetail(id: file.id) } label: { LocalRow(file: file) } }
                    }
                }
            }
            if tab == .songs ? songs.isEmpty : files.isEmpty {
                ContentUnavailableView(search.isEmpty ? "还没有\(tab.rawValue)" : "没有匹配结果",
                                       systemImage: search.isEmpty ? "music.note.list" : "magnifyingglass")
                    .listRowBackground(Color.clear)
            }
        }
        .searchable(text: $search, prompt: "搜索曲库")
        .libraryImporter($importing) { receipt in
            status = receipt.message
            if let song = receipt.song {
                if selecting == .songs { pick(song) }
                else if selecting == nil { tab = .songs }
            } else if let first = receipt.files.first {
                let type: Shelf = first.isScore ? .score : .media
                if selecting == nil { tab = type }
                else if selecting == type && receipt.files.count == 1 { pick(first) }
                else if selecting != type { status = "已存入「\(type.rawValue)」，请从对应入口选择。" }
            }
        }
        .namePrompt("新建曲目", open: $adding) { name in
            model.perform { try library.storeSong(Song(preset: TrackPreset(name: name))) }
        }
        .fullScreenCover(item: $preview) { file in FilePreview(file: file) }
    }

    private func pick(_ song: Song) {
        Task {
            await model.openSong(song)
            if model.openedID == song.id { dismiss() }
        }
    }
    private func pick(_ file: LocalFile) {
        Task {
            await model.pick(file)
            if model.track?.id == file.id || model.score?.id == file.id { dismiss() }
        }
    }
    private func fileButton(_ file: LocalFile) -> some View {
        HStack {
            Button { pick(file) } label: {
                LocalRow(file: file)
            }.buttonStyle(.plain).disabled(!model.mayEdit)
            if model.track?.id == file.id || model.score?.id == file.id { Image(systemName: "checkmark").foregroundStyle(Color.accentColor) }
            Button { preview = file } label: { Image(systemName: file.isScore ? "eye" : "play.circle").font(.title2) }
                .buttonStyle(.borderless).accessibilityLabel("预览")
        }
    }
}

struct SongRow: View {
    var song: Song
    var body: some View {
        HStack(spacing: 14) {
            Record(label: .ice).frame(width: 44, height: 44)
            VStack(alignment: .leading, spacing: 4) {
                Text(song.name).font(.headline).lineLimit(2)
                let grid = song.preset.grid
                Text("\(grid.tempoText) BPM · \(song.tracks.count) 条分轨 · \(song.scores.count) 份谱")
                    .font(.caption).foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
        }.contentShape(Rectangle())
    }
}

struct SongDetail: View {
    let id: String
    @EnvironmentObject private var model: BandModel
    @EnvironmentObject private var library: Library
    @Environment(\.dismiss) private var dismiss
    @State private var naming = false
    @State private var duplicating = false
    @State private var remove = false
    @State private var exporting = false
    @State private var export: Stage?
    @State private var attach = false
    private var song: Song? { library.catalog.song(id) }
    var body: some View {
        List {
            if let song {
                Section {
                    SongRow(song: song)
                    Button("开始个人练习", systemImage: "play.fill") {
                        model.beginPractice()
                        Task { await model.openSong(song) }
                    }
                }
                Section("音视频分轨和 GP 谱") {
                    ForEach(song.tracks.map(\.id) + song.scores.map(\.id), id: \.self) { key in
                        if let file = library.catalog.file(key) {
                            HStack {
                                LocalRow(file: file)
                                Button {
                                    var next = song
                                    if file.isScore { next.selectedScore = song.selectedScore == key ? nil : key }
                                    else { next.selectedTrack = song.selectedTrack == key ? nil : key }
                                    model.perform { try library.storeSong(next) }
                                } label: {
                                    Image(systemName: song.selectedScore == key || song.selectedTrack == key ? "checkmark.circle.fill" : "circle")
                                        .font(.title2)
                                }.buttonStyle(.borderless).accessibilityLabel("打开曲目时自动选择")
                            }.swipeActions {
                                Button("解除关联", role: .destructive) {
                                    var next = song
                                    next.detach(key)
                                    model.perform { try library.storeSong(next) }
                                }
                            }
                        }
                    }
                    Button("关联本机文件", systemImage: "plus") { attach = true }
                }
                Section {
                    LabeledContent("每小节拍数", value: "\(song.preset.beatsPerBar)")
                    LabeledContent("预备", value: "\(song.preset.grid.count) 拍")
                    LabeledContent("书签", value: "\(song.preset.bookmarks.count) 个")
                    Button("重命名") { naming = true }
                    Button("另存为") { duplicating = true }
                }
                Section {
                    if exporting { ProgressView("正在打包") }
                    else {
                        Button("生成曲目包", systemImage: "shippingbox") {
                            Task {
                                exporting = true
                                defer { exporting = false }
                                do {
                                    let data = try library.export(song)
                                    export = try await taskValue(Task.detached { try data.export() })
                                } catch { model.warn(error) }
                            }
                        }
                        if let export { ShareLink(item: export.url) { Label("存到文件或分享", systemImage: "square.and.arrow.up") } }
                    }
                } footer: {
                    Text("曲目包包含编排、书签、循环点和 \(song.tracks.count) 条音视频分轨。GP 谱请用文件传输单独发送。")
                }
                Button("删除曲目", role: .destructive) { remove = true }
            }
        }.navigationTitle("曲目详情")
        .onChange(of: song) { _, _ in export = nil }
        .namePrompt("重命名曲目", open: $naming, initial: song?.name ?? "") { newTitle in
            guard var next = song else { return }
            next.preset.name = newTitle
            model.perform { try library.storeSong(next) }
        }
        .namePrompt("另存为", open: $duplicating, initial: song?.name ?? "") { newTitle in
            guard var next = song else { return }
            next.id = identifier()
            next.preset.name = newTitle
            model.perform { try library.storeSong(next) }
        }
        .confirmationDialog("删除「\(song?.name ?? "")」？分轨和 GP 文件会保留。", isPresented: $remove, titleVisibility: .visible) {
            Button("删除曲目", role: .destructive) { model.perform { try library.removeSong(id); dismiss() } }
        }
        .sheet(isPresented: $attach) {
            Modal(title: "关联本机文件") {
                List(library.catalog.files) { file in
                    Button {
                        guard var next = song else { return }
                        if file.isScore { next.choose(ScoreChoice(id: file.id, alignment: file.alignment)) }
                        else { next.choose(file.track ?? TrackChoice(id: file.id)) }
                        model.perform { try library.storeSong(next); attach = false }
                    } label: { LocalRow(file: file) }
                    .disabled(song?.tracks.contains(where: { $0.id == file.id }) == true || song?.scores.contains(where: { $0.id == file.id }) == true)
                }
            }
        }
    }
}

struct FileDetail: View {
    let id: String
    @EnvironmentObject private var model: BandModel
    @EnvironmentObject private var library: Library
    @Environment(\.dismiss) private var dismiss
    @State private var naming = false
    @State private var remove = false
    @State private var preview = false
    @State private var shared: Stage?
    private var file: LocalFile? { library.catalog.file(id) }
    var body: some View {
        List {
            if let file {
                LocalRow(file: file)
                Button(file.isScore ? "全屏看谱" : "试听与预览", systemImage: "play.rectangle") { preview = true }
                Button("开始个人练习", systemImage: "play.fill") {
                    model.beginPractice()
                    Task { await model.pick(file) }
                }
                if let gp = file.gp {
                    Section("声部") {
                        ForEach(gp.tracks.indices, id: \.self) { i in
                            let track = gp.tracks[i]
                            LabeledContent(track.name, value: track.detail)
                        }
                    }
                }
                Section {
                    LabeledContent("占用空间", value: file.sizeText)
                    Button("重命名") { naming = true }
                    if let shared { ShareLink(item: shared.url) }
                    else {
                        Button("准备导出原文件", systemImage: "square.and.arrow.up") {
                            let source = library.disk.url(file)
                            Task {
                                do {
                                    let item = try Stage(name: file.name)
                                    try await taskValue(Task.detached { try FileManager.default.copyItem(at: source, to: item.url) })
                                    shared = item
                                } catch { model.warn(error) }
                            }
                        }
                    }
                }
                Button("删除本机文件", role: .destructive) { remove = true }
            }
        }
        .navigationTitle("文件详情")
        .namePrompt("重命名文件", open: $naming, initial: file?.title ?? "") { title in
            model.perform { try library.renameFile(id, title: title); shared = nil }
        }
        .confirmationDialog("删除「\(file?.name ?? "")」及其曲目关联？原始导入文件不受影响。", isPresented: $remove, titleVisibility: .visible) {
            Button("删除本机副本", role: .destructive) { if let file { model.perform { try library.removeFile(file); dismiss() } } }
        }
        .fullScreenCover(isPresented: $preview) { if let file { FilePreview(file: file) } }
    }
}

struct FilePreview: View {
    let file: LocalFile
    @EnvironmentObject private var library: Library
    @EnvironmentObject private var model: BandModel
    @Environment(\.dismiss) private var dismiss
    @State private var player: AVPlayer?
    @EnvironmentObject private var room: Room
    @State private var options = GpViewState()
    @State private var error: String?
    var body: some View {
        NavigationStack {
            Group {
                if let error { ContentUnavailableView(error, systemImage: "exclamationmark.triangle") }
                else if let gp = file.gp {
                    GpReaderView(url: library.disk.url(file), options: options, frame: GpFrame()) { event in
                        switch event {
                        case .zoom(let value): options.zoom = value
                        case .error(let message): error = message
                        default: break
                        }
                    }
                    .toolbar {
                        ToolbarItem(placement: .topBarLeading) {
                            Menu("声部") {
                                Picker("声部", selection: $options.track) {
                                    ForEach(gp.tracks.indices, id: \.self) { i in Text(gp.tracks[i].name).tag(i) }
                                }
                                Picker("排版", selection: $options.layout) {
                                    ForEach(GpLayout.allCases) { Text($0.label).tag($0) }
                                }
                            }
                        }
                    }
                } else { VideoPlayer(player: player) }
            }.navigationTitle(file.name).navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("关闭") { dismiss() } } }
        }
        .onAppear {
            options = file.display
            if !file.isScore {
                try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default)
                let video = AVPlayer(url: library.disk.url(file))
                player = video
                video.play()
            }
        }
        .onChange(of: room.plan.playing, initial: true) { _, playing in
            if playing { player?.pause(); dismiss() }
        }
        .onDisappear {
            player?.pause()
            player = nil
            if file.isScore { model.perform { try library.modify(file.id) { $0.display = options } } }
        }
    }
}
