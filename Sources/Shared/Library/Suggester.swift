import Foundation

/// What to look for on the "Pick something for me" page.
enum PickKind: String, CaseIterable {
    case any = "Anything", movie = "Movies", series = "Series"
    var types: [MediaType] {
        switch self {
        case .any: return [.movie, .series]
        case .movie: return [.movie]
        case .series: return [.series]
        }
    }
}

/// A mood is a few genres, in words the catalogs use, and TMDB's genre numbers for films and series.
enum PickMood: String, CaseIterable {
    case any = "Any mood", funny = "Funny", exciting = "Exciting", scary = "Scary", moving = "Moving"
    case wonder = "Out of this world", real = "True stories", family = "For the family"

    var words: [String] {
        switch self {
        case .any: return []
        case .funny: return ["comedy"]
        case .exciting: return ["action", "adventure", "thriller", "crime"]
        case .scary: return ["horror", "mystery"]
        case .moving: return ["drama", "romance"]
        case .wonder: return ["science fiction", "sci-fi", "fantasy"]
        case .real: return ["documentary", "history", "biography", "war"]
        case .family: return ["family", "animation", "kids"]
        }
    }

    func genreIDs(_ type: MediaType) -> String {
        let series = type == .series
        switch self {
        case .any: return ""
        case .funny: return "35"
        case .exciting: return series ? "10759|80" : "28|12|53"
        case .scary: return series ? "9648" : "27"
        case .moving: return series ? "18" : "18|10749"
        case .wonder: return series ? "10765" : "878|14"
        case .real: return series ? "99" : "99|36"
        case .family: return series ? "10751|10762" : "10751|16"
        }
    }

    func fits(_ item: MediaItem) -> Bool {
        self == .any || item.genres.contains { genre in words.contains { genre.localizedCaseInsensitiveContains($0) } }
    }
}

/// For a film its length, for a series the length of an episode.
enum PickTime: String, CaseIterable {
    case any = "Any length", half = "Half an hour", hour = "An hour", evening = "Under 2 hours"
    var minutes: Int? {
        switch self {
        case .any: return nil
        case .half: return 35
        case .hour: return 65
        case .evening: return 120
        }
    }
}

struct PickWish: Hashable {
    var kind = PickKind.any
    var mood = PickMood.any
    var time = PickTime.any
}

struct Pick: Equatable {
    var item: MediaItem
    var reason: String
}

/// Where a suggestion comes from. The best known source of a title gives the reason shown with it.
enum PickFrom: CaseIterable {
    case list, server, popular
    var weight: Double {
        switch self {
        case .list: return 2.6
        case .server: return 1.4
        case .popular: return 1
        }
    }
}

/// Not called Picker: that would hide SwiftUI's own.
enum Suggester {
    /// Everything the same title may be known by: the server, an addon and TMDB each have their own id.
    static func keys(_ i: MediaItem) -> Set<String> {
        var out: Set<String> = [i.id]
        if let imdb = i.imdbID, !imdb.isEmpty { out.insert(imdb) }
        if let tmdb = i.tmdbID { out.insert("\(i.type.rawValue):\(tmdb)") }
        if let year = i.year { out.insert("\(i.type.rawValue):\(i.title.lowercased().filter { $0.isLetter || $0.isNumber }):\(year)") }
        return out
    }

    /// How much of what was watched lately has each genre, 0 to 1.
    static func taste(_ watched: [MediaItem]) -> [String: Double] {
        var seen = Set<String>()
        let recent = watched.filter { seen.insert($0.id).inserted }.prefix(40).filter { !$0.genres.isEmpty }
        guard recent.count >= 3 else { return [:] }
        var counts: [String: Double] = [:]
        for item in recent { for genre in Set(item.genres.map { $0.lowercased() }) { counts[genre, default: 0] += 1 } }
        return counts.mapValues { $0 / Double(recent.count) }
    }

    /// An unknown length passes here: it is looked up for the one title that gets picked.
    static func fits(minutes: Int?, _ time: PickTime) -> Bool {
        guard let limit = time.minutes, let minutes, minutes > 0 else { return true }
        return minutes <= limit
    }

    static func fits(_ item: MediaItem, _ wish: PickWish) -> Bool {
        wish.kind.types.contains(item.type) && wish.mood.fits(item) && fits(minutes: item.runtimeMinutes, wish.time)
    }

    /// One title by weighted chance: rating, taste and where it comes from count, but every fitting one can come up.
    static func choose(_ pool: [PickFrom: [MediaItem]], wish: PickWish, taste: [String: Double], skip: Set<String>,
                       roll: Double = .random(in: 0..<1)) -> Pick? {
        var seen = skip
        var options: [(item: MediaItem, from: PickFrom, weight: Double)] = []
        for from in PickFrom.allCases {
            for item in pool[from] ?? [] {
                let keys = keys(item)
                guard fits(item, wish), seen.isDisjoint(with: keys) else { continue }
                seen.formUnion(keys)
                let rating = min(5, max(0.4, (item.rating ?? 6) - 4))
                let liking = item.genres.map { taste[$0.lowercased()] ?? 0 }.max() ?? 0
                options.append((item, from, rating * from.weight * (1 + 2 * liking)))
            }
        }
        guard let last = options.last else { return nil }
        var at = roll * options.reduce(0) { $0 + $1.weight }
        let found = options.first { at -= $0.weight; return at <= 0 } ?? last
        return Pick(item: found.item, reason: reason(found.item, found.from, taste))
    }

    private static func reason(_ item: MediaItem, _ from: PickFrom, _ taste: [String: Double]) -> String {
        if from == .list { return "It's on your list".localizedUI }
        func liking(_ genre: String) -> Double { taste[genre.lowercased()] ?? 0 }
        if let favorite = item.genres.max(by: { liking($0) < liking($1) }), liking(favorite) >= 0.4 {
            return String(format: "You often watch this: %@".localizedUI, favorite.localizedUI)
        }
        return (from == .server ? "It's on your server" : "Popular and well rated").localizedUI
    }
}
