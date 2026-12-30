import Foundation

/// The parts of the Plex account and server APIs the app needs.
enum Plex {
    struct Pin { var id: Int64; var code: String; var expiresIn: TimeInterval }
    struct Server { var id: String; var name: String; var token: String; var addresses: [URL] }

    private static let account = URL(string: "https://plex.tv/api/v2")!
    private static let pageSize = 500

    private static func identity(_ clientID: String) -> [String: String] {
        #if os(tvOS)
        let platform = "tvOS"
        #else
        let platform = "iOS"
        #endif
        return ["X-Plex-Client-Identifier": clientID, "X-Plex-Product": "StreamForge", "X-Plex-Platform": platform]
    }

    static func headers(_ token: String) -> [String: String] { ["X-Plex-Token": token] }

    /// A short code the user types at plex.tv/link.
    static func requestPin(clientID: String) async throws -> Pin {
        let json = LooseJSON(try await HTTPClient.shared.data(account.appendingRawPath("pins"), method: "POST", headers: identity(clientID), timeout: 20))
        guard let id = json["id"].int64, let code = json["code"].string else { throw HTTPError.transport("Plex didn't return a code.") }
        return Pin(id: id, code: code, expiresIn: json["expiresIn"].double ?? 900)
    }

    /// The account token once the code was entered, nil while it wasn't.
    static func checkPin(_ pin: Pin, clientID: String) async throws -> String? {
        LooseJSON(try await HTTPClient.shared.data(account.appendingRawPath("pins/\(pin.id)"), headers: identity(clientID), timeout: 20))["authToken"].string
    }

    static func servers(accountToken: String, clientID: String) async throws -> [Server] {
        let url = account.appendingRawPath("resources").appendingQuery(["includeHttps": "1", "includeRelay": "1"])
        let headers = identity(clientID).merging(headers(accountToken)) { $1 }
        return parseServers(LooseJSON(try await HTTPClient.shared.data(url, headers: headers, timeout: 20)))
    }

    static func parseServers(_ json: LooseJSON) -> [Server] {
        json.list.compactMap { o in
            guard (o["provides"].string ?? "").split(separator: ",").contains("server"),
                  let id = o["clientIdentifier"].string, let token = o["accessToken"].string else { return nil }
            // The home network first, Plex's slow relay last.
            let connections = o["connections"].list.map { (rank: $0["relay"].bool ? 2 : $0["local"].bool ? 0 : 1, uri: $0["uri"].string ?? "") }
            let addresses = (0...2).flatMap { rank in connections.filter { $0.rank == rank && $0.uri.hasPrefix("https://") }.compactMap { URL(string: $0.uri) } }
            return Server(id: id, name: o["name"].string ?? "Plex", token: token, addresses: addresses)
        }
    }

    /// The first address, in order of preference, where that very server answers.
    static func reachable(_ server: Server) async -> URL? {
        await withTaskGroup(of: (Int, Bool).self) { group in
            for (i, base) in server.addresses.enumerated() {
                group.addTask {
                    let data = try? await HTTPClient.shared.data(base.appendingRawPath("identity"), timeout: 6)
                    return (i, data.map { LooseJSON($0)["MediaContainer"]["machineIdentifier"].string == server.id } ?? false)
                }
            }
            var results: [Int: Bool] = [:]
            for await (i, ok) in group {
                results[i] = ok
                // Settled as soon as everything preferred over a working address has failed.
                for j in server.addresses.indices {
                    guard let known = results[j] else { break }
                    if known {
                        group.cancelAll()
                        return server.addresses[j]
                    }
                }
            }
            return nil
        }
    }

    static func library(base: URL, token: String) async throws -> [LibraryTitle] {
        var out: [LibraryTitle] = []
        for section in try await container(base, "library/sections", token)["Directory"].list {
            guard let key = section["key"].string, let type = ["movie": "1", "show": "2"][section["type"].string ?? ""] else { continue }
            var start = 0
            while true {
                let page = try await container(base, "library/sections/\(key)/all", token,
                                               ["type": type, "includeGuids": "1", "X-Plex-Container-Start": "\(start)", "X-Plex-Container-Size": "\(pageSize)"])
                let items = page["Metadata"].list
                out += items.compactMap(title)
                start += items.count
                if items.isEmpty || start >= page["totalSize"].int ?? 0 { break }
            }
        }
        return out
    }

    private static func container(_ base: URL, _ path: String, _ token: String, _ query: [String: String?] = [:]) async throws -> LooseJSON {
        let url = query.isEmpty ? base.appendingRawPath(path) : base.appendingRawPath(path).appendingQuery(query)
        let json = LooseJSON(try await HTTPClient.shared.data(url, headers: headers(token), timeout: 60))["MediaContainer"]
        guard json.isObject else { throw HTTPError.transport("Unexpected response from Plex.") }
        return json
    }

    static func title(_ o: LooseJSON) -> LibraryTitle? {
        guard let key = o["ratingKey"].string, let name = o["title"].string else { return nil }
        let guids = o["Guid"].list.compactMap { $0["id"].string }
        func guid(_ kind: String) -> String? { guids.first { $0.hasPrefix(kind + "://") }.map { String($0.dropFirst(kind.count + 3)) } }
        var t = LibraryTitle(key: key, type: o["type"].string == "show" ? .series : .movie, title: name)
        t.year = o["year"].int
        t.imdbID = guid("imdb").flatMap { $0.hasPrefix("tt") ? $0 : nil }
        t.tmdbID = guid("tmdb").flatMap { Int($0) }
        t.overview = o["summary"].string
        t.rating = o["audienceRating"].double ?? o["rating"].double
        t.genres = o["Genre"].list.compactMap { $0["tag"].string }
        if let added = o["addedAt"].double { t.added = Date(timeIntervalSince1970: added) }
        t.runtimeMinutes = o["duration"].int.map { $0 / 60_000 }.flatMap { $0 > 0 ? $0 : nil }
        // No poster: Plex artwork needs the token in its address, which must not end up in saved or synced items.
        return t
    }

    static func files(base: URL, token: String, key: String, episode: EpisodeRef?) async throws -> [ServerFile] {
        var items: [LooseJSON]
        if let episode {
            items = try await container(base, "library/metadata/\(key)/allLeaves", token)["Metadata"].list
                .filter { $0["parentIndex"].int == episode.season && $0["index"].int == episode.episode }
        } else {
            items = try await container(base, "library/metadata/\(key)", token)["Metadata"].list
        }
        return items.flatMap { files(base: base, $0) }
    }

    static func files(base: URL, _ item: LooseJSON) -> [ServerFile] {
        item["Media"].list.compactMap { m in
            // A film split over several files can't be played as one, so it isn't offered.
            guard m["Part"].list.count == 1, let part = m["Part"].list.first, let path = part["key"].string else { return nil }
            let video = part["Stream"].list.first { $0["streamType"].int == 1 }
            var tags: [String] = []
            if video?["DOVIPresent"].bool == true { tags.append("DV") }
            if ["smpte2084", "arib-std-b67"].contains(video?["colorTrc"].string ?? "") { tags.append("HDR") }
            if m["videoCodec"].string == "hevc" { tags.append("HEVC") }
            if m["videoCodec"].string == "av1" { tags.append("AV1") }
            let name = part["file"].string?.split(whereSeparator: { $0 == "/" || $0 == "\\" }).last.map(String.init)
            return ServerFile(id: part["id"].string ?? path, url: base.appendingRawPath(path), name: name,
                              container: part["container"].string ?? m["container"].string, size: part["size"].int64,
                              resolution: ServerFile.resolution(width: m["width"].int, height: m["height"].int), tags: tags)
        }
    }
}
