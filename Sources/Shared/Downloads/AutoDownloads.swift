import Foundation
import Observation
#if os(iOS)
import BackgroundTasks
import UIKit
#endif

/// Keeps the next unwatched episodes of chosen series downloaded, also new ones as they come out, and
/// deletes them once watched. Looks when the app opens, after watching, and now and then in between.
@MainActor
@Observable
final class AutoDownloads {
    static let shared = AutoDownloads()
    nonisolated static let taskIdentifier = "com.mohamedt.streamforge.auto-downloads"

    /// A series whose next episodes are kept here. `note`: why the last one wasn't, if so.
    struct Series: Codable, Hashable {
        var item: MediaItem
        var profile: UUID
        var note: String?
    }

    struct Saved: Codable {
        var series: [Series] = []
        /// Every episode fetched by itself, and how often it was tried. One deleted by hand isn't fetched again.
        var tries: [String: Int] = [:]
        var count = 2
        /// Largest file to take by itself; 0 is no limit.
        var maxGB = 4
        var wifiOnly = true
        var deleteWatched = true
    }

    var saved: Saved { didSet { FileStore.save(saved, "auto-downloads.json") } }
    @ObservationIgnored private var running = false
    @ObservationIgnored private var again = false

    private static let maxTries = 3
    /// Always left free.
    private static let reserve: Int64 = 1_500_000_000

    private init() { saved = FileStore.load(Saved.self, "auto-downloads.json") ?? Saved() }

    var series: [Series] { saved.series.filter { $0.profile == ProfileStore.shared.activeProfileID } }
    func isOn(_ item: MediaItem) -> Bool { series.contains { $0.item.id == item.id } }

    func set(_ item: MediaItem, _ on: Bool) {
        let profile = ProfileStore.shared.activeProfileID
        var next = saved
        next.series.removeAll { $0.item.id == item.id && $0.profile == profile }
        // Turning it on again also brings back episodes that were deleted.
        let here = Set(DownloadManager.shared.records.map(\.id))
        next.tries = next.tries.filter { !$0.key.hasPrefix(item.id + "#") || here.contains($0.key) }
        if on { next.series.append(Series(item: item, profile: profile)) }
        saved = next
        if on { check() }
    }

    func check() {
        guard DownloadManager.isSupported, !saved.series.isEmpty else { return }
        Task { await run() }
    }

    func run() async {
        guard DownloadManager.isSupported, !saved.series.isEmpty else { return }
        // A second wish while one runs: once more afterwards, not twice at once.
        if running { again = true; return }
        running = true
        defer { running = false }
        // Downloads that went on without the app are found again first.
        try? await Task.sleep(nanoseconds: 2_000_000_000)
        repeat {
            again = false
            let downloads = DownloadManager.shared
            if saved.deleteWatched {
                // Only episodes that came by themselves: a download the viewer asked for is theirs to delete.
                let playing = PlayerCoordinator.shared.current.map { LibraryStore.key($0.item, $0.episode) }
                for r in downloads.records where saved.tries[r.id] != nil && r.state == .completed && r.id != playing
                    && LibraryStore.shared.isWatched(r.item, episode: r.episode) {
                    downloads.delete(r)
                }
            }
            for s in series {
                if Task.isCancelled { return }
                let note = await follow(s.item)
                if let i = saved.series.firstIndex(where: { $0.item.id == s.item.id && $0.profile == s.profile }), saved.series[i].note != note {
                    saved.series[i].note = note
                }
            }
        } while again && !Task.isCancelled
    }

    /// Nil when everything wanted is here or on its way, otherwise what is in the way.
    private func follow(_ wanted: MediaItem) async -> String? {
        await MetadataService.shared.forget(wanted)
        let details = await MetadataService.shared.details(for: wanted)
        var item = details.item
        item.id = wanted.id
        let downloads = DownloadManager.shared
        var note: String?
        for episode in await next(item, details) {
            if Task.isCancelled { return note }
            let key = LibraryStore.key(item, episode)
            let known = downloads.records.first { $0.id == key }
            let tries = saved.tries[key] ?? 0
            if let known {
                // One that stopped with the app goes on where it was; links that expired are asked for again.
                if known.state == .paused, tries > 0, canUseNetwork { downloads.resume(known); continue }
                guard known.state == .failed, tries > 0 else { continue }
            } else if tries > 0 {
                continue
            }
            if tries >= Self.maxTries { note = "The download failed"; continue }
            guard let source = await source(item, episode) else { note = "No source to download yet"; continue }
            if let free = downloads.freeSpace, free < Self.reserve + (source.sizeBytes ?? 0) { return "Not enough free storage" }
            downloads.start(item: item, episode: episode, source: source, wifiOnly: saved.wifiOnly)
            saved.tries[key] = tries + 1
        }
        return note
    }

    private var canUseNetwork: Bool { !saved.wifiOnly || !NetworkStatus.shared.isExpensive }

    private func next(_ item: MediaItem, _ details: MediaDetails) async -> [EpisodeRef] {
        let library = LibraryStore.shared
        var last = library.watched.compactMap { Self.number($0, of: item.id) }.max { $0 < $1 }
        // An episode that was started comes along; it is where the viewer goes on.
        if let e = library.latestEpisodeProgress(for: item), !e.isFinished, let episode = e.episode { last = (episode.season, episode.episode - 1) }
        let today = String(ISO8601DateFormatter().string(from: Date()).prefix(10))
        var out: [EpisodeRef] = []
        for season in details.seasons.map(\.number).filter({ $0 > 0 && $0 >= (last?.0 ?? 0) }).sorted().prefix(4) {
            let episodes = await MetadataService.shared.episodes(for: details, season: season)
            out += Self.wanted(episodes, after: last, today: today) { library.isWatched(item, episode: $0) }
            if out.count >= saved.count { break }
        }
        return Array(out.prefix(saved.count))
    }

    /// "tt1#2x5" of tt1 is (2, 5).
    nonisolated static func number(_ key: String, of id: String) -> (Int, Int)? {
        guard key.hasPrefix(id + "#") else { return nil }
        let parts = key.dropFirst(id.count + 1).split(separator: "x").compactMap { Int($0) }
        return parts.count == 2 ? (parts[0], parts[1]) : nil
    }

    /// What comes after the last watched episode and is out already.
    nonisolated static func wanted(_ episodes: [EpisodeRef], after last: (Int, Int)?, today: String, watched: (EpisodeRef) -> Bool) -> [EpisodeRef] {
        let dated = episodes.contains { $0.airDate != nil }
        var seen = Set<Int>()
        return episodes.sorted { ($0.season, $0.episode) < ($1.season, $1.episode) }.filter { e in
            let out: Bool
            if e.dispatcharrEpisodeID != nil { out = true
            } else if let date = e.airDate { out = date.prefix(10) <= today
            } else { out = !dated } // No date among dated ones: not announced yet.
            guard out, !watched(e), seen.insert(e.season * 10_000 + e.episode).inserted else { return false }
            return last.map { (e.season, e.episode) > $0 } ?? true
        }
    }

    private func source(_ item: MediaItem, _ episode: EpisodeRef) async -> PlaybackSource? {
        let model = SourcesModel(item: item, episode: episode)
        let load = Task { await model.load() }
        let limit = Task { try await Task.sleep(nanoseconds: 45_000_000_000); load.cancel() }
        await withTaskCancellationHandler { await load.value } onCancel: { load.cancel() }
        limit.cancel()
        let largest = Int64(saved.maxGB) * 1_073_741_824
        let list = model.sorted.filter { DownloadManager.canDownload($0) && (largest == 0 || ($0.sizeBytes ?? 0) <= largest) }
        // The torrent engine inside the app sleeps with it, so torrents wait for the app to be open.
        #if os(iOS)
        let torrents = TorrentEngine.shared.mode == .remote || UIApplication.shared.applicationState == .active
        #else
        let torrents = false
        #endif
        return list.first { $0.id.hasPrefix("dispatcharr:") } ?? list.first { !$0.isTorrent || (torrents && ($0.seeders ?? 5) >= 3) }
    }

    // MARK: In the background

    #if os(iOS)
    /// Before the app has finished launching, as iOS wants it.
    nonisolated static func registerTask() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: taskIdentifier, using: .main) { task in
            let work = Task { @MainActor in
                AutoDownloads.shared.schedule()
                await AutoDownloads.shared.run()
                task.setTaskCompleted(success: !Task.isCancelled)
            }
            task.expirationHandler = { work.cancel() }
        }
    }

    /// iOS decides when, usually a few times a day for an app that is used daily.
    func schedule() {
        guard !saved.series.isEmpty else { BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.taskIdentifier); return }
        let request = BGAppRefreshTaskRequest(identifier: Self.taskIdentifier)
        request.earliestBeginDate = Date(timeIntervalSinceNow: 3 * 3600)
        try? BGTaskScheduler.shared.submit(request)
    }
    #endif
}
