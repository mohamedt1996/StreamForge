import Foundation

/// The parts of the Jellyfin API the app needs.
enum Jellyfin {
    struct Login { var token: String; var userID: String; var serverName: String }

    private static let pageSize = 500

    static func headers(_ token: String) -> [String: String] { ["Authorization": "MediaBrowser Token=\"\(token)\""] }

    static func signIn(base: URL, username: String, password: String, deviceID: String) async throws -> Login {
        #if os(tvOS)
        let device = "Apple TV"
        #else
        let device = "iPhone or iPad"
        #endif
        let auth = "MediaBrowser Client=\"StreamForge\", Device=\"\(device)\", DeviceId=\"\(deviceID)\", Version=\"1.0\""
        let body = try JSONEncoder().encode(["Username": username, "Pw": password])
        let json = LooseJSON(try await HTTPClient.shared.data(base.appendingRawPath("Users/AuthenticateByName"), method: "POST",
                                                              headers: ["Authorization": auth], body: body, timeout: 20))
        guard let token = json["AccessToken"].string, let user = json["User"]["Id"].string else {
            throw HTTPError.transport("That address isn't a Jellyfin server.")
        }
        let info = try? await HTTPClient.shared.data(base.appendingRawPath("System/Info/Public"), timeout: 10)
        return Login(token: token, userID: user, serverName: info.flatMap { LooseJSON($0)["ServerName"].string } ?? "Jellyfin")
    }

    static func signOut(base: URL, token: String) async {
        _ = try? await HTTPClient.shared.data(base.appendingRawPath("Sessions/Logout"), method: "POST", headers: headers(token), timeout: 10)
    }

    static func library(base: URL, token: String, userID: String) async throws -> [LibraryTitle] {
        var out: [LibraryTitle] = []
        var start = 0
        while true {
            let url = base.appendingRawPath("Items").appendingQuery([
                "userId": userID, "recursive": "true", "includeItemTypes": "Movie,Series",
                "fields": "ProviderIds,DateCreated,Overview,Genres", "sortBy": "DateCreated,SortName", "sortOrder": "Descending",
                "startIndex": "\(start)", "limit": "\(pageSize)",
            ])
            let page = LooseJSON(try await HTTPClient.shared.data(url, headers: headers(token), timeout: 60))
            guard page.isObject else { throw HTTPError.transport("Unexpected response from Jellyfin.") }
            let items = page["Items"].list
            out += items.compactMap { title(base: base, $0) }
            start += items.count
            if items.isEmpty || start >= page["TotalRecordCount"].int ?? 0 { return out }
        }
    }

    private static func title(base: URL, _ o: LooseJSON) -> LibraryTitle? {
        guard let id = o["Id"].string, let name = o["Name"].string else { return nil }
        let ids = o["ProviderIds"]
        var t = LibraryTitle(key: id, type: o["Type"].string == "Series" ? .series : .movie, title: name)
        t.year = o["ProductionYear"].int
        t.imdbID = ids["Imdb"].string.flatMap { $0.hasPrefix("tt") ? $0 : nil }
        t.tmdbID = ids["Tmdb"].int.flatMap { $0 > 0 ? $0 : nil }
        t.overview = o["Overview"].string
        t.rating = o["CommunityRating"].double
        t.genres = o["Genres"].list.compactMap(\.string)
        // "2026-12-29T11:22:54.6052567Z": the date formatter only takes three decimals, so they are cut off.
        if let created = o["DateCreated"].string, let date = ISO8601DateFormatter().date(from: String(created.prefix(19)) + "Z") { t.added = date }
        t.runtimeMinutes = o["RunTimeTicks"].int64.map { Int($0 / 600_000_000) }.flatMap { $0 > 0 ? $0 : nil }
        if let tag = o["ImageTags"]["Primary"].string {
            t.poster = base.appendingRawPath("Items/\(id)/Images/Primary").appendingQuery(["maxWidth": "400", "tag": tag])
        }
        return t
    }

    static func files(base: URL, token: String, userID: String, key: String, episode: EpisodeRef?) async throws -> [ServerFile] {
        var items: [LooseJSON]
        if let episode {
            let url = base.appendingRawPath("Shows/\(key)/Episodes")
                .appendingQuery(["userId": userID, "season": "\(episode.season)", "fields": "MediaSources"])
            items = LooseJSON(try await HTTPClient.shared.data(url, headers: headers(token), timeout: 20))["Items"].list.filter { e in
                // A double episode is one file that covers both numbers.
                guard e["ParentIndexNumber"].int == episode.season, let first = e["IndexNumber"].int else { return false }
                return episode.episode >= first && episode.episode <= e["IndexNumberEnd"].int ?? first
            }
        } else {
            let url = base.appendingRawPath("Items").appendingQuery(["userId": userID, "ids": key, "fields": "MediaSources"])
            items = LooseJSON(try await HTTPClient.shared.data(url, headers: headers(token), timeout: 20))["Items"].list
        }
        return items.flatMap { item -> [ServerFile] in
            guard let id = item["Id"].string else { return [] }
            return item["MediaSources"].list.compactMap { file(base: base, itemID: id, $0) }
        }
    }

    private static func file(base: URL, itemID: String, _ m: LooseJSON) -> ServerFile? {
        guard let id = m["Id"].string else { return nil }
        let video = m["MediaStreams"].list.first { $0["Type"].string == "Video" }
        let range = video?["VideoRangeType"].string ?? ""
        var tags: [String] = []
        if range.contains("DOVI") { tags.append("DV") }
        if range.contains("HDR10Plus") {
            tags.append("HDR10+")
        } else if range.contains("HDR") || video?["VideoRange"].string == "HDR" {
            tags.append("HDR")
        }
        if video?["Codec"].string == "hevc" { tags.append("HEVC") }
        if video?["Codec"].string == "av1" { tags.append("AV1") }
        return ServerFile(id: id, url: base.appendingRawPath("Videos/\(itemID)/stream").appendingQuery(["static": "true", "mediaSourceId": id]),
                          name: m["Name"].string, container: m["Container"].string, size: m["Size"].int64,
                          resolution: ServerFile.resolution(width: video?["Width"].int, height: video?["Height"].int), tags: tags)
    }
}
