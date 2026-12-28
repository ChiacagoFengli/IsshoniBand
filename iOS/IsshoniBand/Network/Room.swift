import Foundation
#if canImport(Combine)
import Combine
#endif

@MainActor final class Room: ObservableObject {
    enum Role { case idle, solo, host, member }
    @Published private(set) var role: Role = .idle
    @Published private(set) var title = ""
    @Published private(set) var selfID = ""
    @Published private(set) var endpoint: Endpoint?
    @Published private(set) var connected = false
    @Published private(set) var joined = false
    @Published private(set) var ready = false
    @Published private(set) var status = ""
    @Published private(set) var latency: Micros = 0
    @Published private(set) var offset: Micros = 0
    @Published private(set) var members: [Member] = []
    @Published private(set) var listings: [ShareListing] = []
    @Published private(set) var plan = RoomPlan()
    @Published private(set) var book = RoomMarks()
    @Published private(set) var range: PracticeLoop?
    @Published private(set) var preservedEnd: Micros = 0
    @Published var notice: String?

    let discovery = Bonjour()
    var didChangeSong: (() -> Void)?
    var didUpdate: (() -> Void)?
    var didLoseDirectory: (() -> Void)?
    var didLeave: (() -> Void)?
    private(set) var localName = "乐手"
    private var local = LocalTrack()
    private var sessionID = identifier()
    private var server: Listener?
    private var pending: [String: BandPipe] = [:]
    private struct Peer {
        let pipe: BandPipe
        var member: Member
        var lead: Int
        var song = ""
    }
    private var clients: [String: Peer] = [:]
    private var upstream: BandPipe?
    private var clientTask: Task<Void, Never>?
    private var clock = ClockFilter()
    private var waitingForBook = true
    private var waitingForPlan = true
    private var pingSent: [Micros] = []
    var authority: Bool { role == .host || role == .solo }
    var canShare: Bool { connected && role != .solo && !plan.playing }
    var duration: Micros { max(preservedEnd, members.map(\.endUs).max() ?? 0) }
    var lead: Micros { RoomPlan.lead(max(local.leadMs, clients.values.map(\.lead).max() ?? 0)) }
    func hostTime(_ local: Micros = monotonicUs()) -> Micros { local - offset }
    func position() -> Micros { plan.moment(hostTime()).video }
    private func cleanName(_ value: String) -> String {
        let text = value.label(limit: 60)
        return text.isEmpty ? "乐手" : text
    }

    private func begin(_ newRole: Role, _ name: String) {
        leave()
        notice = nil
        localName = cleanName(name)
        role = newRole
        if authority {
            selfID = "host"
            ready = true
            book = RoomMarks(revision: 1, songId: identifier())
            replaceMembers()
        }
    }

    func practice(name: String) {
        begin(.solo, name)
        title = "个人练习"
        connected = true
        joined = true
    }

    func host(name: String, title: String, advertise: Bool = true) async throws {
        begin(.host, name)
        self.title = title.label().isEmpty ? "排练房" : title.label()
        let id = sessionID
        for port in 9090...9099 {
            guard id == sessionID else { throw CancellationError() }
            do {
                let listener = try await Listener.listen(port: port) { [weak self] pipe in
                    Task { @MainActor in await self?.accept(pipe, session: id) }
                } failed: { [weak self] in
                    Task { @MainActor in
                        guard let self, self.sessionID == id, self.server?.port == port else { return }
                        self.leave()
                        self.notice = "排练房连接中断，请重新建房。"
                    }
                }
                guard id == sessionID, !Task.isCancelled else { listener.stop(); throw CancellationError() }
                server = listener
                endpoint = Endpoint(advertise ? (LocalAddress.wifi() ?? "") : "127.0.0.1", port)
                connected = true
                joined = true
                if advertise { publishRoom() }
                return
            } catch {
                guard id == sessionID else { throw CancellationError() }
                if Task.isCancelled { leave(); throw CancellationError() }
                // A listener can time out in .waiting on a busy port. Try the next port.
                continue
            }
        }
        leave()
        throw BandError("建房失败，请允许本地网络访问，并检查 9090 到 9099 端口。")
    }
    private func publishRoom() {
        guard let server else { return }
        discovery.advertise(type: Wire.room, id: "isshoni-" + identifier(), label: title, owner: localName, port: server.port)
    }
    func rename(_ name: String) {
        guard role == .host, !name.label().isEmpty else { return }
        title = name.label()
        publishRoom()
        replaceMembers()
    }

    func join(_ address: Endpoint, name: String) {
        begin(.member, name)
        endpoint = address
        status = "正在连接"
        let id = sessionID
        clientTask = Task { [weak self] in
            while !Task.isCancelled, self?.sessionID == id {
                await self?.attach(address, session: id)
                guard self?.sessionID == id else { return }
                try? await Task.sleep(for: .milliseconds(1200))
            }
        }
    }

    func leave() {
        sessionID = identifier()
        server?.stop()
        server = nil
        discovery.stop()
        for pipe in pending.values { pipe.close() }
        pending.removeAll()
        for peer in clients.values {
            peer.pipe.post(Message(type: "room.ended", from: "host"), thenClose: true)
        }
        clients.removeAll()
        clientTask?.cancel()
        clientTask = nil
        upstream?.close()
        upstream = nil
        clearDirectory()
        if role != .idle { didLeave?() }
        clock = ClockFilter()
        local = LocalTrack()
        waitingForBook = true
        waitingForPlan = true
        connected = false
        joined = false
        ready = false
        title = ""
        selfID = ""
        status = ""
        offset = 0
        latency = 0
        endpoint = nil
        role = .idle
        members = []
        plan = RoomPlan()
        book = RoomMarks()
        range = nil
        preservedEnd = 0
    }
}

// MARK: Host

extension Room {
    private var snapshot: Message { Message(type: "bookmarks", from: "host", bookmarks: book) }
    private var transport: Message {
        Message(type: "plan", from: "host", plan: plan, endUs: duration, songId: book.songId)
    }
    private func broadcast(_ message: Message) {
        for peer in clients.values { peer.pipe.post(message) }
    }
    private func accept(_ pipe: BandPipe, session: String) async {
        guard sessionID == session, role == .host, Endpoint.local(pipe.ip), pending.count + clients.count < 64 else {
            pipe.close()
            return
        }
        let id = "c" + identifier()
        pending[id] = pipe
        defer {
            pending[id] = nil
            if clients.removeValue(forKey: id) != nil {
                listings.removeAll { $0.owner == id }
                replaceMembers()
            }
            pipe.close()
        }
        do {
            try await pipe.start()
            let (hello, _) = try await pipe.message()
            guard sessionID == session, hello.type == "join" else { return }
            guard hello.compatible else {
                let refusal = Message.hello("rejected", title, id: "请使用协议 12、版本 3.5.1 或更高的兼容版本。")
                try await pipe.send(Wire.line(refusal), seconds: 2)
                return
            }
            if range != nil { endLoop() }
            let member = Member(id: id, name: cleanName(hello.name ?? ""))
            let peer = Peer(pipe: pipe, member: member, lead: (hello.outputLeadMs ?? 0).limited(0, 4000))
            // No await between admission and the initial snapshot. Later broadcasts cannot overtake it.
            guard pipe.post(.hello("accepted", title, id: id, roomId: session)),
                  pipe.post(snapshot), pipe.post(transport) else { return }
            for item in listings { pipe.post(.offer(item, owner: item.owner, song: item.song, songId: book.songId)) }
            pending[id] = nil
            clients[id] = peer
            replaceMembers()
            while sessionID == session {
                let (msg, received) = try await pipe.message()
                guard sessionID == session else { return }
                switch msg.type {
                case "clockPing":
                    guard let sent = msg.t1 else { continue }
                    pipe.post(Message(type: "clockPong", from: "host", t1: sent, t2: received, t3: monotonicUs()))
                case "track": updatePeer(id, msg)
                case "song.offer": receiveListing(msg, peer: id)
                default: break
                }
            }
        } catch { /* EOF, idle timeout and invalid frames share the same removal path. */ }
    }

    private func updatePeer(_ id: String, _ msg: Message) {
        guard var client = clients[id] else { return }
        clients[id]?.lead = (msg.outputLeadMs ?? 0).limited(0, 4000)
        guard (msg.songId ?? "") == book.songId else { return }
        let member = Member(id: id, name: client.member.name, trackName: (msg.trackName ?? "").label(limit: 255, bytes: 768),
                            ready: msg.ready ?? false, endUs: (msg.endUs ?? 0).limited(0, 2_500_000_000_000),
                            located: msg.located ?? false, review: msg.review ?? false)
        guard client.member != member || client.song != book.songId else { return }
        client.member = member
        client.lead = (msg.outputLeadMs ?? 0).limited(0, 4000)
        client.song = book.songId
        clients[id] = client
        replaceMembers()
    }
    private func replaceMembers() {
        guard authority else { return }
        if plan.playing { preservedEnd = duration }
        var all = [Member(id: "host", name: localName, trackName: local.name, ready: true, endUs: local.endUs,
                          located: local.located, review: local.review)]
        for key in clients.keys.sorted() {
            guard let peer = clients[key] else { continue }
            let entry = peer.member
            all.append(peer.song == book.songId ? entry : Member(id: key, name: entry.name, ready: entry.ready))
        }
        members = all
        broadcast(Message(type: "members", from: "host", name: title, members: members,
                          endUs: duration, songId: book.songId, features: []))
    }

    func report(_ info: LocalTrack) {
        guard local != info else { return }
        local = info
        if authority { replaceMembers() } else { sendTrack() }
    }
    private func sendTrack() {
        guard connected, !waitingForBook else { return }
        upstream?.post(local.report(book.songId, ready: ready))
    }

    #if DEBUG
    func interruptLinkForTesting() { upstream?.close() }
    #endif
}

// MARK: Member

extension Room {
    private func attach(_ address: Endpoint, session: String) async {
        let link = BandPipe(address)
        upstream = link
        var timer: Task<Void, Never>?
        defer {
            timer?.cancel()
            link.close()
            if upstream === link {
                upstream = nil
                connected = false
                clearDirectory()
                // Preserve the last good offset and plan through a brief Wi-Fi outage.
                status = joined ? "已断线，正在重连" : "暂时连不上，正在重试"
            }
        }
        do {
            try await link.start()
            try await link.send(Wire.line(Message.hello("join", localName, lead: local.leadMs)), seconds: 4)
            let (answer, _) = try await link.message(seconds: 5)
            guard sessionID == session else { return }
            guard answer.compatible, answer.type == "accepted", let id = answer.reason, !id.isEmpty,
                  let roomId = answer.roomId, !roomId.isEmpty else {
                // Keep playing across a short transport outage, but do not reconnect
                // endlessly to a peer that explicitly declined this session.
                if !joined || answer.type == "rejected" || !answer.compatible {
                    leave()
                    notice = "对方拒绝加入或版本不兼容。请确认双方使用协议 12，版本至少为 3.5.1。"
                }
                return
            }
            let different = !clock.roomID.isEmpty && clock.roomID != roomId
            clock.connect(roomId)
            if different {
                // Reused IP/port does not imply the same room or clock.
                plan = RoomPlan()
                book = RoomMarks()
                members = []
                preservedEnd = 0
                local = LocalTrack(leadMs: local.leadMs)
                didChangeSong?()
            }
            selfID = id
            title = (answer.name ?? "").label()
            connected = true
            joined = true
            waitingForBook = true
            waitingForPlan = true
            pingSent.removeAll()
            applyClock()
            timer = Task { @MainActor [weak self] in
                var count = 0
                while !Task.isCancelled, self?.upstream === link {
                    let t1 = monotonicUs()
                    self?.recordPing(t1)
                    guard link.post(Message(type: "clockPing", from: "client", t1: t1)) else { return }
                    count += 1
                    try? await Task.sleep(for: .milliseconds(count < 10 ? 60 : 500))
                }
            }
            while sessionID == session {
                let (message, time) = try await link.message(seconds: 5)
                guard upstream === link else { return }
                receive(message, time: time)
            }
        } catch { /* The reconnect loop retries while this session is current. */ }
    }
    private func recordPing(_ time: Micros) {
        pingSent.append(time)
        if pingSent.count > 24 { pingSent.removeFirst() }
    }
    private func applyClock() {
        let changed = ready != clock.ready
        if offset != clock.offset { offset = clock.offset }
        if latency != clock.latency { latency = clock.latency }
        if changed { ready = clock.ready; sendTrack() }
        let next = ready ? "已同步" : "对时中"
        if status != next { status = next }
        didUpdate?()
    }
    private func receive(_ msg: Message, time: Micros) {
        switch msg.type {
        case "room.ended":
            leave()
            notice = "主机已结束排练。"
        case "clockPong":
            guard let t1 = msg.t1, let t2 = msg.t2, let t3 = msg.t3,
                  let index = pingSent.firstIndex(of: t1) else { return }
            pingSent.remove(at: index)
            clock.measure(t1, t2, t3, time)
            applyClock()
        case "bookmarks":
            guard let next = msg.bookmarks, next.valid, waitingForBook || next.revision > book.revision else { return }
            let changed = !book.songId.isEmpty && !next.songId.isEmpty && next.songId != book.songId
            if changed {
                clearDirectory()
                preservedEnd = 0
                members = members.map { Member(id: $0.id, name: $0.name, ready: $0.ready) }
                local = LocalTrack(leadMs: local.leadMs)
                waitingForPlan = true
            }
            let shouldReport = changed || waitingForBook
            book = next
            waitingForBook = false
            if changed { didChangeSong?() }
            if shouldReport { sendTrack() }
        case "members":
            guard (msg.songId ?? "") == book.songId, let next = msg.members, next.count <= 128,
                  Set(next.map(\.id)).count == next.count,
                  next.allSatisfy({ (0...2_500_000_000_000).contains($0.endUs) }) else { return }
            if let name = msg.name?.label(), !name.isEmpty { title = name }
            if plan.playing { preservedEnd = max(duration, (msg.endUs ?? 0).limited(0, 2_500_000_000_000)) }
            members = next
            listings.removeAll { item in !next.contains { $0.id == item.owner } }
        case "plan":
            guard !waitingForBook, (msg.songId ?? "") == book.songId, let next = msg.plan,
                  next.valid, waitingForPlan || next.epoch >= plan.epoch else { return }
            waitingForPlan = false
            plan = next
            range = next.loop
            preservedEnd = next.playing ? max(duration, (msg.endUs ?? 0).limited(0, 2_500_000_000_000)) : 0
            didUpdate?()
        case "song.offer": receiveListing(msg, peer: nil)
        default: break
        }
    }
}

// MARK: Directory

extension Room {
    private func clearDirectory() {
        listings = []
        didLoseDirectory?()
    }
    private func replace(_ item: ShareListing?, owner: String, song: Bool) {
        listings.removeAll { $0.owner == owner && $0.song == song }
        if let item { listings.append(item) }
    }
    private func receiveListing(_ msg: Message, peer: String?) {
        guard msg.compatible, book.songId == msg.songId, let owner = peer ?? msg.from,
              msg.reason == "song" || msg.reason == "parts" else { return }
        let song = msg.reason == "song"
        guard !song || owner == "host" else { return }
        var offer = msg.share
        if let id = peer {
            guard let client = clients[id] else { return }
            offer?.address = client.pipe.ip
            offer?.owner = id
            offer?.author = client.member.name
        }
        if let offer {
            guard offer.owner == owner, offer.song == song, offer.valid else { return }
        }
        replace(offer, owner: owner, song: song)
        if peer != nil { broadcast(.offer(offer, owner: owner, song: song, songId: book.songId)) }
    }
    func announce(_ item: ShareListing?, song: Bool) {
        guard connected, role != .solo, !song || authority else { return }
        replace(item, owner: selfID, song: song)
        let msg = Message.offer(item, owner: selfID, song: song, songId: book.songId)
        if role == .host { broadcast(msg) } else { upstream?.post(msg) }
    }
    func source(for listing: ShareListing) -> Endpoint? {
        guard listing.owner != selfID, listings.contains(listing), listing.valid else { return nil }
        return Endpoint(listing.owner == "host" ? (endpoint?.host ?? "") : listing.address, listing.port)
    }
}

// MARK: Transport, editing and personal loops

extension Room {
    private func publish(_ next: RoomPlan) {
        guard authority, next.valid else { return }
        preservedEnd = next.playing ? duration : 0
        plan = next
        broadcast(transport)
        didUpdate?()
    }
    private func playbackPlan(from position: Micros, at host: Micros) -> RoomPlan {
        let atEnd = duration > 0 && position >= duration && range == nil
        return plan.started(at: host, point: atEnd ? 0 : position, range: range)
    }
    func nextEntry(_ position: Micros) -> Micros {
        playbackPlan(from: bounded(position), at: 0).targetUs
    }
    func play() {
        guard authority, !plan.playing else { return }
        publish(playbackPlan(from: plan.positionUs, at: hostTime() + lead))
    }
    func pause() {
        guard authority, plan.playing else { return }
        publish(plan.paused(at: hostTime()))
    }
    func rewind() {
        guard authority else { return }
        if let range { publish(plan.seek(range.startUs)) }
        else { publish(RoomPlan(epoch: plan.epoch + 1, grid: plan.grid)) }
    }
    private func bounded(_ us: Micros) -> Micros {
        if let range { return us.limited(range.startUs, range.endUs - 1) }
        return us.limited(0, duration > 0 ? duration : 86_400_000_000)
    }
    func seek(_ point: Micros) {
        guard authority, !plan.playing else { return }
        publish(plan.seek(bounded(point)))
    }
    func jump(_ point: Micros) {
        guard authority else { return }
        if !plan.playing { seek(point); return }
        if duration > 0 && point >= duration { notice = "这一步会到曲尾，已保持播放。"; return }
        publish(plan.started(at: hostTime() + lead, point: bounded(point), range: range, direct: true))
    }
    func step(_ beats: Int) {
        jump(plan.grid.move(position(), by: beats, playing: plan.playing))
    }
    func updateGrid(_ grid: BeatGrid) {
        guard authority, !plan.playing, grid.valid, plan.grid != grid else { return }
        var next = plan
        next.epoch += 1
        next.grid = grid
        next.loop = nil
        var marks = book.items
        for i in marks.indices { marks[i].remap(from: plan.grid, to: grid) }
        guard RoomMarks(items: marks).valid else { notice = "部分书签超出可用范围。"; return }
        book.items = marks
        book.revision += 1
        broadcast(snapshot)
        publish(next)
        refreshRange()
    }
    var canLoop: Bool { authority && members.count == 1 }
    func setLoop(_ a: String, _ b: String) {
        guard canLoop, !plan.playing else { return }
        guard let start = book.items.first(where: { $0.id == a }), let end = book.items.first(where: { $0.id == b }),
              let next = PracticeLoop.between(start, end, plan.grid, duration: duration) else {
            notice = "请让 B 点在 A 点之后，且不超过曲尾。"
            return
        }
        range = next
        seek(next.startUs)
    }
    func endLoop() {
        guard authority else { return }
        range = nil
        if plan.loop != nil { publish(plan.withoutLoop(at: hostTime())) }
    }
    private func refreshRange() {
        guard let current = range else { return }
        if let a = book.items.first(where: { $0.id == current.a }), let b = book.items.first(where: { $0.id == current.b }),
           let next = PracticeLoop.between(a, b, plan.grid, duration: duration) {
            range = next
            if !plan.playing && bounded(position()) != position() { seek(next.startUs) }
        } else { endLoop() }
    }
    func load(_ preset: TrackPreset) {
        guard authority, !plan.playing, preset.grid.valid, RoomMarks(items: preset.bookmarks).valid else { return }
        clearDirectory()
        range = nil
        local = LocalTrack(leadMs: local.leadMs)
        book = RoomMarks(revision: book.revision + 1, presetName: preset.name, items: preset.bookmarks, songId: identifier())
        broadcast(snapshot)
        replaceMembers()
        publish(RoomPlan(epoch: plan.epoch + 1, grid: role == .solo ? preset.grid.practice : preset.grid))
    }
    func edit(_ items: [Mark], name: String? = nil) {
        guard authority, RoomMarks(items: items).valid else { return }
        if let range, plan.playing {
            let endpoints = [range.a, range.b]
            if items.filter({ endpoints.contains($0.id) }) != book.items.filter({ endpoints.contains($0.id) }) {
                notice = "请先结束循环，再修改端点。"
                return
            }
        }
        if let name { book.presetName = name.label() }
        book.revision += 1
        book.items = items.sorted { $0.exact(plan.grid) < $1.exact(plan.grid) }
        broadcast(snapshot)
        refreshRange()
    }
    func preset(named name: String) -> TrackPreset {
        var preset = TrackPreset(name: name)
        preset.grid = plan.grid
        preset.bookmarks = book.items
        return preset
    }
}
