import Foundation

/// When to look for the next episode, how much of it to load, and which of its sources to play.
enum AheadRules {
    /// Early enough for a slow addon, late enough that its links still work when they are needed.
    static func isDue(position: Double, duration: Double, creditsStart: Double?) -> Bool {
        guard duration > 0 else { return false }
        return duration - position < 180 || creditsStart.map { position > $0 - 60 } == true
    }

    /// How long what was found may be used. Addons' links can expire.
    static let keepsFor: TimeInterval = 600

    /// The most to load of an episode that may not be watched. `costly`: mobile data or a hotspot. `saving`: Low Data Mode.
    static func megabytes(cache: Int, costly: Bool, saving: Bool) -> Int {
        saving ? 0 : min(cache, costly ? 10 : 64)
    }

    /// Like the one playing: the same addon and quality group (Stremio "bingeGroup"), or the same provider and resolution.
    static func alike(_ sorted: [PlaybackSource], _ current: PlaybackSource) -> PlaybackSource? {
        sorted.first { $0.bingeGroup != nil && $0.bingeGroup == current.bingeGroup }
            ?? sorted.first { $0.provider == current.provider && $0.resolution == current.resolution }
    }

    static func pick(_ sorted: [PlaybackSource], after current: PlaybackSource) -> PlaybackSource? {
        alike(sorted, current) ?? sorted.first
    }

    /// Torrents share the viewer's IP address with peers: never one ahead of time, unless a torrent is playing already.
    static func mayLoad(_ next: PlaybackSource, after current: PlaybackSource) -> Bool {
        switch next.kind {
        case .direct(let url, _): return !url.isFileURL
        case .torrent: return current.isTorrent
        default: return false
        }
    }
}

/// Gets the next episode ready while this one finishes. First its sources are found. Once the player has read this
/// episode to its end, and the connection is free, the start of the next one is loaded. Which source plays is still
/// decided when the episode is due, so whatever the viewer changed until then counts.
@MainActor
final class NextAhead {
    struct Moment {
        var item: MediaItem
        var next: EpisodeRef
        var source: PlaybackSource
        var position: Double
        var duration: Double
        var creditsStart: Double?
    }

    private var found: SourcesModel?
    private var foundAt = Date.distantPast
    private var looks = 0
    private var search: Task<Void, Never>?
    /// The torrent the engine was given, and the source it is for.
    private var torrent: (hash: String, source: String)?
    private var torrentTask: Task<Void, Never>?
    private var refused: Set<String> = []
    private var ticks = 0

    private func isFor(_ item: MediaItem, _ episode: EpisodeRef) -> Bool { found?.item.id == item.id && found?.episode == episode }

    /// Once a second while an episode plays that another one follows.
    func tick(_ now: Moment, _ player: MPVPlayer) {
        ticks += 1
        keepTorrent()
        guard AheadRules.isDue(position: now.position, duration: now.duration, creditsStart: now.creditsStart) else { return }
        let age = Date().timeIntervalSince(foundAt)
        if !isFor(now.item, now.next) || (search == nil && age > AheadRules.keepsFor) {
            clear(keeping: now.source)
            look(SourcesModel(item: now.item, episode: now.next))
        }
        guard search == nil, let found else { return }
        let sorted = found.sorted
        if looks == 1, age > 20, AheadRules.alike(sorted, now.source) == nil {
            // An addon may not have answered the first time.
            return look(SourcesModel(item: now.item, episode: now.next))
        }
        guard player.hasReadAll, DownloadManager.shared.offlineSource(now.item, episode: now.next) == nil,
              let pick = AheadRules.pick(sorted, after: now.source), AheadRules.mayLoad(pick, after: now.source) else { return }
        load(pick, player)
    }

    private func look(_ model: SourcesModel) {
        if looks == 0 { found = model }
        looks += 1
        search = Task { [weak self] in
            await model.load()
            guard let self, !Task.isCancelled else { return }
            if !model.sources.isEmpty { self.found = model }
            self.foundAt = Date()
            self.search = nil
        }
    }

    private func load(_ pick: PlaybackSource, _ player: MPVPlayer) {
        let network = NetworkStatus.shared
        switch pick.kind {
        case .direct(let url, let headers):
            let limit = AheadRules.megabytes(cache: player.options.cacheMB, costly: network.isExpensive, saving: network.isConstrained)
            if limit > 0 { player.loadAhead(HomeServer.live(url) ?? url, headers: headers, megabytes: limit) }
        case .torrent(let source):
            guard torrentTask == nil, torrent?.source != pick.id, !refused.contains(pick.id) else { return }
            torrent = (source.infoHash, pick.id)
            // The engine loads tens of megabytes at once: on mobile data it only finds the peers ahead of time.
            let loads = TorrentEngine.shared.mode == .remote || !(network.isExpensive || network.isConstrained)
            torrentTask = Task { [weak self] in
                let ready: Void? = try? await TorrentEngine.shared.prepare(source, loads: loads)
                guard let self, !Task.isCancelled else { return }
                if ready == nil { self.refused.insert(pick.id); self.torrent = nil }
                self.torrentTask = nil
            }
        default: break
        }
    }

    /// The engine forgets a torrent that nothing reads after half a minute, unless it is asked about.
    private func keepTorrent() {
        guard ticks % 10 == 0, torrentTask == nil, let hash = torrent?.hash else { return }
        torrentTask = Task { [weak self] in
            let status = try? await TorrentEngine.shared.status(hash)
            guard let self, !Task.isCancelled else { return }
            if status == nil { self.torrent = nil }
            self.torrentTask = nil
        }
    }

    /// The sources found for an episode, or nil when they still have to be looked for.
    func sources(_ item: MediaItem, _ episode: EpisodeRef) async -> SourcesModel? {
        guard isFor(item, episode) else { return nil }
        if looks == 1 { await search?.value }
        guard isFor(item, episode), let found, !found.sources.isEmpty, Date().timeIntervalSince(foundAt) < AheadRules.keepsFor else { return nil }
        return found
    }

    /// Something else plays now, or nothing. `source`: what goes on playing.
    func clear(keeping source: PlaybackSource) {
        search?.cancel(); search = nil
        torrentTask?.cancel(); torrentTask = nil
        found = nil
        foundAt = .distantPast
        looks = 0
        refused = []
        if let hash = torrent?.hash {
            var used: String?
            if case .torrent(let t) = source.kind { used = t.infoHash }
            if used?.lowercased() != hash.lowercased() { Task { await TorrentEngine.shared.drop(hash) } }
        }
        torrent = nil
    }
}
