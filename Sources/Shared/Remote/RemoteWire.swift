import Foundation

struct RemoteTrack: Identifiable, Hashable {
    var id: Int
    var name: String
    var on: Bool
    /// As the file writes it, such as "fre" or "pt-BR".
    var lang: String?
    /// Subtitles that are letters, not pictures of them.
    var text = false
}

/// What the TV is playing. Times in seconds.
struct RemotePlaying: Equatable {
    var title: String
    var subtitle: String?
    var poster: URL?
    var item: MediaItem?
    var live = false
    var paused = false
    var buffering = false
    var position: Double = 0
    var duration: Double = 0
    var next = false
    var skip: String?
    var audio: [RemoteTrack] = []
    var subtitles: [RemoteTrack] = []
    var episode: EpisodeRef?
    /// The film's file, for finding subtitles that fit it.
    var file: String?
    var size: Int64?
    /// The TV can hand out the film's soundtracks and subtitles (docs/REMOTE.md, "Hearing the film").
    var shares = false
}

struct RemoteState: Equatable {
    var tab: AppTab?
    var title: String?
    /// The TV can move its selection when told to. Apple TV doesn't let apps do that.
    var arrows = false
    var kids = false
    /// The TV answers `clock`.
    var clock = false
    /// The TV can find the big moments of a film, see FilmShaker.
    var shake = false
    var player: RemotePlaying?
    /// The TV can play a radio station it is given.
    var radio = false
}

/// App data ⇄ the remote's JSON (docs/REMOTE.md). Items look the same as in the sync protocol.
@MainActor
enum RemoteWire {
    typealias Message = [String: SyncJSON]

    static func item(_ item: MediaItem) -> SyncJSON {
        var o: Message
        if let key = SyncKeys.itemKey(item), case .object(let synced) = ServerSync.shared.itemJSON(item, key: key) {
            o = synced
        } else {
            o = ["type": .string("other"), "id": .string(item.id), "title": .string(item.title)]
            if let u = item.poster { o["poster"] = .string(u.absoluteString) }
        }
        if !item.genres.isEmpty { o["genres"] = .array(item.genres.map { .string($0) }) }
        return .object(o)
    }

    static func item(_ o: SyncJSON?) -> MediaItem? {
        guard let o else { return nil }
        var item: MediaItem?
        if o["type"]?.stringValue == "other" {
            guard let id = o["id"]?.stringValue else { return nil }
            item = MediaItem(id: id, type: .other, title: o["title"]?.stringValue ?? "", poster: url(o["poster"]), origin: .tmdb(id: 0))
        } else if let key = o["key"]?.stringValue {
            item = ServerSync.shared.mediaItem(from: o, key: key)
        }
        item?.genres = strings(o["genres"])
        return item
    }

    private static func url(_ v: SyncJSON?) -> URL? { v?.stringValue.flatMap(URL.init(string:)) }
    private static func list(_ v: SyncJSON?) -> [SyncJSON] { if case .array(let a)? = v { return a }; return [] }
    private static func strings(_ v: SyncJSON?) -> [String] { list(v).compactMap(\.stringValue) }

    // MARK: Playing

    static func source(_ s: PlaybackSource) -> SyncJSON? {
        var o: Message = ["id": .string(s.id), "title": .string(s.title), "provider": .string(s.provider)]
        switch s.kind {
        case .direct(let url, let headers):
            // Files on this phone and its own torrent engine mean nothing to the TV.
            guard reachable(url) else { return nil }
            o["url"] = .string(url.absoluteString)
            if !headers.isEmpty { o["headers"] = .object(headers.mapValues { .string($0) }) }
        case .torrent(let t):
            var j: Message = ["infoHash": .string(t.infoHash), "trackers": .array(t.trackers.map { .string($0) })]
            if let v = t.fileIdx { j["fileIdx"] = .integer(v) }
            if let v = t.filename { j["filename"] = .string(v) }
            if let v = t.title { j["title"] = .string(v) }
            if let v = t.season { j["season"] = .integer(v) }
            if let v = t.episode { j["episode"] = .integer(v) }
            o["torrent"] = .object(j)
        case .dispatcharrRecording(let id):
            o["recording"] = .integer(id)
        case .external:
            return nil
        }
        if let v = s.detail { o["detail"] = .string(v) }
        if s.resolution > 0 { o["resolution"] = .integer(s.resolution) }
        if let v = s.sizeBytes { o["size"] = .number(Double(v)) }
        if let v = s.bingeGroup { o["bingeGroup"] = .string(v) }
        if let v = s.filename { o["filename"] = .string(v) }
        return .object(o)
    }

    static func reachable(_ url: URL) -> Bool {
        guard let scheme = url.scheme?.lowercased(), scheme == "http" || scheme == "https", let host = url.host?.lowercased() else { return false }
        return host != "localhost" && host != "::1" && !host.hasPrefix("127.")
    }

    static func source(_ o: SyncJSON?) -> PlaybackSource? {
        guard let o else { return nil }
        let kind: PlaybackSource.Kind
        if let t = o["torrent"] {
            guard let hash = t["infoHash"]?.stringValue else { return nil }
            kind = .torrent(TorrentSource(infoHash: hash, fileIdx: t["fileIdx"]?.intValue, filename: t["filename"]?.stringValue, trackers: strings(t["trackers"]),
                                          title: t["title"]?.stringValue, season: t["season"]?.intValue, episode: t["episode"]?.intValue))
        } else if let id = o["recording"]?.intValue {
            kind = .dispatcharrRecording(id: id)
        } else if let url = url(o["url"]), reachable(url) {
            var headers: [String: String] = [:]
            if case .object(let h)? = o["headers"] { headers = h.compactMapValues(\.stringValue) }
            kind = .direct(url, headers: headers)
        } else {
            return nil
        }
        return PlaybackSource(id: o["id"]?.stringValue ?? "remote", kind: kind, title: o["title"]?.stringValue ?? "", detail: o["detail"]?.stringValue,
                              provider: o["provider"]?.stringValue ?? "Phone", resolution: o["resolution"]?.intValue ?? 0,
                              sizeBytes: o["size"]?.int64Value, bingeGroup: o["bingeGroup"]?.stringValue, filename: o["filename"]?.stringValue)
    }

    private static func episode(_ e: EpisodeRef) -> SyncJSON {
        var o: Message = ["season": .integer(e.season), "episode": .integer(e.episode), "title": .string(e.title)]
        if let v = e.still { o["still"] = .string(v.absoluteString) }
        if let v = e.dispatcharrEpisodeID { o["dispatcharrEpisodeId"] = .integer(v) }
        if let v = e.ext { o["ext"] = .string(v) }
        return .object(o)
    }

    private static func episode(_ o: SyncJSON?, item: MediaItem, origin: SyncJSON?) -> EpisodeRef? {
        guard let o, let s = o["season"]?.intValue, let e = o["episode"]?.intValue else { return nil }
        return ServerSync.shared.episodeRef(o, season: s, episode: e, item: item, senderOrigin: origin)
    }

    static func play(_ r: PlaybackRequest) -> Message {
        var o: Message = ["t": .string("play"), "item": item(r.item)]
        if let e = r.episode { o["episode"] = episode(e) }
        if let s = source(r.source) { o["source"] = s }
        if let p = r.startPosition { o["position"] = .number(p) }
        if !r.upcoming.isEmpty { o["upcoming"] = .array(r.upcoming.prefix(60).map(episode)) }
        return o
    }

    struct Play {
        var item: MediaItem
        var episode: EpisodeRef?
        /// None: the TV has to choose one itself.
        var source: PlaybackSource?
        var position: Double?
        var upcoming: [EpisodeRef]

        func request(_ source: PlaybackSource) -> PlaybackRequest {
            PlaybackRequest(item: item, episode: episode, source: source, startPosition: position, upcoming: upcoming)
        }
    }

    static func play(_ o: SyncJSON) -> Play? {
        guard let item = item(o["item"]) else { return nil }
        let origin = o["item"]?["origin"]
        return Play(item: item, episode: episode(o["episode"], item: item, origin: origin), source: source(o["source"]), position: o["position"]?.doubleValue,
                    upcoming: list(o["upcoming"]).compactMap { episode($0, item: item, origin: origin) })
    }

    // MARK: Pages

    struct Place: Equatable {
        var tab: AppTab
        var route: Route?
        var query: String?
    }

    /// Nil for pages that are only about this device, such as its settings and downloads.
    static func place(tab: AppTab, route: Route?, query: String?) -> Message? {
        guard tab != .settings, tab != .activity else { return nil }
        var o: Message = ["t": .string("place"), "tab": .string(tab.rawValue)]
        if let query { o["query"] = .string(query) }
        guard let route else { return o }
        func screen(_ kind: String, _ more: Message) { o["screen"] = .object(more.merging(["kind": .string(kind)]) { a, _ in a }) }
        switch route {
        case .detail(let i): screen("detail", ["item": item(i)])
        case .person(let id, let name): screen("person", ["id": .integer(id), "name": .string(name)])
        case .collection(let id, let name): screen("collection", ["id": .integer(id), "name": .string(name)])
        case .addonCatalog(let addon, let type, let id, let title):
            screen("catalog", ["addonId": .string(addon), "type": .string(type), "id": .string(id), "name": .string(title)])
        case .movies(let id, let title):
            guard let id else { return ["t": .string("place"), "tab": .string("movies")] }
            screen("category", ["type": .string("movie"), "id": .string(id), "name": .string(title)])
        case .series(let id, let title):
            guard let id else { return ["t": .string("place"), "tab": .string("series")] }
            screen("category", ["type": .string("series"), "id": .string(id), "name": .string(title)])
        case .channels(let id, let title): screen("channels", ["id": .string(id), "name": .string(title)])
        case .guide: screen("guide", [:])
        case .recordings: screen("recordings", [:])
        case .calendar: screen("calendar", [:])
        case .radio: screen("radio", [:])
        case .tmdbList, .library, .settings, .torrents, .upNext, .pick, .mediaServer, .watchTogether: return nil
        }
        return o
    }

    static func place(_ message: Message) -> Place? { place(SyncJSON.object(message)) }

    /// Nil for a page this device can't show: then the TV stays where it is.
    static func place(_ o: SyncJSON) -> Place? {
        guard let tab = o["tab"]?.stringValue.flatMap(AppTab.init(rawValue:)) else { return nil }
        let query = o["query"]?.stringValue
        guard let s = o["screen"] else { return Place(tab: tab, query: query) }
        let name = s["name"]?.stringValue ?? "", id = s["id"]?.stringValue
        var route: Route?
        switch s["kind"]?.stringValue {
        case "detail": route = item(s["item"]).map { .detail($0) }
        case "person": route = s["id"]?.intValue.map { .person(id: $0, name: name) }
        case "collection": route = s["id"]?.intValue.map { .collection(id: $0, name: name) }
        case "catalog":
            if let id, let addon = s["addonId"]?.stringValue, let type = s["type"]?.stringValue,
               AddonManager.shared.catalogs.contains(where: { $0.addon.id == addon }) {
                route = .addonCatalog(addonID: addon, type: type, catalogID: id, title: name)
            }
        case "category": route = id.map { s["type"]?.stringValue == "series" ? .series(categoryID: $0, title: name) : .movies(categoryID: $0, title: name) }
        case "channels": route = id.map { .channels(categoryID: $0, title: name) }
        case "guide": route = .guide
        case "recordings": route = .recordings
        case "calendar": route = .calendar
        case "radio": route = .radio
        default: break
        }
        guard let route else { return nil }
        return Place(tab: tab, route: route, query: query)
    }

    // MARK: State

    static func state(_ s: RemoteState) -> Message {
        var o: Message = ["t": .string("state"), "arrows": .bool(s.arrows), "kids": .bool(s.kids), "clock": .bool(s.clock), "shake": .bool(s.shake)]
        if let v = s.tab { o["tab"] = .string(v.rawValue) }
        if let v = s.title { o["title"] = .string(v) }
        o["radio"] = .bool(s.radio)
        guard let p = s.player else { return o }
        var j: Message = ["title": .string(p.title), "live": .bool(p.live), "paused": .bool(p.paused), "buffering": .bool(p.buffering),
                          "position": .number(p.position), "duration": .number(p.duration), "next": .bool(p.next),
                          "audio": tracks(p.audio), "subtitles": tracks(p.subtitles)]
        if let v = p.subtitle { j["subtitle"] = .string(v) }
        if let v = p.poster { j["poster"] = .string(v.absoluteString) }
        if let v = p.item { j["item"] = item(v) }
        if let v = p.skip { j["skip"] = .string(v) }
        if let v = p.episode { j["episode"] = episode(v) }
        if let v = p.file { j["file"] = .string(v) }
        if let v = p.size { j["size"] = .number(Double(v)) }
        j["shares"] = .bool(p.shares)
        o["player"] = .object(j)
        return o
    }

    static func state(_ o: SyncJSON) -> RemoteState {
        var s = RemoteState(tab: o["tab"]?.stringValue.flatMap(AppTab.init(rawValue:)), title: o["title"]?.stringValue,
                            arrows: o["arrows"]?.boolValue ?? false, kids: o["kids"]?.boolValue ?? false, clock: o["clock"]?.boolValue ?? false,
                            shake: o["shake"]?.boolValue ?? false)
        if let p = o["player"] {
            let shown = Self.item(p["item"])
            s.player = RemotePlaying(title: p["title"]?.stringValue ?? "", subtitle: p["subtitle"]?.stringValue, poster: url(p["poster"]), item: shown,
                                     live: p["live"]?.boolValue ?? false, paused: p["paused"]?.boolValue ?? false, buffering: p["buffering"]?.boolValue ?? false,
                                     position: p["position"]?.doubleValue ?? 0, duration: p["duration"]?.doubleValue ?? 0, next: p["next"]?.boolValue ?? false,
                                     skip: p["skip"]?.stringValue, audio: tracks(p["audio"]), subtitles: tracks(p["subtitles"]),
                                     episode: shown.flatMap { episode(p["episode"], item: $0, origin: p["item"]?["origin"]) },
                                     file: p["file"]?.stringValue, size: p["size"]?.int64Value, shares: p["shares"]?.boolValue ?? false)
        }
        s.radio = o["radio"]?.boolValue ?? false
        return s
    }

    private static func tracks(_ list: [RemoteTrack]) -> SyncJSON {
        .array(list.map {
            var o: Message = ["id": .integer($0.id), "name": .string($0.name), "on": .bool($0.on)]
            if let v = $0.lang { o["lang"] = .string(v) }
            if $0.text { o["text"] = .bool(true) }
            return .object(o)
        })
    }

    private static func tracks(_ v: SyncJSON?) -> [RemoteTrack] {
        list(v).compactMap { t in t["id"]?.intValue.map { RemoteTrack(id: $0, name: t["name"]?.stringValue ?? "", on: t["on"]?.boolValue ?? false,
                                                                                lang: t["lang"]?.stringValue, text: t["text"]?.boolValue ?? false) } }
    }
}
