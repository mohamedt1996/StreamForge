import Foundation

/// What to look for in the directory. Empty: the stations most people listen to.
struct RadioQuery: Hashable {
    var name = ""
    var country: String?
    var language: String?
    var genre: String?

    /// For the directory's station search.
    func parameters(offset: Int, limit: Int) -> [String: String?] {
        ["name": name.trimmed.nilIfEmpty, "countrycode": country, "language": language, "languageExact": language == nil ? nil : "true",
         "tag": genre, "tagExact": genre == nil ? nil : "true", "hidebroken": "true", "order": "clickcount", "reverse": "true",
         "offset": String(offset), "limit": String(limit)]
    }
}

/// A country, language or genre and how many stations it has.
struct RadioGroup: Hashable, Identifiable {
    var id: String
    var name: String
    var count: Int
}

/// Radio Browser (radio-browser.info): a free public directory of radio stations, kept by volunteers. Following its
/// notes for apps: its servers come from its own list and share the load, the app says its name, and a station that
/// is played is counted. Nothing about the person is sent. These requests use the device's own DNS, not Control D.
actor RadioDirectory {
    static let shared = RadioDirectory()
    static let page = 100
    enum Kind: String { case countries, languages, tags }

    private static let pool = "all.api.radio-browser.info"
    private static let saved = "radio.servers"
    /// The one that answered last comes first.
    private var servers: [String] = []
    private var groups: [Kind: [RadioGroup]] = [:]

    func search(_ query: RadioQuery, offset: Int = 0) async throws -> [RadioStation] {
        let list = try await ask("/json/stations/search", query.parameters(offset: offset, limit: Self.page))
        return Self.stations(list)
    }

    /// The directory lists some stations several times.
    static func stations(_ list: [[String: Any]]) -> [RadioStation] {
        var seen = Set<String>()
        return list.compactMap(RadioStation.init(directory:)).filter { seen.insert($0.address).inserted }
    }

    /// Counts the station as played, as the directory asks apps to.
    func played(_ id: String) async {
        guard UUID(uuidString: id) != nil else { return }
        _ = try? await fetch("/json/url/\(id)", [:])
    }

    /// One station by its id, for Siri and Shortcuts.
    func station(_ id: String) async -> RadioStation? {
        guard UUID(uuidString: id) != nil else { return nil }
        return try? await ask("/json/stations/byuuid", ["uuids": id]).first.flatMap(RadioStation.init(directory:))
    }

    /// Where a station is now: what the directory found at its last check, then what was entered for it.
    func addresses(_ id: String) async -> [String] {
        guard UUID(uuidString: id) != nil, let found = try? await ask("/json/stations/byuuid", ["uuids": id]).first else { return [] }
        return ["url_resolved", "url"].compactMap { (found[$0] as? String)?.trimmed.nilIfEmpty }
    }

    func list(_ kind: Kind) async throws -> [RadioGroup] {
        if let known = groups[kind] { return known }
        let limit = kind == .countries ? "300" : "200"
        let list = try await ask("/json/\(kind.rawValue)", ["hidebroken": "true", "order": "stationcount", "reverse": "true", "limit": limit])
        let found = Self.groups(list, kind)
        if !found.isEmpty { groups[kind] = found }
        return found
    }

    static func groups(_ list: [[String: Any]], _ kind: Kind, locale: Locale = .current) -> [RadioGroup] {
        list.compactMap { c in
            guard let name = (c["name"] as? String)?.trimmed.nilIfEmpty, let count = c["stationcount"] as? Int, count > 0 else { return nil }
            switch kind {
            case .countries:
                guard let code = (c["iso_3166_1"] as? String)?.nilIfEmpty, code != "ZZ" else { return nil } // ZZ: not known
                return RadioGroup(id: code, name: locale.localizedString(forRegionCode: code) ?? name, count: count)
            case .languages:
                let shown = (c["iso_639"] as? String)?.nilIfEmpty.flatMap { locale.localizedString(forLanguageCode: $0) }
                return RadioGroup(id: name, name: (shown ?? name).capitalized(with: locale), count: count)
            case .tags:
                return RadioGroup(id: name, name: name.capitalized(with: locale), count: count)
            }
        }
    }

    // MARK: Servers

    private func ask(_ path: String, _ query: [String: String?]) async throws -> [[String: Any]] {
        let data = try await fetch(path, query)
        guard let list = try? JSONSerialization.jsonObject(with: data) as? [[String: Any]] else { throw HTTPError.decoding("radio directory") }
        return list
    }

    /// Asks up to three servers until one answers.
    private func fetch(_ path: String, _ query: [String: String?]) async throws -> Data {
        var failure: Error = HTTPError.transport("The radio directory isn't answering.".localizedUI)
        for server in await known().prefix(3) {
            try Task.checkCancellation()
            guard let base = URL(string: "https://\(server)\(path)") else { continue }
            do {
                let data = try await HTTPClient.shared.data(base.appendingQuery(query), timeout: 12)
                if servers.first != server { servers = [server] + servers.filter { $0 != server } }
                return data
            } catch {
                try Task.checkCancellation()
                failure = error
            }
        }
        // All of them failed: the list may be old.
        servers = []
        throw failure
    }

    private func known() async -> [String] {
        if !servers.isEmpty { return servers }
        if let url = URL(string: "https://\(Self.pool)/json/servers"), let data = try? await HTTPClient.shared.data(url, timeout: 10) {
            servers = Self.names(data).shuffled()
        }
        if servers.isEmpty {
            servers = (UserDefaults.standard.stringArray(forKey: Self.saved) ?? [Self.pool]).shuffled()
        } else {
            UserDefaults.standard.set(servers, forKey: Self.saved)
        }
        return servers
    }

    /// The servers by name, each once. Only the directory's own.
    static func names(_ data: Data) -> [String] {
        let list = (try? JSONSerialization.jsonObject(with: data) as? [[String: Any]]) ?? []
        return Set(list.compactMap { $0["name"] as? String }.filter { $0.hasSuffix(".radio-browser.info") }).sorted()
    }
}
