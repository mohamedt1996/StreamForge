import Foundation

struct Release: Codable, Identifiable, Hashable {
    enum Kind: String, Codable { case episode, cinema, home }
    var item: MediaItem
    /// "2027-01-13"
    var date: String
    var kind: Kind
    var episode: EpisodeRef?

    var id: String { "\(item.id)/\(episode?.code ?? kind.rawValue)" }
    var day: Date? { ReleaseCalendar.parse(date) }
    /// The first episode of a new season (or of the show itself).
    var opensSeason: Bool { episode?.episode == 1 }

    static func == (a: Release, b: Release) -> Bool { a.id == b.id && a.date == b.date }
    func hash(into hasher: inout Hasher) { hasher.combine(id); hasher.combine(date) }
}

/// What comes out next of the series being watched and of the titles on the lists.
@MainActor
@Observable
final class ReleaseCalendar {
    static let shared = ReleaseCalendar()

    private struct Saved: Codable {
        var profile: UUID
        var at: Date
        var entries: [Release]
    }

    nonisolated private static let file = "calendar.json"
    private var saved: Saved?
    private var read = false
    private var task: Task<Void, Never>?
    private(set) var isLoading = false
    /// Some titles couldn't be checked: shown under the list.
    private(set) var isIncomplete = false

    var entries: [Release] {
        guard let saved, saved.profile == ProfileStore.shared.activeProfileID else { return [] }
        let allowed = Set(KidsFilter.filter(saved.entries.map(\.item)).map(\.id))
        return saved.entries.filter { allowed.contains($0.item.id) }
    }

    func refresh(force: Bool = false) async {
        if !read { read = true; saved = FileStore.load(Saved.self, Self.file) }
        let profile = ProfileStore.shared.activeProfileID
        if !force {
            if let saved, saved.profile == profile, Date().timeIntervalSince(saved.at) < 6 * 3600 { return }
            if let task { await task.value; return }
        }
        task?.cancel()
        isLoading = true
        // On its own, not as part of the page's task, so leaving the page doesn't lose what was found.
        let run = Task {
            let known = Dictionary(grouping: entries) { $0.item.id }
            let country = Locale.current.region?.identifier ?? "US"
            let tmdb = MetadataService.shared.tmdb
            var found: [Release] = []
            var failed = false
            var rest = followed()[...]
            await withTaskGroup(of: (MediaItem, [Release]?).self) { group in
                func add() {
                    guard let item = rest.popFirst() else { return }
                    group.addTask { (item, try? await Self.releases(of: item, tmdb: tmdb, country: country)) }
                }
                for _ in 0..<5 { add() }
                for await (item, list) in group {
                    if let list { found += list } else {
                        // A title that didn't answer keeps what was known about it.
                        failed = true
                        found += known[item.id] ?? []
                    }
                    if !Task.isCancelled { add() }
                }
            }
            guard !Task.isCancelled else { return }
            let result = Saved(profile: profile, at: failed ? .distantPast : Date(), entries: Self.sorted(found, today: Date()))
            saved = result
            isIncomplete = failed
            isLoading = false
            task = nil
            Task.detached { FileStore.save(result, Self.file) }
        }
        task = run
        await run.value
    }

    /// The lists, and series with something watched, newest first; the same title only once.
    private func followed() -> [MediaItem] {
        let library = LibraryStore.shared, trakt = TraktService.shared
        let watched = library.progress.values.sorted { $0.updatedAt > $1.updatedAt }.map(\.item) + trakt.upNext.map(\.item)
        var seen = Set<String>()
        let all = library.favorites + watched.filter { $0.type == .series } + trakt.watchlist
        return Array(all.filter { item in
            guard item.type == .series || item.type == .movie else { return false }
            let keys = Suggester.keys(item)
            defer { seen.formUnion(keys) }
            return seen.isDisjoint(with: keys)
        }.prefix(80))
    }

    nonisolated static func parse(_ date: String) -> Date? {
        let parts = date.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3 else { return nil }
        return Calendar.current.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2]))
    }

    /// Last week and the next four months, in order.
    nonisolated static func sorted(_ list: [Release], today: Date) -> [Release] {
        let start = Calendar.current.startOfDay(for: today)
        guard let from = Calendar.current.date(byAdding: .day, value: -7, to: start), let to = Calendar.current.date(byAdding: .day, value: 120, to: start) else { return [] }
        var seen = Set<String>()
        return list.filter { r in
            guard let day = r.day, day >= from, day <= to else { return false }
            return seen.insert(r.id).inserted
        }
        .sorted { ($0.date, $0.item.title, $0.episode?.season ?? 0, $0.episode?.episode ?? 0) < ($1.date, $1.item.title, $1.episode?.season ?? 0, $1.episode?.episode ?? 0) }
    }

    nonisolated private static func releases(of item: MediaItem, tmdb: TMDBClient, country: String) async throws -> [Release] {
        guard tmdb.isConfigured, let id = try await tmdbID(item, tmdb) else {
            guard item.type == .series else { return [] }
            // Without TMDB: the dates addons give with their episode lists.
            let details = await MetadataService.shared.details(for: item)
            return details.episodesBySeason.values.joined().compactMap { e in e.airDate.map { Release(item: item, date: String($0.prefix(10)), kind: .episode, episode: e) } }
        }
        if item.type == .movie {
            // An older film has been out for long: no need to ask.
            if let year = item.year, year < Calendar.current.component(.year, from: Date()) - 1 { return [] }
            let info = try await tmdb.releases(id: id)
            return movieReleases(withArt(item, info.poster_path, info.backdrop_path), info, country: country)
        }
        let info = try await tmdb.airing(id: id)
        let shown = withArt(item, info.poster_path, info.backdrop_path)
        let near = [info.next_episode_to_air, info.last_episode_to_air].compactMap { e -> Int? in
            guard let e, let date = e.air_date, let day = parse(date), abs(day.timeIntervalSinceNow) < 121 * 86_400, day.timeIntervalSinceNow > -9 * 86_400 else { return nil }
            return e.season_number
        }
        var out: [Release] = []
        for season in Set(near) {
            for e in try await tmdb.season(tvID: id, season: season).episodes {
                guard let date = e.air_date, !date.isEmpty else { continue }
                let ref = EpisodeRef(id: "tmdb-\(id)-\(e.season_number)-\(e.episode_number)", season: e.season_number, episode: e.episode_number,
                                     title: e.name ?? "Episode \(e.episode_number)", overview: e.overview, still: TMDBClient.image(e.still_path, size: "w500"), airDate: date)
                out.append(Release(item: shown, date: date, kind: .episode, episode: ref))
            }
        }
        return out
    }

    /// In cinemas (type 3), and at home (4 digital, 5 disc) in this country, else in the US.
    nonisolated static func movieReleases(_ item: MediaItem, _ info: TMDBClient.MovieReleases, country: String) -> [Release] {
        func first(_ code: String, _ types: Set<Int>) -> String? {
            info.release_dates?.results.first { $0.iso_3166_1 == code }?.release_dates
                .filter { types.contains($0.type ?? 0) }.compactMap { $0.release_date.map { String($0.prefix(10)) } }.min()
        }
        func date(_ types: Set<Int>) -> String? { first(country, types) ?? first("US", types) }
        let cinema = date([2, 3]) ?? info.release_date.flatMap { $0.count == 10 ? $0 : nil }
        let home = date([4]) ?? date([5])
        var out: [Release] = []
        if let cinema { out.append(Release(item: item, date: cinema, kind: .cinema)) }
        if let home, home != cinema { out.append(Release(item: item, date: home, kind: .home)) }
        return out
    }

    nonisolated private static func withArt(_ item: MediaItem, _ poster: String?, _ backdrop: String?) -> MediaItem {
        var item = item
        item.poster = item.poster ?? TMDBClient.image(poster, size: "w342")
        item.backdrop = item.backdrop ?? TMDBClient.image(backdrop, size: "w1280")
        return item
    }

    nonisolated private static func tmdbID(_ item: MediaItem, _ tmdb: TMDBClient) async throws -> Int? {
        if let id = item.tmdbID { return id }
        if let imdb = item.imdbID, imdb.hasPrefix("tt"), let found = try await tmdb.find(imdbID: imdb)?.tmdbID { return found }
        return try await tmdb.searchBest(title: item.title, year: item.year, type: item.type)?.id
    }
}
