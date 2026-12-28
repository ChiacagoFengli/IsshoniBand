import Foundation

struct BandError: LocalizedError, Equatable {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

extension String {
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
    private var containsUnsafeText: Bool {
        unicodeScalars.contains { scalar in
            CharacterSet.controlCharacters.contains(scalar) && scalar.value != 0x200d ||
                (0x202a...0x202e).contains(scalar.value) || (0x2066...0x2069).contains(scalar.value)
        }
    }
    func label(limit: Int = 180, bytes: Int = 235) -> String {
        var label = String(trimmed.prefix(limit).filter { !String($0).containsUnsafeText })
        while !label.isEmpty && (label.utf16.count > limit || label.utf8.count > bytes) { label.removeLast() }
        return label.trimmed
    }
    func safeName(_ bytes: Int = 255) -> Bool {
        !trimmed.isEmpty && self != "." && self != ".." && utf8.count <= bytes &&
            !contains("/") && !contains("\\") && !containsUnsafeText
    }
    var isDigest: Bool {
        utf8.count == 64 && utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
    }
    var isGP: Bool { ["gp", "gp3", "gp4", "gp5", "gpx"].contains((self as NSString).pathExtension.lowercased()) }
    var isSongZip: Bool { lowercased().hasSuffix(".isshoni.zip") }
}

struct PackedTrack: Codable, Equatable {
    var name: String
    var bytes: Int64
    var point: ScorePoint?
    var sourceCenti: Int?
    var follow: Bool?
    var sha256: String?
    var sourceBeatsPerBar: Int?

    var valid: Bool {
        name.safeName(235) && !name.lowercased().hasSuffix(".part") &&
        (1...8_589_934_592).contains(bytes) && (3000...32500).contains(sourceCenti ?? 12000) &&
        (sourceBeatsPerBar == nil || (sourceCenti != nil && (1...12).contains(sourceBeatsPerBar ?? 0))) &&
        sha256?.isDigest != false && point?.valid != false
    }
}

struct TrackPreset: Codable, Equatable {
    var name: String
    var anchorUs: Micros = 0
    var bpm = 120
    var beatsPerBar = 4
    var audioVolume = 100
    var countInBars = 0
    var bookmarks: [Mark] = []
    var autoBpmCenti: Int?
    var clickEnabled = true
    var countOnly = false
    var countInBeats: Int?

    var grid: BeatGrid {
        get {
            BeatGrid(bpm: bpm, beatsPerBar: beatsPerBar, anchorUs: anchorUs, active: clickEnabled,
                     countInBars: countInBars, autoBpmCenti: autoBpmCenti, countOnly: countOnly, countInBeats: countInBeats)
        }
        set {
            bpm = newValue.bpm
            beatsPerBar = newValue.beatsPerBar
            anchorUs = newValue.anchorUs
            clickEnabled = newValue.active
            countInBars = newValue.countInBars
            autoBpmCenti = newValue.autoBpmCenti
            countOnly = newValue.countOnly
            countInBeats = newValue.countInBeats
        }
    }
}

struct SongPackage: Codable, Equatable {
    var format = 1
    var song: TrackPreset
    var tracks: [PackedTrack]
    var chosen: Int?
    var loop: [String] = []
    var totalBytes: Int64 { tracks.reduce(0) { $0 + $1.bytes } }

    func checked() throws -> Self {
        guard format == 1 else { throw BandError("曲目包版本不兼容。") }
        let marks = RoomMarks(items: song.bookmarks)
        guard song.grid.valid, !song.name.trimmed.isEmpty, song.name.label(bytes: 1024) == song.name.trimmed,
              song.name.utf16.count <= 180, marks.valid, song.bookmarks.allSatisfy({ $0.id.utf16.count <= 120 }),
              loop.isEmpty || (loop.count == 2 && loop[0] != loop[1] && Set(loop).isSubset(of: Set(song.bookmarks.map(\.id)))),
              tracks.count <= 128, tracks.allSatisfy(\.valid), Set(tracks.map(\.name)).count == tracks.count,
              chosen.map(tracks.indices.contains) ?? true, totalBytes <= 17_179_869_184 else {
            throw BandError("曲目包中的速度、书签或分轨信息无效。")
        }
        return self
    }

    func selecting(_ indices: [Int]) throws -> Self {
        guard indices == Set(indices).sorted(), indices.allSatisfy(tracks.indices.contains) else {
            throw BandError("请重新选择要接收的分轨。")
        }
        var part = self
        part.tracks = indices.map { tracks[$0] }
        part.chosen = chosen.flatMap { indices.firstIndex(of: $0) }
        return try part.checked()
    }
}
