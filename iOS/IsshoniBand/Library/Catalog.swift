import Foundation

struct TrackChoice: Codable, Identifiable, Equatable {
    var id: String
    var point: ScorePoint?
    var sourceCenti: Int?
    var follow = false
    var sourceBeatsPerBar: Int?
    var timingBase: BeatGrid? {
        guard let sourceCenti else { return nil }
        return BeatGrid(bpm: Int((Double(sourceCenti) / 100).rounded()),
                        beatsPerBar: sourceBeatsPerBar ?? point?.savedBeatsPerBar ?? 4, autoBpmCenti: sourceCenti)
    }
    func timing(_ grid: BeatGrid, initialOffset: Int = 0) -> TrackTiming {
        let base = point ?? ScorePoint(fileUs: -Micros(initialOffset.limited(-15000, 15000)) * 1000)
        return base.timing(grid, followCenti: follow ? sourceCenti : nil)
    }
    func review(_ grid: BeatGrid) -> Bool {
        if let point, point.correctionIssue(grid) != nil { return true }
        if let p = point?.resolved(grid), p.beat > grid.beatsPerBar { return true }
        if follow, let sourceCenti { return !(0.95...1.05).contains(grid.tempo * 100 / Double(sourceCenti)) }
        return false
    }
    func pack(_ file: LocalFile) -> PackedTrack {
        PackedTrack(name: file.name, bytes: file.bytes, point: point, sourceCenti: sourceCenti, follow: follow,
                    sha256: file.hash, sourceBeatsPerBar: sourceBeatsPerBar)
    }
    static func unpack(_ item: PackedTrack, id: String, meter: Int) -> Self {
        Self(id: id, point: item.point, sourceCenti: item.sourceCenti, follow: item.follow == true,
             sourceBeatsPerBar: item.sourceCenti == nil ? nil : item.sourceBeatsPerBar ?? meter)
    }
}

struct ScoreChoice: Codable, Identifiable, Equatable {
    var id: String
    var alignment: GpAlignment?
}

struct LocalFile: Codable, Identifiable, Equatable {
    var id = identifier()
    var name: String
    var suffix: String
    var bytes: Int64
    var hash: String
    var duration: Micros = 0
    var video = false
    var gp: GpScore?
    var display = GpViewState()
    var track: TrackChoice?
    var alignment: GpAlignment?
    var imported = Date()
    var isScore: Bool { gp != nil }
    var kind: String { isScore ? "GP" : (video ? "视频" : "音频") }
    var symbol: String { isScore ? "music.quarternote.3" : (video ? "film" : "waveform") }
    var title: String { (name as NSString).deletingPathExtension }
    var sourceGrid: BeatGrid? {
        guard let gp, let course = try? gp.course(), course.warning == nil else { return nil }
        return BeatGrid(bpm: Int(gp.bpm.rounded()), beatsPerBar: course.meter,
                        autoBpmCenti: Int((gp.bpm * 100).rounded()))
    }
    var sizeText: String { ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file) }
    var path: String { suffix.isEmpty ? id : id + "." + suffix }
    var valid: Bool {
        UUID(uuidString: id) != nil && name.safeName(235) && suffix.utf8.count <= 24 &&
        suffix.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber) } &&
        bytes > 0 && bytes <= 8_589_934_592 && hash.isDigest && display.valid &&
        (gp == nil ? (1...86_400_000_000).contains(duration) : (try? gp?.course()) != nil)
    }
}

struct Song: Codable, Identifiable, Equatable {
    var id = identifier()
    var preset: TrackPreset
    var tracks: [TrackChoice] = []
    var scores: [ScoreChoice] = []
    var selectedTrack: String?
    var selectedScore: String?
    var loopIDs: [String] = []
    var modified = Date()
    var name: String { preset.name }
    var count: Int { tracks.count + scores.count }

    mutating func choose(_ choice: TrackChoice?) {
        selectedTrack = choice?.id
        guard let choice else { return }
        if let i = tracks.firstIndex(where: { $0.id == choice.id }) { tracks[i] = choice }
        else { tracks.append(choice) }
    }
    mutating func choose(_ choice: ScoreChoice?) {
        selectedScore = choice?.id
        guard let choice else { return }
        if let i = scores.firstIndex(where: { $0.id == choice.id }) { scores[i] = choice }
        else { scores.append(choice) }
    }
    mutating func detach(_ fileID: String) {
        tracks.removeAll { $0.id == fileID }
        scores.removeAll { $0.id == fileID }
        if selectedTrack == fileID { selectedTrack = nil }
        if selectedScore == fileID { selectedScore = nil }
    }
    func pack(_ files: [LocalFile], ids: Set<String>? = nil, partsOnly: Bool = false) throws -> SongPackage {
        let selected = tracks.filter { ids?.contains($0.id) ?? true }
        let packed = try selected.map { entry in
            guard let file = files.first(where: { $0.id == entry.id }), !file.isScore else {
                throw BandError("分轨已移除，请重新选择。")
            }
            return entry.pack(file)
        }
        var info = preset
        if partsOnly {
            info.bookmarks = []
            info.name = "共享分轨"
        }
        return try SongPackage(song: info, tracks: packed,
                               chosen: selected.firstIndex { $0.id == selectedTrack },
                               loop: partsOnly ? [] : loopIDs).checked()
    }
}

struct Mail: Codable, Equatable, Identifiable {
    var id = identifier()
    var name: String
    var bytes: Int64
    var hash: String
    var sender: String
    var received = Date()
    var sizeText: String { ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file) }
    var valid: Bool {
        UUID(uuidString: id) != nil && name.safeName() && hash.isDigest && (0...18_253_611_008).contains(bytes)
    }
}

struct Catalog: Codable, Equatable {
    var files: [LocalFile] = []
    var songs: [Song] = []
    var mail: [Mail] = []
    var version = 1

    func checked() throws -> Self {
        let fileIDs = Set(files.map(\.id))
        guard version == 1, fileIDs.count == files.count, Set(songs.map(\.id)).count == songs.count,
              Set(mail.map(\.id)).count == mail.count, files.allSatisfy(\.valid), mail.allSatisfy(\.valid)
        else { throw BandError("曲库索引无效，已保留原文件。") }
        for song in songs {
            let tracks = Set(song.tracks.map(\.id)), scores = Set(song.scores.map(\.id))
            guard !song.name.trimmed.isEmpty, tracks.count == song.tracks.count, scores.count == song.scores.count,
                  tracks.isSubset(of: fileIDs), scores.isSubset(of: fileIDs),
                  song.selectedTrack.map(tracks.contains) ?? true, song.selectedScore.map(scores.contains) ?? true,
                  song.scores.allSatisfy({ s in files.contains { $0.id == s.id && $0.isScore } })
            else { throw BandError("曲目中有无效的分轨或乐谱。") }
            _ = try song.pack(files)
        }
        return self
    }
    func file(_ id: String?) -> LocalFile? { files.first { $0.id == id } }
    func song(_ id: String?) -> Song? { songs.first { $0.id == id } }

    func uniqueSong(_ name: String, except: String? = nil) -> String {
        let base = name.label(limit: 166, bytes: 215)
        return Self.available(base.isEmpty ? "未命名曲目" : base, taken: songs.filter { $0.id != except }.map(\.name))
    }
    func uniqueFile(_ name: String, except: String? = nil) -> String {
        let ext = Self.suffix(of: name)
        let base = (name as NSString).deletingPathExtension.label(limit: 150, bytes: 192)
        return Self.available(base.isEmpty ? "分轨" : base, taken: files.filter { $0.id != except }.map(\.name),
                              ending: ext.isEmpty ? "" : "." + ext)
    }
    static func suffix(of name: String) -> String {
        let ext = (name as NSString).pathExtension.lowercased()
        return ext.count <= 24 && ext.allSatisfy({ $0.isASCII && ($0.isNumber || $0.isLetter) }) ? ext : ""
    }
    private static func available(_ name: String, taken: [String], ending: String = "") -> String {
        let used = Set(taken.map { $0.lowercased() })
        var title = name + ending
        var n = 2
        while used.contains(title.lowercased()) { title = "\(name) (\(n))\(ending)"; n += 1 }
        return title
    }
    mutating func put(_ song: Song) {
        var copy = song
        copy.modified = Date()
        copy.preset.name = uniqueSong(song.name, except: song.id)
        let marks = Set(copy.preset.bookmarks.map(\.id))
        if !copy.loopIDs.allSatisfy(marks.contains) { copy.loopIDs = [] }
        songs.removeAll { $0.id == copy.id }
        songs.insert(copy, at: 0)
    }
    mutating func removeFile(_ id: String) {
        files.removeAll { $0.id == id }
        for i in songs.indices { songs[i].detach(id) }
    }
}
