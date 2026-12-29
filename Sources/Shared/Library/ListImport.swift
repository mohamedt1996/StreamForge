import Compression
import Foundation
import Observation

/// One title of a list from elsewhere. `added` is an ISO date, when the list has one.
struct ListEntry: Hashable, Sendable {
    var title: String
    var year: Int?
    var imdb: String?
    var tmdb: Int?
    var series = false
    var added: String?
}

/// A list that can be brought in. `count` is nil until it is known; `load` gets the titles.
struct FoundList: Identifiable {
    enum Target: Int { case watchlist, watched, skip }
    var id: String
    var name: String
    var source: String
    var count: Int?
    var target: Target
    var load: @MainActor () async throws -> [ListEntry]
}

/// Reads the files Letterboxd and IMDb hand out: a ZIP with several CSV files, or one CSV.
enum ListFiles {
    static func read(_ fileName: String, _ data: Data) -> [FoundList] {
        guard data.starts(with: [0x50, 0x4B]) else { return [list(fileName, text(data))].compactMap { $0 } }
        let lists = ZipReader.files(in: data, wanted: wanted).compactMap { list($0.name, text($0.data)) }
        return [FoundList.Target.watchlist, .watched, .skip].flatMap { target in lists.filter { $0.target == target } }
    }

    /// Letterboxd's export also has ratings, a diary and reviews, all of films that are in watched.csv anyway.
    static func wanted(_ path: String) -> Bool {
        let p = "/" + path.lowercased()
        guard p.hasSuffix(".csv"), !p.contains("__macosx"), !p.contains("/deleted/"), !p.contains("/orphaned/") else { return false }
        return p.hasSuffix("/watchlist.csv") || p.hasSuffix("/watched.csv") || p.contains("/lists/")
    }

    private static func text(_ data: Data) -> String {
        let text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) ?? ""
        return text.hasPrefix("\u{FEFF}") ? String(text.dropFirst()) : text
    }

    static func list(_ path: String, _ text: String) -> FoundList? {
        let rows = csv(text)
        // Letterboxd's lists begin with a few lines about the list itself.
        guard let top = rows.firstIndex(where: { row in
            let h = row.map(plain)
            return h.contains("const") || (h.contains("year") && (h.contains("name") || h.contains("title")))
        }) else { return nil }
        let head = rows[top].map(plain)
        func column(_ names: String...) -> Int? { names.lazy.compactMap { head.firstIndex(of: $0) }.first }
        let title = column("name", "title"), year = column("year"), const = column("const", "imdbid"), type = column("titletype", "type")
        let date = column("dateadded", "created", "daterated", "watcheddate", "date"), tmdb = column("tmdbid")
        let entries: [ListEntry] = rows[(top + 1)...].compactMap { row in
            func at(_ i: Int?) -> String? {
                guard let i, i < row.count else { return nil }
                let v = row[i].trimmingCharacters(in: .whitespaces)
                return v.isEmpty ? nil : v
            }
            let kind = at(type).map(plain) ?? ""
            if kind == "tvepisode" || kind.hasSuffix("game") || kind.hasPrefix("podcast") || kind == "musicvideo" { return nil }
            guard let name = at(title) else { return nil }
            return ListEntry(title: name, year: at(year).flatMap { Int($0.prefix(4)) }, imdb: at(const).flatMap { $0.hasPrefix("tt") ? $0 : nil },
                             tmdb: at(tmdb).flatMap { Int($0) }, series: kind.hasSuffix("series") || kind == "show" || kind == "tv", added: at(date))
        }
        if entries.isEmpty { return nil }
        var file = path.split(separator: "/").last.map(String.init) ?? path
        if file.lowercased().hasSuffix(".csv") { file = String(file.dropLast(4)) }
        let lower = file.lowercased()
        var own: String?
        for i in 0..<max(0, top - 1) {
            if let n = rows[i].map(plain).firstIndex(of: "name"), n < rows[i + 1].count, !rows[i + 1][n].isEmpty { own = rows[i + 1][n]; break }
        }
        let name: String, target: FoundList.Target
        if let own {
            (name, target) = (own, .skip)
        } else if lower.contains("watchlist") {
            (name, target) = ("Watchlist", .watchlist)
        } else if (head.contains("yourrating") && !head.contains("position")) || ["watched", "ratings", "diary"].contains(lower) {
            (name, target) = ("Watched", .watched)
        } else {
            (name, target) = (file, .watchlist)
        }
        let source = const != nil && head.contains("titletype") ? "IMDb" : head.contains("letterboxduri") || own != nil ? "Letterboxd" : "CSV"
        return FoundList(id: "\(source)/\(path)", name: name, source: source, count: entries.count, target: target) { entries }
    }

    private static func plain(_ s: String) -> String { String(s.lowercased().filter { $0.isLetter || $0.isNumber }) }

    /// CSV with quoted fields, which may hold commas, quotes and line breaks.
    static func csv(_ text: String) -> [[String]] {
        var rows: [[String]] = [], row: [String] = [], field = String.UnicodeScalarView()
        var quoted = false
        // By scalar: Swift counts "\r\n" as one character.
        let all = Array(text.unicodeScalars)
        var i = 0
        func endRow() {
            row.append(String(field))
            field = String.UnicodeScalarView()
            if row.count > 1 || !row[0].isEmpty { rows.append(row) }
            row = []
        }
        while i < all.count {
            let c = all[i]
            if quoted {
                if c != "\"" { field.append(c) } else if i + 1 < all.count, all[i + 1] == "\"" { field.append(c); i += 1 } else { quoted = false }
            } else if c == "\"" { quoted = true
            } else if c == "," { row.append(String(field)); field = String.UnicodeScalarView()
            } else if c == "\n" { endRow()
            } else if c != "\r" { field.append(c) }
            i += 1
        }
        if !field.isEmpty || !row.isEmpty { endRow() }
        return rows
    }
}

/// Just enough ZIP for an export: stored and deflated files, found through the directory at the end.
enum ZipReader {
    private static let limit = 20_000_000

    static func files(in data: Data, wanted: (String) -> Bool) -> [(name: String, data: Data)] {
        let d = [UInt8](data)
        func u16(_ i: Int) -> Int { i >= 0 && i + 1 < d.count ? Int(d[i]) | Int(d[i + 1]) << 8 : 0 }
        func u32(_ i: Int) -> Int { u16(i) | u16(i + 2) << 16 }
        guard d.count >= 22, let end = stride(from: d.count - 22, through: max(0, d.count - 65_600), by: -1).first(where: { u32($0) == 0x0605_4B50 }) else { return [] }
        var at = u32(end + 16)
        var left = limit
        var out: [(name: String, data: Data)] = []
        for _ in 0..<u16(end + 10) {
            guard u32(at) == 0x0201_4B50 else { break }
            let method = u16(at + 10), packed = u32(at + 20), size = u32(at + 24), nameLength = u16(at + 28), header = u32(at + 42)
            guard at + 46 + nameLength <= d.count else { break }
            let name = String(decoding: d[(at + 46)..<(at + 46 + nameLength)], as: UTF8.self)
            at += 46 + nameLength + u16(at + 30) + u16(at + 32)
            guard wanted(name), size > 0, size <= left, u32(header) == 0x0403_4B50 else { continue }
            let start = header + 30 + u16(header + 26) + u16(header + 28)
            guard start + packed <= d.count else { continue }
            let body = Array(d[start..<(start + packed)])
            if method == 0 {
                out.append((name, Data(body)))
            } else if method == 8 {
                var plain = [UInt8](repeating: 0, count: size)
                // Apple's "ZLIB" is the bare deflate that ZIP files use.
                let n = compression_decode_buffer(&plain, size, body, body.count, nil, COMPRESSION_ZLIB)
                guard n == size else { continue }
                out.append((name, Data(plain)))
            }
            left -= size
        }
        return out
    }
}

/// Brings lists from Letterboxd, IMDb and Trakt into the watchlist, or marks their films as watched.
@MainActor
@Observable
final class ListImport {
    static let shared = ListImport()
    struct Result { var added = 0, known = 0, missing: [ListEntry] = [] }

    private(set) var lists: [FoundList] = []
    private(set) var message: String?
    private(set) var isLoading = false
    private(set) var isRunning = false
    private(set) var done = 0
    private(set) var total = 0
    private(set) var result: Result?
    @ObservationIgnored private var task: Task<Void, Never>?

    func setTarget(_ target: FoundList.Target, for id: String) {
        if let i = lists.firstIndex(where: { $0.id == id }) { lists[i].target = target }
    }

    private func add(_ found: [FoundList]) {
        result = nil
        for f in found {
            lists.removeAll { $0.id == f.id }
            lists.append(f)
        }
    }

    func open(_ urls: [URL]) {
        message = nil
        for url in urls {
            let allowed = url.startAccessingSecurityScopedResource()
            defer { if allowed { url.stopAccessingSecurityScopedResource() } }
            let found = (try? Data(contentsOf: url)).map { ListFiles.read(url.lastPathComponent, $0) } ?? []
            if found.isEmpty { message = "No list found in that file. Choose the ZIP from Letterboxd or a CSV from IMDb.".localizedUI } else { add(found) }
        }
    }

    func openTrakt() async {
        isLoading = true
        message = nil
        do { add(try await TraktService.shared.importableLists()) } catch { message = "Trakt didn't answer. Try again in a minute.".localizedUI }
        isLoading = false
    }

    func start() {
        guard !isRunning else { return }
        isRunning = true
        result = nil
        message = nil
        done = 0
        total = 0
        let chosen = lists.filter { $0.target != .skip }
        task = Task {
            let result = await run(chosen)
            isRunning = false
            lists = []
            self.result = result
        }
    }

    func stop() { task?.cancel() }

    private func run(_ chosen: [FoundList]) async -> Result {
        var work: [(FoundList.Target, [ListEntry])] = []
        for list in chosen {
            do {
                let entries = try await list.load()
                // Watched marks are for films only: a series is watched episode by episode.
                work.append((list.target, Self.order(list.target == .watched ? entries.filter { !$0.series } : entries)))
            } catch {
                message = String(format: "%@ couldn't be read.".localizedUI, list.name)
            }
        }
        total = work.reduce(0) { $0 + $1.1.count }
        let library = LibraryStore.shared
        var out = Result()
        for (target, entries) in work {
            var have = target == .watched ? library.watched : Set(library.favorites.flatMap(Self.keys))
            for start in stride(from: 0, to: entries.count, by: 8) {
                if Task.isCancelled { return out }
                let part = Array(entries[start..<min(start + 8, entries.count)])
                let known = part.map { !have.isDisjoint(with: Self.keys($0)) }
                var found = [MediaItem?](repeating: nil, count: part.count)
                await withTaskGroup(of: (Int, MediaItem?).self) { group in
                    for (i, entry) in part.enumerated() where !known[i] { group.addTask { (i, await Self.find(entry)) } }
                    for await (i, item) in group { found[i] = item }
                }
                // A stopped search looks like titles that don't exist.
                if Task.isCancelled { return out }
                var fresh: [MediaItem] = []
                for (i, entry) in part.enumerated() {
                    if known[i] { out.known += 1; continue }
                    guard let item = found[i] else { out.missing.append(entry); continue }
                    let keys = Self.keys(item)
                    if !have.isDisjoint(with: keys) { out.known += 1; continue }
                    have.formUnion(keys)
                    fresh.append(item)
                }
                // The newest is last in the part, and first in the watchlist.
                if !fresh.isEmpty { library.addTitles(fresh.reversed(), watched: target == .watched) }
                out.added += fresh.count
                done += part.count
            }
        }
        return out
    }

    /// Oldest first. Without dates the first of the list counts as the newest, so it ends up on top.
    nonisolated static func order(_ entries: [ListEntry]) -> [ListEntry] {
        entries.allSatisfy { $0.added != nil } ? entries.sorted { ($0.added ?? "") < ($1.added ?? "") } : entries.reversed()
    }

    private nonisolated static func titleKey(_ title: String, _ year: Int?, _ series: Bool) -> String? {
        let t = normalized(title)
        guard let year, !t.isEmpty else { return nil }
        return "\(t)|\(year)|\(series)"
    }
    private nonisolated static func keys(_ e: ListEntry) -> [String] {
        [e.imdb, e.tmdb.map { "tmdb\($0)\(e.series)" }, titleKey(e.title, e.year, e.series)].compactMap { $0 }
    }
    private nonisolated static func keys(_ m: MediaItem) -> [String] {
        let series = m.type == .series
        return [m.id, m.imdbID, m.tmdbID.map { "tmdb\($0)\(series)" }, titleKey(m.title, m.year, series)].compactMap { $0 }
    }

    private struct Found: Decodable {
        struct Meta: Decodable { var id: String; var imdb_id: String?; var name: String?; var releaseInfo: FlexString?; var year: FlexString? }
        struct FlexString: Decodable {
            var value: String
            init(from decoder: Decoder) throws {
                let c = try decoder.singleValueContainer()
                value = (try? c.decode(String.self)) ?? (try? c.decode(Int.self)).map(String.init) ?? ""
            }
        }
        var metas: [Meta]?
    }

    private static func find(_ e: ListEntry) async -> MediaItem? {
        let type: MediaType = e.series ? .series : .movie
        let trakt = TraktService.shared
        let direct = trakt.mediaItem(type: type, title: e.title, year: e.year, ids: TraktIDs(imdb: e.imdb, tmdb: e.tmdb))
        // Without an id this is only good when the title is on the user's own server.
        if direct.id != "tmdb:\(type.rawValue):0" { return direct }
        var allowed = CharacterSet.urlPathAllowed
        allowed.remove(charactersIn: "/?#&=+;%")
        if let query = e.title.addingPercentEncoding(withAllowedCharacters: allowed),
           let url = URL(string: "https://v3-cinemeta.strem.io/catalog/\(e.series ? "series" : "movie")/top/search=\(query).json"),
           let metas = try? await HTTPClient.shared.get(Found.self, url).metas,
           let m = best(e, metas, { ($0.name, ($0.releaseInfo ?? $0.year).flatMap { Int($0.value.prefix(4)) }) }),
           let id = [m.imdb_id, m.id].compactMap({ $0 }).first(where: { $0.hasPrefix("tt") }) {
            return trakt.mediaItem(type: type, title: m.name ?? e.title, year: e.year, ids: TraktIDs(imdb: id))
        }
        let tmdb = MetadataService.shared.tmdb
        guard tmdb.isConfigured, let results = try? await tmdb.search(e.title) else { return nil }
        return best(e, results.filter { $0.type == type }) { ($0.title, $0.year) }
    }

    nonisolated static func normalized(_ s: String) -> String {
        String(s.folding(options: [.diacriticInsensitive, .caseInsensitive, .widthInsensitive], locale: Locale(identifier: "en_US_POSIX")).filter { $0.isLetter || $0.isNumber })
    }

    /// The same title, at most a year apart: release years differ between countries. A wrong film is worse than a missing one.
    nonisolated static func best<T>(_ e: ListEntry, _ candidates: [T], _ of: (T) -> (String?, Int?)) -> T? {
        let wanted = normalized(e.title)
        func apart(_ c: T) -> Int {
            guard let y = of(c).1, let year = e.year else { return 1 }
            return abs(y - year)
        }
        let same = candidates.filter { of($0).0.map(normalized) == wanted && apart($0) <= 1 }.min { apart($0) < apart($1) }
        if same != nil || wanted.count < 4 { return same }
        return candidates.first { c in
            let name = of(c).0.map(normalized) ?? ""
            return e.year != nil && apart(c) == 0 && name.count >= 4 && (name.hasPrefix(wanted) || wanted.hasPrefix(name))
        }
    }
}
