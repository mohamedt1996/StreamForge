import Foundation

enum ServerKind: String, Codable {
    case jellyfin, plex
    var label: String { self == .jellyfin ? "Jellyfin" : "Plex" }
}

/// A signed-in media server. Its tokens live in the Keychain.
struct MediaServerAccount: Codable, Identifiable, Hashable {
    var id: String
    var kind: ServerKind
    var name: String
    /// Jellyfin: the address the user typed. Plex: the last address that answered.
    var base: String
    /// Jellyfin user id.
    var userID = ""
    /// Plex server identifier.
    var serverID = ""
}

/// One movie or series in a server's library.
struct LibraryTitle: Codable {
    var key: String
    var type: MediaType
    var title: String
    var year: Int?
    var imdbID: String?
    var tmdbID: Int?
    var overview: String?
    var rating: Double?
    var genres: [String] = []
    var added: Date = .distantPast
    var runtimeMinutes: Int?
    var poster: URL?

    func matches(_ item: MediaItem) -> Bool {
        type == item.type && ((imdbID != nil && imdbID == item.imdbID) || (tmdbID != nil && tmdbID == item.tmdbID))
    }

    /// The same title as everywhere else in the app, so progress, Trakt and other sources line up.
    var mediaItem: MediaItem? {
        let id: String
        let origin: MediaOrigin
        if let imdbID {
            id = imdbID
            origin = .stremio(addonID: "com.linvo.cinemeta", metaID: imdbID)
        } else if let tmdbID {
            id = "tmdb:\(type.rawValue):\(tmdbID)"
            origin = .tmdb(id: tmdbID)
        } else {
            return nil
        }
        return MediaItem(id: id, type: type, title: title, year: year,
                         poster: imdbID.flatMap { URL(string: "https://images.metahub.space/poster/medium/\($0)/img") } ?? poster,
                         overview: overview, rating: rating, genres: genres, imdbID: imdbID, tmdbID: tmdbID, origin: origin,
                         runtimeMinutes: runtimeMinutes)
    }
}

/// A playable file on a server.
struct ServerFile {
    var id: String
    var url: URL
    var name: String?
    var container: String?
    var size: Int64?
    var resolution: Int
    var tags: [String]

    /// Widescreen films are cropped (1920x800 is a 1080p file), so the width counts too.
    static func resolution(width: Int?, height: Int?) -> Int {
        let lines = max(height ?? 0, (width ?? 0) * 9 / 16)
        switch lines {
        case 2000...: return 2160
        case 1300..<2000: return 1440
        case 1000..<1300: return 1080
        case 700..<1000: return 720
        default: return lines
        }
    }
}

/// Reads server answers without caring whether a number came as text.
struct LooseJSON {
    private let raw: Any?

    init(_ data: Data) { raw = try? JSONSerialization.jsonObject(with: data, options: [.fragmentsAllowed]) }
    private init(raw: Any?) { self.raw = raw }

    subscript(_ key: String) -> LooseJSON { LooseJSON(raw: (raw as? [String: Any])?[key]) }
    var list: [LooseJSON] { (raw as? [Any])?.map { LooseJSON(raw: $0) } ?? [] }
    var isObject: Bool { raw is [String: Any] }

    var string: String? {
        if let s = raw as? String { return s.isEmpty ? nil : s }
        return (raw as? NSNumber)?.stringValue
    }
    var double: Double? { (raw as? NSNumber)?.doubleValue ?? (raw as? String).flatMap(Double.init) }
    var int64: Int64? { (raw as? NSNumber)?.int64Value ?? (raw as? String).flatMap { Int64($0) } }
    var int: Int? { int64.flatMap { Int(exactly: $0) } }
    var bool: Bool { (raw as? NSNumber)?.boolValue ?? ["1", "true"].contains(raw as? String ?? "") }
}
