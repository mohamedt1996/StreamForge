import Foundation
import Observation

/// One line of the check: what was found, and what to do about it.
struct CheckLine: Identifiable, Equatable {
    enum State { case running, good, weak, bad, unused }
    var id: String
    var title: String
    var state = State.running
    var found: String?
    var fix: String?
}

/// What a torrent that won't play looks like after a few seconds of trying.
struct TorrentLook {
    var hasFiles: Bool
    var peers: Int
    var bytesPerSecond: Double
    var neededPerSecond: Double?
}

/// "Is everything working?": looks at each part StreamForge needs, and says what to do about the ones that don't answer.
@MainActor
@Observable
final class SelfCheck {
    private(set) var lines: [CheckLine] = []
    private(set) var isRunning = false
    /// The speed test downloads 27 MB: on mobile data only when asked.
    private(set) var speedSkipped = false
    @ObservationIgnored private let torrent: TorrentSource?
    @ObservationIgnored private let minutes: Int?

    init(torrent: TorrentSource? = nil, minutes: Int? = nil) {
        self.torrent = torrent
        self.minutes = minutes
    }

    var problems: Int { lines.filter { $0.state == .bad || $0.state == .weak }.count }

    private static let parts = [("internet", "Internet"), ("server", "Your Dispatcharr server"), ("away", "Channels without your server"), ("addons", "Addons"), ("engine", "Torrent engine"),
                                ("tmdb", "Artwork and details"), ("sync", "Sync server"), ("space", "Free space"), ("speed", "Connection speed")]

    func run() async {
        isRunning = true
        speedSkipped = false
        // The torrent that stopped comes first: that is the question being asked.
        lines = (torrent == nil ? [] : [CheckLine(id: "torrent", title: "This torrent")]) + Self.parts.map { CheckLine(id: $0.0, title: $0.1) }
        await withTaskGroup(of: Void.self) { group in
            group.addTask { await self.put(self.internet()) }
            group.addTask { await self.put(self.server()) }
            group.addTask { await self.put(self.away()) }
            group.addTask { await self.put(self.addons()) }
            group.addTask { await self.put(self.tmdb()) }
            group.addTask { await self.put(self.sync()) }
            group.addTask { await self.put(self.space()) }
            group.addTask {
                await self.put(self.engine())
                if let torrent = self.torrent { await self.put(self.look(at: torrent)) }
            }
        }
        // On its own at the end: it would slow the others down.
        if Task.isCancelled { return }
        if state("internet") == .bad {
            put(line("speed", .unused, "Not tested, because the internet didn't answer.".localizedUI))
        } else if NetworkStatus.shared.isExpensive || NetworkStatus.shared.isConstrained {
            speedSkipped = true
            put(line("speed", .unused, "Not tested on mobile data. The test downloads about 27 MB.".localizedUI))
        } else {
            await speed()
        }
        isRunning = false
    }

    func speed() async {
        speedSkipped = false
        put(line("speed", .running, nil))
        put(Self.speedLine(await StartEstimator.shared.runSpeedTest()))
    }

    private func state(_ id: String) -> CheckLine.State? { lines.first { $0.id == id }?.state }

    private func put(_ line: CheckLine) {
        guard let i = lines.firstIndex(where: { $0.id == line.id }) else { return }
        var line = line
        line.title = lines[i].title
        lines[i] = line
    }

    private func line(_ id: String, _ state: CheckLine.State, _ found: String?, _ fix: String? = nil) -> CheckLine {
        CheckLine(id: id, title: "", state: state, found: found, fix: fix)
    }

    private static func text(_ format: String, _ values: CVarArg...) -> String { String(format: format.localizedUI, arguments: values) }

    // MARK: The parts

    private func internet() async -> CheckLine {
        let began = Date()
        guard let url = URL(string: "https://speed.cloudflare.com/__down?bytes=1000"), (try? await HTTPClient.shared.data(url, timeout: 8)) != nil else {
            return line("internet", .bad, "No answer".localizedUI, "Check the Wi-Fi or cable of this device, and restart the router if other devices have no internet either.")
        }
        return line("internet", .good, Self.text("Answers in %@ ms", String(Int(Date().timeIntervalSince(began) * 1000))))
    }

    private func server() async -> CheckLine {
        let store = DispatcharrStore.shared
        guard let client = store.client else { return line("server", .unused, "Not set up".localizedUI) }
        let host = URL(string: client.server.baseURL)?.host ?? client.server.baseURL
        let began = Date()
        do {
            _ = try await client.liveCategories()
        } catch {
            return Self.serverProblem(error, host: host)
        }
        if store.channels.isEmpty && store.movieItems.isEmpty {
            return line("server", .weak, "It answers, but this account has no channels or movies.".localizedUI,
                        "Give your user a channel profile in Dispatcharr, or refresh the playlist there.")
        }
        return line("server", .good, Self.text("%@ channels, %@ movies, %@ series", String(store.channels.count), String(store.movieItems.count), String(store.seriesItems.count))
            + " · \(Int(Date().timeIntervalSince(began) * 1000)) ms")
    }

    /// Whether channels play while the home server can't be reached.
    private func away() -> CheckLine {
        guard let server = DispatcharrStore.shared.activeServer else { return line("away", .unused, "Not set up".localizedUI) }
        guard ChannelAddresses.isPlaylist(server) else {
            return line("away", .unused, "These channels come through Dispatcharr, so they need your server.".localizedUI)
        }
        let saved = ChannelAddresses.shared.count(server.id)
        if saved > 0 { return line("away", .good, Self.text("%@ channels saved on this device", String(saved))) }
        return line("away", .weak, "No channels are saved on this device.".localizedUI,
                    "Update your sync server, then open StreamForge once at home or with Tailscale connected. Channels with an address on your home network always need the server.")
    }

    private func addons() async -> CheckLine {
        let on = AddonManager.shared.enabled
        if on.isEmpty { return line("addons", .weak, "No addons are on".localizedUI, "Add or turn on an addon in Settings > Stremio Addons to find streams.") }
        let silent = await withTaskGroup(of: String?.self) { group in
            for addon in on {
                let url = addon.manifestURL, name = addon.manifest.name
                group.addTask { (try? await HTTPClient.shared.data(url, timeout: 12)) == nil ? name : nil }
            }
            var names: [String] = []
            for await name in group { if let name { names.append(name) } }
            return names.sorted()
        }
        if silent.isEmpty { return line("addons", .good, Self.text("All %@ answer", String(on.count))) }
        return line("addons", silent.count == on.count ? .bad : .weak, Self.text("No answer from %@", silent.joined(separator: ", ")),
                    "Addons run on other people's servers and are sometimes down for a while. If it stays silent, install it again from its own page.")
    }

    private func engine() async -> CheckLine {
        let engine = TorrentEngine.shared
        guard engine.baseURL != nil else {
            return line("engine", .unused, "Not set up".localizedUI, torrent == nil ? nil : "Set a TorrServer address in Settings > Torrent Streaming.")
        }
        let health = await engine.ensureRunning()
        if health.reachable {
            let version = await engine.serverVersion().map { String($0.prefix(30)) }
            return line("engine", .good, [(health.restarted ? "It had stopped and was started again" : "Running").localizedUI, version].compactMap { $0 }.joined(separator: " · "))
        }
        return line("engine", .bad, engine.lastError ?? "No answer".localizedUI, engine.mode == .embedded
            ? "Close StreamForge completely and open it again. If that doesn't help, restart the device."
            : "Check that your TorrServer is on, and its address in Settings > Torrent Streaming.")
    }

    private func look(at source: TorrentSource) async -> CheckLine {
        guard state("engine") == .good else {
            return line("torrent", .bad, "The torrent engine isn't running, so nothing can be downloaded.".localizedUI, "See \"Torrent engine\" below.")
        }
        let engine = TorrentEngine.shared
        do {
            var status = try await engine.add(source)
            let hash = status.hash.isEmpty ? source.infoHash : status.hash
            var best = status.downloadSpeed
            // Peers need a moment to be found.
            for _ in 0..<15 where !status.hasMetadata {
                try await Task.sleep(nanoseconds: 1_000_000_000)
                status = try await engine.status(hash)
                put(line("torrent", .running, Self.text("%@ peers", String(status.activePeers))))
            }
            if status.hasMetadata {
                // The engine only downloads what somebody reads, so read a little of it.
                let headers = engine.playbackHeaders
                let reader = Task {
                    guard let url = try? await engine.resolve(source, progress: { _ in }).url else { return }
                    var request = URLRequest(url: url)
                    for (name, value) in headers { request.setValue(value, forHTTPHeaderField: name) }
                    await Self.drain(request)
                }
                defer { reader.cancel() }
                var good = 0
                for _ in 0..<14 {
                    try await Task.sleep(nanoseconds: 1_000_000_000)
                    status = try await engine.status(hash)
                    best = max(best, status.downloadSpeed)
                    put(line("torrent", .running, Self.text("%@ peers", String(status.activePeers)) + " · " + Self.rate(best)))
                    if best > 3_000_000 { good += 1; if good >= 2 { break } }
                }
            }
            let file = source.fileIdx.flatMap { i in status.files.first { $0.id == i + 1 } } ?? status.files.filter(\.isVideo).max { $0.length < $1.length }
            let length = Double(file?.length ?? 0)
            let seconds = Double(minutes.flatMap { $0 > 0 ? $0 : nil } ?? 100) * 60
            return Self.torrentLine(TorrentLook(hasFiles: status.hasMetadata, peers: status.activePeers, bytesPerSecond: best, neededPerSecond: length > 0 ? length / seconds : nil))
        } catch {
            return line("torrent", .bad, error.localizedDescription, "Choose another source, one with more seeders.")
        }
    }

    /// Reads and throws away, until cancelled.
    nonisolated private static func drain(_ request: URLRequest) async {
        let session = URLSession(configuration: .ephemeral)
        defer { session.invalidateAndCancel() }
        guard let (bytes, _) = try? await session.bytes(for: request) else { return }
        do { for try await _ in bytes { if Task.isCancelled { return } } } catch {}
    }

    private func tmdb() async -> CheckLine {
        let tmdb = MetadataService.shared.tmdb
        guard tmdb.isConfigured else { return line("tmdb", .unused, "No TMDB key".localizedUI, "With a free TMDB key you get better artwork, trailers and the release calendar.") }
        do {
            _ = try await tmdb.trending(.movie)
            return line("tmdb", .good, "TMDB answers".localizedUI)
        } catch HTTPError.unauthorized {
            return line("tmdb", .bad, "TMDB refused the key".localizedUI, "Check the TMDB key in Settings > Metadata.")
        } catch {
            return line("tmdb", .weak, "TMDB has a problem right now".localizedUI, "Nothing to do here. Artwork comes back by itself.")
        }
    }

    private func sync() async -> CheckLine {
        let sync = ServerSync.shared
        guard sync.isSignedIn, let url = URL(string: sync.serverURL) else { return line("sync", .unused, "Not set up".localizedUI) }
        do {
            _ = try await HTTPClient.shared.data(url.appendingPathComponent("healthz"), timeout: 8)
        } catch HTTPError.transport {
            return line("sync", .bad, Self.text("Can't reach %@", url.host ?? sync.serverURL), HomeServer.isHome(sync.serverURL) ? HomeServer.help : "Check that your sync server is on. Changes made here are kept and sent when it is back.")
        } catch {}
        return line("sync", .good, url.host)
    }

    private func space() async -> CheckLine {
        #if os(tvOS)
        let key = URLResourceKey.volumeAvailableCapacityKey
        let free = (try? FileStore.directory.resourceValues(forKeys: [key]))?.volumeAvailableCapacity.map(Int64.init)
        #else
        let key = URLResourceKey.volumeAvailableCapacityForImportantUsageKey
        let free = (try? FileStore.directory.resourceValues(forKeys: [key]))?.volumeAvailableCapacityForImportantUsage
        #endif
        guard let free else { return line("space", .unused, nil) }
        let text = Self.text("%@ free", ByteCountFormatter.string(fromByteCount: free, countStyle: .file))
        if free > 700_000_000 { return line("space", .good, text) }
        return line("space", free < 200_000_000 ? .bad : .weak, text, "Delete downloads or apps you don't use.")
    }

    // MARK: What it means

    nonisolated static func rate(_ bytesPerSecond: Double) -> String {
        bytesPerSecond >= 1_000_000 ? String(format: "%.1f MB/s", bytesPerSecond / 1e6) : "\(Int(bytesPerSecond / 1000)) KB/s"
    }

    nonisolated static func isLocal(_ host: String) -> Bool {
        if host.hasSuffix(".local") || !host.contains(".") || host.hasPrefix("192.168.") || host.hasPrefix("10.") || host.hasPrefix("127.") { return true }
        let parts = host.split(separator: ".").compactMap { Int($0) }
        return parts.count == 4 && parts[0] == 172 && (16...31).contains(parts[1])
    }

    static func serverProblem(_ error: Error, host: String) -> CheckLine {
        func bad(_ found: String, _ fix: String) -> CheckLine { CheckLine(id: "server", title: "", state: .bad, found: found, fix: fix) }
        switch error {
        case HTTPError.unauthorized: return bad("It refused the username or password".localizedUI, "Sign in again in Settings > Dispatcharr.")
        case HTTPError.status(let code, _): return bad(text("It answered with error %@", String(code)), "The server is on but has a problem. Restart Dispatcharr, or ask whoever runs it.")
        case HTTPError.decoding: return bad(error.localizedDescription, "The server is on but has a problem. Restart Dispatcharr, or ask whoever runs it.")
        default:
            return bad(text("Can't reach %@", host), isLocal(host)
                ? "This address only works on your home network. Check that this device is on the same Wi-Fi and that the server is on."
                : "Check that the server is on and that its address is right.")
        }
    }

    static func torrentLine(_ t: TorrentLook) -> CheckLine {
        func line(_ state: CheckLine.State, _ found: String, _ fix: String) -> CheckLine { CheckLine(id: "torrent", title: "", state: state, found: found, fix: fix) }
        let peers = text("%@ peers", String(t.peers))
        let speed = peers + " · " + rate(t.bytesPerSecond)
        if t.peers == 0 { return line(.bad, "Nobody is sharing it right now".localizedUI, "Choose another source, one with more seeders.") }
        if !t.hasFiles { return line(.bad, "The others sharing it don't answer".localizedUI + " · " + peers, "Choose another source, one with more seeders.") }
        if t.bytesPerSecond < 30_000 {
            return line(.bad, "Nothing arrives".localizedUI + " · " + speed, "Choose another source. If no torrent downloads, your network or DNS may be blocking torrents.")
        }
        if let needed = t.neededPerSecond, t.bytesPerSecond < needed * 1.1 {
            return line(.weak, "Too slow for this file".localizedUI + " · " + speed + " · " + text("needs %@", rate(needed)),
                        "Choose a smaller file, such as 1080p instead of 4K, or one with more seeders.")
        }
        return line(.good, "It downloads fine now".localizedUI + " · " + speed, "Close this and press Try again.")
    }

    static func speedLine(_ bytesPerSecond: Double?) -> CheckLine {
        func line(_ state: CheckLine.State, _ found: String, _ fix: String?) -> CheckLine { CheckLine(id: "speed", title: "", state: state, found: found, fix: fix) }
        guard let bytesPerSecond else { return line(.weak, "The test didn't finish".localizedUI, "Try again in a minute.") }
        let mbit = bytesPerSecond * 8 / 1e6
        let speed = String(format: "%.0f Mbit/s", mbit) + " · "
        if mbit >= 25 { return line(.good, speed + "enough for 4K".localizedUI, nil) }
        if mbit >= 8 { return line(.good, speed + "enough for HD, tight for 4K".localizedUI, nil) }
        return line(.weak, speed + "slow for HD".localizedUI, "Move closer to the router, use a cable, or choose 720p sources.")
    }
}
