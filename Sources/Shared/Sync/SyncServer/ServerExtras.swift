import Foundation
import Observation

/// Live TV recorded by the sync server (server/PROTOCOL.md §11).
struct ServerRecording: Decodable, Identifiable, Equatable {
    var id: String
    var channel: String
    var title: String
    var startAt: Int64
    var stopAt: Int64
    /// scheduled, recording, done, partial, failed
    var status: String
    var error: String
    var bytes: Int64
    var path: String

    var start: Date { Date(timeIntervalSince1970: Double(startAt) / 1000) }
    var end: Date { Date(timeIntervalSince1970: Double(stopAt) / 1000) }
    var isPending: Bool { status == "scheduled" || status == "recording" }
}

/// A series the sync server records (§11).
struct RecordRule: Decodable, Identifiable, Equatable {
    var id: String
    var channel: String
    var title: String
    var error: String
    var planned: Int
}

/// A watchlist several users add to (§13).
struct SharedList: Decodable, Identifiable, Equatable {
    struct Entry: Decodable, Equatable {
        var key: String
        var item: PartyItem
    }
    var id: String
    var name: String
    var members: [String]
    var items: [Entry]

    func contains(_ ref: PartyItem) -> Bool { items.contains { $0.item.matches(ref) } }
}

struct TitleRequest: Decodable, Identifiable, Equatable {
    var id: String
    var item: PartyItem
    var status: String
    var answer: String

    var isDeclined: Bool { status == "declined" }
    var statusText: String {
        let text = switch status {
        case "approved": "Approved"
        case "added": "Ready to watch"
        case "declined": "Declined"
        default: "Waiting for the admin"
        }
        return answer.isEmpty ? text : "\(text): \(answer)"
    }
}

/// Recordings, shared lists and requests on the sync server.
@MainActor
@Observable
final class ServerExtras {
    static let shared = ServerExtras()
    private(set) var lists: [SharedList] = []
    private(set) var requests: [TitleRequest] = []
    /// Goes up when a recording on the server starts, ends, is planned or deleted.
    private(set) var recordingsRevision = 0
    @ObservationIgnored private var loadedAt: Date?
    private init() {}

    private struct Recordings: Decodable { var recordings: [ServerRecording] }
    private struct Lists: Decodable { var lists: [SharedList] }
    private struct Requests: Decodable { var requests: [TitleRequest] }
    private struct Rules: Decodable { var rules: [RecordRule] }
    private struct NewRule: Encodable {
        var serverId: String
        var channelId: Int
        var channel: String
        var title: String
    }
    private struct NewRecording: Encodable {
        var serverId: String
        var channelId: Int
        var channel: String
        var title: String
        var startAt: Int64
        var stopAt: Int64
        var pad = true
    }
    private struct ListChange: Encodable {
        var item: PartyItem
        var remove: Bool
    }
    private struct NewRequest: Encodable { var item: PartyItem }

    private static func decode<T: Decodable>(_ type: T.Type, _ data: Data) throws -> T {
        do { return try JSONDecoder().decode(type, from: data) } catch { throw SyncServerError.decoding }
    }

    // MARK: Recordings

    func recordings() async throws -> [ServerRecording] {
        try Self.decode(Recordings.self, await ServerSync.shared.extraRequest("GET", "api/recordings")).recordings
    }

    func record(serverID: UUID, channel: XCChannel, programme: XCEPGListing) async throws {
        let body = NewRecording(serverId: serverID.uuidString.lowercased(), channelId: LiveMix.real(channel.id), channel: channel.name, title: programme.title,
                                startAt: Int64(programme.start.timeIntervalSince1970 * 1000), stopAt: Int64(programme.end.timeIntervalSince1970 * 1000))
        _ = try await ServerSync.shared.extraRequest("POST", "api/recordings", body: JSONEncoder().encode(body))
    }

    /// Every airing of this title on the channel from now on.
    func recordSeries(serverID: UUID, channel: XCChannel, title: String) async throws -> RecordRule {
        let body = NewRule(serverId: serverID.uuidString.lowercased(), channelId: LiveMix.real(channel.id), channel: channel.name, title: title)
        return try Self.decode(RecordRule.self, await ServerSync.shared.extraRequest("POST", "api/record/rules", body: JSONEncoder().encode(body)))
    }

    func rules() async throws -> [RecordRule] {
        try Self.decode(Rules.self, await ServerSync.shared.extraRequest("GET", "api/record/rules")).rules
    }

    func delete(_ r: RecordRule) async throws {
        _ = try await ServerSync.shared.extraRequest("DELETE", "api/record/rules/\(r.id)")
    }

    func stop(_ r: ServerRecording) async throws {
        _ = try await ServerSync.shared.extraRequest("POST", "api/recordings/\(r.id)/stop", body: Data("{}".utf8))
    }

    func delete(_ r: ServerRecording) async throws {
        _ = try await ServerSync.shared.extraRequest("DELETE", "api/recordings/\(r.id)")
    }

    /// The address plays without signing in; it holds its own secret.
    func url(_ r: ServerRecording) -> URL? {
        guard !r.path.isEmpty else { return nil }
        var base = ServerSync.shared.serverURL
        while base.hasSuffix("/") { base.removeLast() }
        return URL(string: base + r.path)
    }

    func recordingsChanged() { recordingsRevision += 1 }

    // MARK: Shared lists, requests

    /// Loads both, at most once a minute unless forced. Quiet when the server is old or away.
    func refresh(force: Bool = false) async {
        guard ServerSync.shared.isSignedIn else { return clear() }
        if !force, let loadedAt, Date().timeIntervalSince(loadedAt) < 60 { return }
        loadedAt = Date()
        await reloadLists()
        await reloadRequests()
    }

    func reloadLists() async {
        guard let data = try? await ServerSync.shared.extraRequest("GET", "api/lists"),
              let new = try? Self.decode(Lists.self, data).lists, ServerSync.shared.isSignedIn else { return }
        lists = new
    }

    func reloadRequests() async {
        guard let data = try? await ServerSync.shared.extraRequest("GET", "api/requests", query: [URLQueryItem(name: "mine", value: "1")]),
              let new = try? Self.decode(Requests.self, data).requests, ServerSync.shared.isSignedIn else { return }
        requests = new
    }

    func clear() {
        lists = []
        requests = []
        loadedAt = nil
    }

    /// The title by its public ids, so others find it in their own sources.
    func reference(_ item: MediaItem) async throws -> PartyItem {
        var imdb = item.imdbID.flatMap { $0.hasPrefix("tt") ? $0 : nil }
        var tmdb = item.tmdbID.flatMap { $0 > 0 ? $0 : nil }
        if imdb == nil {
            let found = await MetadataService.shared.details(for: item).item
            imdb = found.imdbID.flatMap { $0.hasPrefix("tt") ? $0 : nil }
            tmdb = tmdb ?? found.tmdbID.flatMap { $0 > 0 ? $0 : nil }
        }
        guard imdb != nil || tmdb != nil else {
            throw SyncServerError.transport("This title has no IMDb or TMDB match, so others couldn't find it")
        }
        return PartyItem(type: item.type == .series ? "series" : "movie", title: item.title.isEmpty ? "Untitled" : item.title, year: item.year,
                         imdbId: imdb, tmdbId: tmdb)
    }

    func setListed(_ list: SharedList, _ ref: PartyItem, _ listed: Bool) async throws {
        let body = try JSONEncoder().encode(ListChange(item: ref, remove: !listed))
        let updated = try Self.decode(SharedList.self, await ServerSync.shared.extraRequest("POST", "api/lists/\(list.id)/items", body: body))
        lists = lists.map { $0.id == updated.id ? updated : $0 }
    }

    func request(_ ref: PartyItem) async throws {
        let body = try JSONEncoder().encode(NewRequest(item: ref))
        let r = try Self.decode(TitleRequest.self, await ServerSync.shared.extraRequest("POST", "api/requests", body: body))
        requests = [r] + requests.filter { $0.id != r.id }
    }
}

/// Reports what plays to the sync server about once a minute and answers whether this profile may go on
/// (§12). Without a connection the last answer of today keeps counting down.
@MainActor
final class WatchTime {
    static let shared = WatchTime()

    struct Playing: Equatable {
        var kind: String
        var key: String
        var title: String
        var detail = ""
    }

    private struct Answer: Codable {
        var allowed: Bool
        var message: String?
        /// Seconds left today when it was given.
        var remaining: Int64?
        /// End of the allowed hours, ms.
        var until: Int64?
        var day: String
    }

    private struct Report: Encodable {
        var profile: String
        var seconds: Int
        var zone: String
        var kind: String
        var key: String
        var title: String
        var detail: String
    }

    private static let usedUp = "Today's watch time is used up."
    private static let file = "watchtime.json"

    /// By profile key.
    private var answers: [String: Answer]
    /// Watched since the last report that arrived.
    private var unsent: TimeInterval = 0
    private var unsentFor: (profile: String, playing: Playing)?
    private var lastTick: Date?
    private var askedAt: Date?
    private var asking = false

    private init() { answers = FileStore.load([String: Answer].self, Self.file) ?? [:] }

    /// Once a second while the player is open. Returns why playing must stop, or nil.
    func tick(_ playing: Playing, running: Bool) -> String? {
        guard ServerSync.shared.isSignedIn else { return nil }
        let profile = ServerSync.shared.profileKey(ProfileStore.shared.activeProfileID)
        let now = Date()
        if let u = unsentFor, u.profile != profile || u.playing.key != playing.key {
            flush()
            if u.profile != profile { askedAt = nil }
        }
        unsentFor = (profile, playing)
        if running, let lastTick { unsent += min(3, max(0, now.timeIntervalSince(lastTick))) }
        lastTick = now
        let reason = blocked(profile)
        if !asking {
            let since = askedAt.map { abs(now.timeIntervalSince($0)) }
            if since == nil || (since! >= 60 && (unsent >= 55 || reason != nil)) { send(profile, playing) }
        }
        return reason
    }

    /// The player closed: what is left goes out now, and the next player asks first.
    func close() {
        flush()
        lastTick = nil
        askedAt = nil
    }

    /// The limits changed: ask at the next tick, if something plays.
    func askAgain() { askedAt = nil }

    func reset() {
        answers = [:]
        unsent = 0
        unsentFor = nil
        askedAt = nil
        FileStore.remove(Self.file)
    }

    private func flush() {
        guard let u = unsentFor, unsent >= 5, !asking else { return }
        send(u.profile, u.playing)
    }

    private func blocked(_ profile: String) -> String? {
        guard let a = answers[profile], a.day == Self.today() else { return nil }
        if !a.allowed { return a.message ?? Self.usedUp }
        if let left = a.remaining, unsent >= Double(left) { return Self.usedUp }
        if let until = a.until, until > 0, ServerSync.nowMs() >= until { return "Watching isn't allowed any more at this time." }
        return nil
    }

    /// Always the Gregorian day, as the server counts it.
    private static func today() -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .current
        let c = calendar.dateComponents([.year, .month, .day], from: Date())
        return String(format: "%04d-%02d-%02d", c.year ?? 0, c.month ?? 0, c.day ?? 0)
    }

    private func send(_ profile: String, _ p: Playing) {
        let seconds = Int(unsent)
        asking = true
        askedAt = Date()
        Task {
            defer { asking = false }
            do {
                let body = try JSONEncoder().encode(Report(profile: profile, seconds: seconds, zone: TimeZone.current.identifier,
                                                           kind: p.kind, key: p.key, title: p.title, detail: p.detail))
                let data = try await ServerSync.shared.extraRequest("POST", "api/playing", body: body)
                let answer = try JSONDecoder().decode(Answer.self, from: data)
                unsent = max(0, unsent - Double(seconds))
                guard ServerSync.shared.isSignedIn else { return }
                answers[profile] = answer
                FileStore.save(answers, Self.file, mirrorToDefaults: true)
            } catch {
                // Kept and sent with the next report.
            }
        }
    }
}
