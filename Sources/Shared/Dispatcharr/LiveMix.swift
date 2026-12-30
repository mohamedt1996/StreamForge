import Foundation
import Observation

/// "All sources": the channels and guides of the other servers and playlists, shown after the active
/// one's in Live TV and the guide. Films and series stay those of the active source.
///
/// Channel ids only mean something on their own server, so the others' carry a tag of theirs above
/// bit 40. The tag comes from the server's id: favorites and recents stay valid across launches.
@MainActor
@Observable
final class LiveMix {
    static let shared = LiveMix()

    struct Lineup: Codable, Sendable {
        var categories: [XCCategory]
        var channels: [XCChannel]
    }

    private static let key = "live.allSources"
    private static let staleAfter: TimeInterval = 15 * 60

    private var chosen = UserDefaults.standard.bool(forKey: LiveMix.key)
    @ObservationIgnored private var lineups: [UUID: Lineup] = [:]
    @ObservationIgnored private var loadedAt: [UUID: Date] = [:]
    @ObservationIgnored private var job: Task<Void, Never>?
    @ObservationIgnored private var running = false

    private init() {}

    /// Needs something to put together.
    var on: Bool { chosen && DispatcharrStore.shared.servers.count > 1 }

    func choose(_ all: Bool) {
        guard chosen != all else { return }
        chosen = all
        UserDefaults.standard.set(all, forKey: Self.key)
        if all {
            refresh()
        } else {
            job?.cancel()
            running = false
            lineups = [:]
            loadedAt = [:]
            GuideStore.shared.dropOthers()
            DispatcharrStore.shared.publishLive()
        }
    }

    // MARK: Ids

    nonisolated private static let shift = 40
    nonisolated private static let mask = (1 << 40) - 1

    /// What tells the servers apart: 1 to 4,194,303.
    nonisolated static func number(_ server: UUID) -> Int {
        var hash: UInt32 = 2_166_136_261
        for byte in server.uuidString.lowercased().utf8 { hash = (hash ^ UInt32(byte)) &* 16_777_619 }
        return max(1, Int((hash ^ (hash >> 22)) & 0x3F_FFFF))
    }

    nonisolated static func number(ofChannel id: Int) -> Int { id >> shift }
    nonisolated private static func tag(_ server: UUID) -> Int { number(server) << shift }

    nonisolated static func id(_ server: UUID, _ channel: Int) -> Int { tag(server) | (channel & mask) }
    nonisolated static func real(_ id: Int) -> Int { id & mask }
    nonisolated static func isOther(_ id: Int) -> Bool { id >> shift != 0 }

    /// The server a channel is on; nil when it is gone.
    static func server(_ id: Int) -> DispatcharrServer? {
        let store = DispatcharrStore.shared
        guard isOther(id) else { return store.activeServer }
        return store.servers.first { number($0.id) == number(ofChannel: id) }
    }

    /// The others' lineups in the order of the sources, without the active one, ready to show.
    func shown() -> [Lineup] {
        guard on else { return [] }
        let active = DispatcharrStore.shared.activeServer?.id
        return DispatcharrStore.shared.servers.compactMap { server in
            guard server.id != active, let l = lineups[server.id] else { return nil }
            return Self.tagged(server, l)
        }
    }

    private static func tagged(_ server: DispatcharrServer, _ l: Lineup) -> Lineup {
        let prefix = "s\(number(server.id)):"
        let kids = ProfileStore.shared.isKidsMode
        let hideAdult = AppSettings.shared.values.hideAdult || kids
        let names = Dictionary(l.categories.map { ($0.id, $0.name) }, uniquingKeysWith: { a, _ in a })
        let base = tag(server.id)
        var seen = Set<Int>()
        var channels: [XCChannel] = []
        for ch in l.channels where ch.id >= 0 && ch.id <= mask && seen.insert(ch.id).inserted {
            if hideAdult && ch.isAdult { continue }
            let name = names[ch.categoryID]
            if kids, !KidsFilter.isKidsCategory(name ?? ""), !KidsFilter.isKidsCategory(ch.name) { continue }
            var c = ch
            c.id = base | ch.id
            c.categoryID = prefix + (name == nil ? "__other" : ch.categoryID)
            channels.append(c)
        }
        channels.sort { ($0.number ?? Int.max, $0.name) < ($1.number ?? Int.max, $1.name) }
        let used = Set(channels.map(\.categoryID))
        var categories = l.categories.filter { $0.id != "__other" && used.contains(prefix + $0.id) }
            .map { XCCategory(id: prefix + $0.id, name: "\(server.name) · \(TitleCleaner.splitCategory($0.name).name)") }
        if used.contains(prefix + "__other") { categories.append(XCCategory(id: prefix + "__other", name: server.name)) }
        return Lineup(categories: categories, channels: channels)
    }

    // MARK: Loading

    private static func cacheName(_ id: UUID) -> String { "live-lineup-\(id.uuidString).json" }

    /// Loads the others one after the other, so a weak device isn't flooded.
    func refresh(force: Bool = false, only: UUID? = nil) {
        guard on else { return }
        if running, !force, only == nil { return }
        let before = job
        running = true
        job = Task {
            await before?.value
            if !Task.isCancelled { await self.load(force: force, only: only) }
            if !Task.isCancelled { self.running = false }
        }
    }

    private func load(force: Bool, only: UUID?) async {
        let store = DispatcharrStore.shared
        let active = store.activeServer?.id
        let servers = store.servers.filter { $0.id != active && (only == nil || $0.id == only) }
        for server in servers where lineups[server.id] == nil {
            let name = Self.cacheName(server.id)
            let cached = await Task.detached(priority: .userInitiated) { FileStore.load(Lineup.self, name) }.value
            if let cached { publish(server.id, cached) }
            await GuideStore.shared.loadOther(server, cacheOnly: true)
            if Task.isCancelled { return }
        }
        for server in servers {
            let fresh = loadedAt[server.id].map { Date().timeIntervalSince($0) < Self.staleAfter } ?? false
            if !fresh || force || only != nil {
                let client = store.client(for: server)
                do {
                    async let categories = client.liveCategories()
                    async let channels = client.liveChannels()
                    let lineup = try await Lineup(categories: categories, channels: channels)
                    if Task.isCancelled { return }
                    loadedAt[server.id] = Date()
                    publish(server.id, lineup)
                    let name = Self.cacheName(server.id)
                    Task.detached(priority: .utility) { FileStore.save(lineup, name) }
                } catch {
                    // Away: what was loaded before stays.
                }
            }
            if Task.isCancelled { return }
            await GuideStore.shared.loadOther(server)
        }
    }

    private func publish(_ id: UUID, _ l: Lineup) {
        guard on, DispatcharrStore.shared.servers.contains(where: { $0.id == id }) else { return }
        lineups[id] = l
        DispatcharrStore.shared.publishLive()
    }

    func forget(_ id: UUID) {
        lineups[id] = nil
        loadedAt[id] = nil
        FileStore.remove(Self.cacheName(id))
    }
}
