import Foundation
import Observation

/// What the viewer likes. Kept per device: a phone and a TV usually want different sizes.
struct SourcePreferences: Codable, Hashable {
    /// Vertical resolution to put first; 0 is the best there is.
    var quality = 0
    /// Larger files go last; 0 is no limit.
    var maxSizeGB = 0
    /// Language code to put first; empty is any.
    var language = ""
}

/// The source that last played for a title.
struct LastSource: Codable, Hashable {
    var signature: String
    var addon: String
    var resolution: Int
    var bingeGroup: String?
}

/// One row of the menu: a file, and every addon that offers it.
struct SourceGroup: Identifiable, Hashable {
    var source: PlaybackSource
    var addons: [String]
    var id: String { source.id }
}

extension PlaybackSource {
    /// Stays the same when an addon is asked again, unlike `id` and expiring links.
    var signature: String {
        if case .torrent(let t) = kind { return "t:" + t.infoHash.lowercased() }
        if id.hasPrefix("dispatcharr:") || id.hasPrefix("xc-ep-") { return id }
        return "f:" + (filename ?? title).lowercased() + "|\(sizeBytes ?? 0)"
    }
}

/// Pure rules, so they can be tested without a device.
enum SourceRules {
    static func rank(_ list: [PlaybackSource], _ preferences: SourcePreferences, last: LastSource?, lastOfSeries: LastSource?) -> [PlaybackSource] {
        list.map { ($0, $0.score + bonus($0, preferences, last: last, lastOfSeries: lastOfSeries)) }
            .sorted { $0.1 > $1.1 }.map(\.0)
    }

    static func bonus(_ source: PlaybackSource, _ p: SourcePreferences, last: LastSource?, lastOfSeries: LastSource?) -> Double {
        var s = 0.0
        if let last, source.signature == last.signature {
            s += 20_000
        } else if let series = lastOfSeries,
                  (series.bingeGroup != nil && series.bingeGroup == source.bingeGroup) || (series.addon == source.addonLabel && series.resolution == source.resolution) {
            s += 8_000
        }
        // Files on the viewer's own server often don't say their resolution; they aren't held back for that.
        if p.quality > 0, sameQuality(source.resolution, p.quality) || (source.resolution == 0 && source.isCached) { s += 5_000 }
        if !p.language.isEmpty, source.speaks(p.language) { s += 4_000 }
        if p.maxSizeGB > 0, (source.sizeBytes ?? 0) > Int64(p.maxSizeGB) * 1_073_741_824 { s -= 12_000 }
        return s
    }

    private static func sameQuality(_ resolution: Int, _ wanted: Int) -> Bool {
        switch wanted {
        case 2160: return resolution >= 2160
        case 1080: return (1080..<2160).contains(resolution)
        default: return (700..<1080).contains(resolution)
        }
    }

    /// The same file from several addons becomes one row, at the place of its best offer.
    static func group(_ list: [PlaybackSource]) -> [SourceGroup] {
        var rows: [SourceGroup] = []
        var places: [String: Int] = [:]
        for s in list {
            let key = s.isTorrent || (s.sizeBytes ?? 0) > 0 ? s.signature : s.id
            if let i = places[key] {
                if !rows[i].addons.contains(s.addonLabel) { rows[i].addons.append(s.addonLabel) }
            } else {
                places[key] = rows.count
                rows.append(SourceGroup(source: s, addons: [s.addonLabel]))
            }
        }
        return rows
    }

    static func isWeak(_ source: PlaybackSource, mayBuffer: Bool) -> Bool {
        mayBuffer || (source.isTorrent && (source.seeders ?? .max) < 3)
    }

    /// Splits off what would likely stall, unless that is all there is. `keep` stays in the main list.
    static func shelve(_ groups: [SourceGroup], keep: Set<String> = [], mayBuffer: (PlaybackSource) -> Bool) -> (good: [SourceGroup], weak: [SourceGroup]) {
        var good: [SourceGroup] = [], weak: [SourceGroup] = []
        for g in groups {
            if !keep.contains(g.source.signature), isWeak(g.source, mayBuffer: mayBuffer(g.source)) { weak.append(g) } else { good.append(g) }
        }
        return good.isEmpty ? (weak, []) : (good, weak)
    }
}

/// Preferences for the source menu, and what was played or hidden before.
@MainActor
@Observable
final class SourceChoices {
    static let shared = SourceChoices()
    private static let storageKey = "sourceChoices"
    private static let keep = 400

    private struct Played: Codable { var source: LastSource; var at: Date }
    private struct Hidden: Codable { var signatures: Set<String>; var at: Date }
    private struct Memory: Codable {
        var preferences = SourcePreferences()
        var last: [String: Played] = [:]
        var hidden: [String: Hidden] = [:]
    }

    private var memory: Memory {
        didSet {
            if let data = try? JSONEncoder().encode(memory) { UserDefaults.standard.set(data, forKey: Self.storageKey) }
        }
    }

    private init() {
        let data = UserDefaults.standard.data(forKey: Self.storageKey)
        memory = data.flatMap { try? JSONDecoder().decode(Memory.self, from: $0) } ?? Memory()
    }

    var preferences: SourcePreferences {
        get { memory.preferences }
        set { memory.preferences = newValue }
    }

    private func key(_ item: MediaItem, _ episode: EpisodeRef?) -> String {
        episode.map { "\(item.id)|\($0.season):\($0.episode)" } ?? item.id
    }

    func last(_ item: MediaItem, _ episode: EpisodeRef?) -> LastSource? { memory.last[key(item, episode)]?.source }

    func rank(_ list: [PlaybackSource], item: MediaItem, episode: EpisodeRef?) -> [PlaybackSource] {
        SourceRules.rank(list, memory.preferences, last: last(item, episode), lastOfSeries: episode == nil ? nil : memory.last[item.id]?.source)
    }

    /// Called once a source really plays.
    func played(_ source: PlaybackSource, item: MediaItem, episode: EpisodeRef?) {
        switch source.kind {
        case .torrent: break
        case .direct(let url, _) where !url.isFileURL: break
        default: return
        }
        let entry = LastSource(signature: source.signature, addon: source.addonLabel, resolution: source.resolution, bingeGroup: source.bingeGroup)
        var next = memory
        for k in [item.id, key(item, episode)] { next.last[k] = Played(source: entry, at: Date()) }
        // The oldest titles are the ones forgotten.
        if next.last.count > Self.keep {
            for (k, _) in next.last.sorted(by: { $0.value.at < $1.value.at }).prefix(next.last.count - Self.keep) { next.last[k] = nil }
        }
        memory = next
    }

    func hidden(_ item: MediaItem, _ episode: EpisodeRef?) -> Set<String> { memory.hidden[key(item, episode)]?.signatures ?? [] }

    func hide(_ source: PlaybackSource, item: MediaItem, episode: EpisodeRef?) {
        var next = memory
        next.hidden[key(item, episode)] = Hidden(signatures: hidden(item, episode).union([source.signature]), at: Date())
        if next.hidden.count > Self.keep, let oldest = next.hidden.min(by: { $0.value.at < $1.value.at })?.key { next.hidden[oldest] = nil }
        memory = next
    }

    func showHidden(_ item: MediaItem, _ episode: EpisodeRef?) { memory.hidden[key(item, episode)] = nil }
}
