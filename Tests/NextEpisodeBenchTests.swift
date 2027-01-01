import XCTest
@testable import StreamForge

/// Plays two episodes with the real player and measures the gap between them. Needs scripts/nextbench. Only on the bench branch.
@MainActor
final class NextEpisodeBenchTests: XCTestCase {
    private func get(_ address: String, _ body: String? = nil) async throws -> Any {
        var r = URLRequest(url: URL(string: address)!)
        if let body { r.httpMethod = "POST"; r.httpBody = Data(body.utf8); r.setValue("application/json", forHTTPHeaderField: "Content-Type") }
        return try JSONSerialization.jsonObject(with: try await URLSession.shared.data(for: r).0)
    }
    private func until(_ seconds: Double, _ what: () -> Bool) async -> Date? {
        let end = Date().addingTimeInterval(seconds)
        while Date() < end {
            if what() { return Date() }
            try? await Task.sleep(nanoseconds: 15_000_000)
        }
        return nil
    }
    private let site = "http://127.0.0.1:8098"

    private func run(_ name: String, _ show: String, press: Bool = false) async throws {
        let item = MediaItem(id: show, type: .series, title: show, imdbID: show, origin: .tmdb(id: 0))
        let episodes = (1...2).map { EpisodeRef(id: "\(show):1:\($0)", season: 1, episode: $0, title: "E\($0)") }
        let sources = SourcesModel(item: item, episode: episodes[0])
        await sources.load()
        guard let first = sources.bestSource else { print("NEXT \(name): no source"); return }
        let model = PlayerModel(request: PlaybackRequest(item: item, episode: episodes[0], source: first, upcoming: [episodes[1]]))
        model.start()
        defer { model.stop() }
        guard await until(30, { model.hasStarted && model.position > 1 }) != nil else { print("NEXT \(name): the first one doesn't start: \(model.errorText ?? model.statusText ?? "")"); return }
        model.seek(to: 24)
        _ = await until(40) { model.position >= (press ? 36 : 43) && model.position < 46 }
        // What had been asked for and loaded by then.
        let log = (try await get(site + "/log") as? [[String: Any]] ?? []).filter { ($0["path"] as? String ?? "").contains("\(show)") }
        let asked = log.filter { ($0["path"] as? String ?? "").hasSuffix("\(show):1:2.json") }.count
        let loaded = log.filter { ($0["path"] as? String ?? "").contains("/video/\(show)/2/") }.compactMap { $0["sent"] as? Int }.reduce(0, +)
        let torrents = (try? await get("http://127.0.0.1:8095/torrents", #"{"action":"list"}"#)) as? [[String: Any]] ?? []
        let peers = torrents.map { "\(($0["hash"] as? String ?? "").prefix(4)) \((($0["bytes_read_useful_data"] as? Int) ?? 0) / 1_000_000) MB" }.joined(separator: ", ")
        var over: Date?
        if press { model.playNextEpisode(); over = Date() } else {
            over = await until(20) { model.ended || model.request.episode == episodes[1] || model.position >= model.duration - 0.06 }
        }
        var note = ""
        func moving() -> Bool { model.request.episode == episodes[1] && model.hasStarted && model.position > 0.3 && model.position < 20 }
        let began = Date()
        var pausedSince: Date?
        var on: Date?
        while on == nil, Date().timeIntervalSince(began) < 40, model.errorText == nil {
            on = await until(0.5, moving)
            if model.request.episode == episodes[1], model.isPaused, model.duration > 0, !model.hasStarted {
                if pausedSince == nil { pausedSince = Date() }
                if Date().timeIntervalSince(pausedSince!) > 4 { note = ", STARTED PAUSED (4 s of the wait)"; model.setPausedByUser(false); pausedSince = Date().addingTimeInterval(100) }
            } else if pausedSince.map({ $0 < Date() }) == true { pausedSince = nil }
        }
        let wait = on.flatMap { on in over.map { String(format: "%.2f s", on.timeIntervalSince($0) - 0.3) } } ?? "never (\(model.errorText ?? "no error"))"
        let at = model.position
        try? await Task.sleep(nanoseconds: 3_000_000_000)
        let asked2 = (try await get(site + "/log") as? [[String: Any]] ?? []).filter { ($0["path"] as? String ?? "").hasSuffix("\(show):1:2.json") }.count
        print("NEXT \(name): wait \(wait)\(note); before the end: looked \(asked)x, loaded \(loaded / 1_000_000) MB, torrents [\(peers)]; looked \(asked2)x in all; 3 s later at \(String(format: "%.1f", model.position - at)) s more, buffering \(model.isBuffering), saved \(LibraryStore.shared.progress(for: item, episode: episodes[1])?.position ?? -1)")
    }

    func testBench() async throws {
        guard (try? await get(site + "/log")) != nil else { throw XCTSkip("no bench") }
        try await AddonManager.shared.install(from: site + "/addon/manifest.json")
        AppSettings.shared.values.remoteTorrServerURL = "http://127.0.0.1:8095"
        AppSettings.shared.values.autoplayNext = true
        try await run("film host, plays to the end", "tt100")
        try await run("film host, Play Now pressed", "tt101", press: true)
        try await run("expired link", "tt500")
        try await run("torrent, same pack", "tt200")
        try await run("torrent, another one", "tt300")
        try await run("film host, then only a torrent", "tt400")
        AppSettings.shared.values.autoplayNext = false
        try await run("autoplay off", "tt102", press: true)
        AppSettings.shared.values.autoplayNext = true
    }
}
