import Foundation

/// How a live channel is opened: at its address, or through a list of the app's own with one quality of it.
struct LivePlan: Sendable {
    var address: String
    /// What the channel handed out when its list was read.
    var headers: [String: String] = [:]
    /// What its playlist says that it must be asked with.
    var own: [String: String] = [:]
    /// What the player gets instead of the address, see `HLSMaster`.
    var list: String?
    /// Found without asking the home server. When it fails, the server may know a newer address.
    var fromMemory = false
    var master: HLSMaster?
    var index = 0
    var slow = false
    /// The playlist channel, as the app numbers it.
    var channel: Int?
    /// Everything the channel offers, opened by the player itself: the app's own list didn't work. What to take then, in bits per second.
    var whole = false
    /// Copy protected in every quality that was looked at: the player can't open that by any way.
    var isLocked = false
    /// The second quality tried.
    var isSecond = false
    var limit: Double?

    /// The request headers to open it with.
    var sent: [String: String] {
        var all = own.merging(headers) { $1 }
        // The newer pass first: that one counts.
        if let pass = headers["Cookie"], let mine = own["Cookie"] { all["Cookie"] = pass + "; " + mine }
        return all
    }
}

/// Finds out what a playlist channel offers before the player opens it. See `HLSMaster` for why.
enum LiveTuner {
    /// Only for the lists the app writes itself, which are files that point to the network.
    static let listOptions = "protocol_whitelist=[file,crypto,data,http,https,tcp,tls,httpproxy],http_multiple=0"
    /// Until a connection's speed is known: enough for 720p.
    private static let careful = 4_000_000.0

    @MainActor static var adapts: Bool { !AppSettings.shared.values.bestLiveQuality }

    /// - Parameters:
    ///   - channel: as the app numbers it, also those of other sources.
    ///   - url: its saved address (`ChannelAddresses`), or the one on the sync server to ask for the address of today.
    ///   - tile: one of several channels on screen.
    ///
    /// Dispatcharr's channels are one stream each and come back unchanged.
    @MainActor
    static func plan(channel: Int?, url: URL, tile: Bool = false) async throws -> LivePlan {
        guard let source = channel.flatMap({ DispatcharrStore.shared.liveSource($0) }), ChannelAddresses.isPlaylist(source.server) else {
            return LivePlan(address: url.absoluteString)
        }
        let settings = AppSettings.shared.values
        let link = NetworkStatus.shared.liveLink
        let own = source.client.liveHeaders(source.id)
        let look = Look(agent: agent, own: own, language: settings.preferredAudioLanguage, best: settings.bestLiveQuality, link: link, tile: tile, channel: channel)
        let saved = source.client.savedURL(source.id)?.absoluteString
        var plan = try await look.plan(url, home: source.client.liveURL(source.id), saved: saved, canAsk: !ServerSync.shared.homeUnreachable)
        plan.channel = channel
        plan.own = own
        return plan
    }

    @MainActor private static var agent: String { AppSettings.shared.values.customUserAgent.nilIfEmpty ?? "StreamForge/1.0 (mpv)" }

    // MARK: When it doesn't open

    /// Why the channel in `plan` doesn't start.
    @MainActor
    static func why(_ plan: LivePlan) async -> LiveCheck.Finding { await LiveCheck.look(plan, agent: agent) }

    /// The way to go when the app's own list didn't open: another quality that does send video, or else the channel's
    /// address as it is, so that a channel never plays less than it would without the app's list.
    @MainActor
    static func another(_ plan: LivePlan) async -> (LivePlan, LiveCheck.Finding) {
        let settings = AppSettings.shared.values
        let link = NetworkStatus.shared.liveLink, agent = self.agent
        // One that sends video and still doesn't open: the list is what the player can't handle.
        let spares = plan.isSecond ? [] : plan.master?.instead(of: plan.index) ?? []
        async let candidate = LiveCheck.firstFine(plan, spares, agent: agent)
        let finding = await LiveCheck.look(plan, agent: agent)
        var isLocked = false
        if finding.answer != .fine {
            let others = await candidate
            isLocked = finding.answer == .locked && others.locked
            if let index = others.index, var master = plan.master {
                master.broken.insert(plan.index)
                Broken.note(plan)
                var next = plan
                next.master = master
                next.isSecond = true
                if let next = change(next, to: index) { return (next, finding) }
            }
        }
        var next = plan
        next.isLocked = isLocked
        next.list = nil
        next.headers = [:]
        next.whole = true
        next.limit = expected(link, far: plan.slow, best: settings.bestLiveQuality).map { $0 / HLSMaster.room }
        return (next, finding)
    }

    /// The player plays what it was given: a channel that needs its whole address gets that at once next time.
    static func worked(_ plan: LivePlan) {
        if plan.whole { Broken.noteList(plan) }
    }

    /// This quality showed nothing.
    static func failed(_ plan: LivePlan) {
        if plan.list != nil, plan.master != nil { Broken.note(plan) }
    }

    /// What didn't open in the last hour.
    private enum Broken {
        private static let lock = NSLock()
        private static var qualities: [Int: [Int: Date]] = [:]
        private static var lists: [Int: Date] = [:]

        static func note(_ plan: LivePlan) {
            guard let channel = plan.channel, let master = plan.master, master.variants.indices.contains(plan.index) else { return }
            lock.withLock { qualities[channel, default: [:]][master.variants[plan.index].bandwidth] = Date() }
        }

        static func noteList(_ plan: LivePlan) {
            guard let channel = plan.channel else { return }
            lock.withLock { lists[channel] = Date() }
        }

        static func list(_ channel: Int) -> Bool { lock.withLock { isRecent(lists[channel]) } }

        static func mark(_ master: inout HLSMaster, _ channel: Int) {
            let known = lock.withLock { qualities[channel] ?? [:] }
            master.broken = Set(master.variants.indices.filter { isRecent(known[master.variants[$0].bandwidth]) })
        }

        private static func isRecent(_ date: Date?) -> Bool { date.map { Date().timeIntervalSince($0) < 3600 } ?? false }
    }

    /// The same channel in another quality.
    @MainActor
    static func change(_ plan: LivePlan, to index: Int) -> LivePlan? {
        guard let master = plan.master, master.variants.indices.contains(index) else { return nil }
        var next = plan
        next.index = index
        next.list = master.only(index, language: AppSettings.shared.values.preferredAudioLanguage, slow: plan.slow)
        return next
    }

    private struct Look: Sendable {
        var agent: String
        var own: [String: String]
        var language: String
        var best: Bool
        var link: String
        var tile: Bool
        var channel: Int?

        func plan(_ url: URL, home: URL?, saved: String?, canAsk: Bool) async throws -> LivePlan {
            let began = Date()
            if url == home {
                if let now = try await ask(url, saved: saved) {
                    return await read(now, saved: false, began: began) ?? LivePlan(address: now)
                }
                guard let saved else { return LivePlan(address: url.absoluteString) }
                return await read(saved, saved: true, began: began) ?? LivePlan(address: saved, fromMemory: true)
            }
            let address = url.absoluteString
            if let plan = await read(address, saved: true, began: began) { return plan }
            // The saved address didn't answer: the server may know a newer one.
            if canAsk, let home, let newer = try await ask(home, saved: address), newer != address {
                return await read(newer, saved: false, began: began) ?? LivePlan(address: newer)
            }
            return LivePlan(address: address, fromMemory: true)
        }

        /// Nil when the address didn't answer.
        private func read(_ address: String, saved: Bool, began: Date) async -> LivePlan? {
            var plan = LivePlan(address: address, fromMemory: saved)
            guard HLSMaster.mayBeList(address), !Streams.known(address), let url = URL(string: address) else { return plan }
            guard let page = await open(url) else { return nil }
            switch page.text.flatMap({ HLSMaster.parse($0, base: page.url) }) {
            case nil:
                Streams.note(address)
            case .single:
                plan.headers = page.headers
                plan.list = HLSMaster.wrap(page.url.absoluteString)
            case .master(var master):
                let far = Date().timeIntervalSince(began) > 0.6
                var speed = LiveTuner.expected(link, far: far, best: best)
                if tile { speed = min(speed ?? LiveTuner.careful, LiveTuner.careful) }
                if let channel {
                    if Broken.list(channel) {
                        plan.whole = true
                        plan.limit = speed.map { $0 / HLSMaster.room }
                        return plan
                    }
                    Broken.mark(&master, channel)
                }
                plan.headers = page.headers
                plan.master = master
                plan.slow = far || speed.map { $0 <= LiveTuner.careful } ?? false
                plan.index = master.choose(speed)
                plan.list = master.only(plan.index, language: language, slow: plan.slow)
            }
            return plan
        }

        /// The channel's own address, from the sync server. Nil when it answers something else. Without a
        /// saved address to fall back on there is time to wait, and nothing to play when it can't be reached.
        private func ask(_ home: URL, saved: String?) async throws -> String? {
            var request = URLRequest(url: home)
            request.timeoutInterval = saved == nil ? 20 : 5
            do {
                let (_, response) = try await HTTPClient.shared.session.data(for: request, delegate: StayHere())
                guard let http = response as? HTTPURLResponse, (300..<400).contains(http.statusCode),
                      let to = http.value(forHTTPHeaderField: "Location") else { return nil }
                return URL(string: to, relativeTo: home)?.absoluteString ?? to
            } catch {
                try Task.checkCancellation()
                if saved == nil { throw HTTPError.transport("The channel stopped responding.") }
                return nil
            }
        }

        private struct Page { var url: URL; var text: String?; var headers: [String: String] = [:] }

        /// Nil when nothing usable answered. A page without text is something else than a list.
        private func open(_ url: URL) async -> Page? {
            let config = URLSessionConfiguration.ephemeral
            config.timeoutIntervalForRequest = 8
            config.timeoutIntervalForResource = 12
            config.requestCachePolicy = .reloadIgnoringLocalCacheData
            ControlD.cover(config)
            let session = URLSession(configuration: config)
            defer { session.invalidateAndCancel() }
            var request = URLRequest(url: url)
            request.setValue(agent, forHTTPHeaderField: "User-Agent")
            for (name, value) in own { request.setValue(value, forHTTPHeaderField: name) }
            do {
                let (bytes, response) = try await session.bytes(for: request)
                guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode), let at = http.url else { return nil }
                let type = (http.value(forHTTPHeaderField: "Content-Type") ?? "").lowercased()
                if type.hasPrefix("video/") || type.hasPrefix("audio/"), !type.contains("mpegurl") { return Page(url: at) }
                var data: [UInt8] = []
                var line: [UInt8] = []
                for try await byte in bytes {
                    data.append(byte)
                    if data.count == 7 {
                        let head = data.starts(with: [0xEF, 0xBB, 0xBF]) ? Array(data.dropFirst(3)) : data
                        if !head.starts(with: Array("#EXT".utf8)) { return Page(url: at) }
                    }
                    if byte == 0x0A {
                        // One stream's list: the player reads the rest itself.
                        if line.starts(with: Array("#EXTINF".utf8)) || line.starts(with: Array("#EXT-X-TARGETDURATION".utf8)) { break }
                        line.removeAll(keepingCapacity: true)
                    } else {
                        line.append(byte)
                    }
                    if data.count >= 512 * 1024 { break }
                }
                // Some channels hand out their pass here, as a cookie.
                let cookies = config.httpCookieStorage?.cookies(for: at) ?? []
                return Page(url: at, text: String(decoding: data, as: UTF8.self),
                            headers: cookies.isEmpty ? [:] : HTTPCookie.requestHeaderFields(with: cookies))
            } catch {
                return nil
            }
        }
    }

    /// Addresses that turned out to be no list, so they aren't opened twice again.
    private enum Streams {
        private static let lock = NSLock()
        private static var all: Set<String> = []

        static func known(_ address: String) -> Bool { lock.withLock { all.contains(address) } }
        static func note(_ address: String) { lock.withLock { _ = all.insert(address) } }
    }

    /// The server's answer is where to go, not what is there.
    private final class StayHere: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest) async -> URLRequest? { nil }
    }

    // MARK: The app's own lists

    /// Writes a list for the player and returns its path.
    static func write(_ list: String) -> String? {
        let files = FileManager.default
        let folder = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("live-lists", isDirectory: true)
        try? files.createDirectory(at: folder, withIntermediateDirectories: true)
        // The player reads a list once, when it opens it.
        for old in (try? files.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.contentModificationDateKey])) ?? [] {
            let date = (try? old.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate ?? .distantPast
            if Date().timeIntervalSince(date) > 600 { try? files.removeItem(at: old) }
        }
        let file = folder.appendingPathComponent("\(UUID().uuidString).m3u8")
        guard (try? Data(list.utf8).write(to: file)) != nil else { return nil }
        return file.path
    }

    // MARK: Speed

    /// Bits per second, learned on this kind of connection within half a day; nil when there's no reason for care.
    private static func expected(_ link: String, far: Bool, best: Bool) -> Double? {
        if best { return nil }
        if let known = remembered(link) { return known }
        return far || link.hasPrefix("cellular") || link.hasSuffix("-vpn") ? careful : nil
    }

    private static func remembered(_ link: String) -> Double? {
        guard let saved = UserDefaults.standard.array(forKey: "live.speed.\(link)") as? [Double], saved.count == 2, saved[0] > 0,
              (0...(12 * 3600)).contains(Date().timeIntervalSince1970 - saved[1]) else { return nil }
        return saved[0]
    }

    /// `isLimit`: the connection gave no more than this. Otherwise it only shows what is possible at least.
    @MainActor
    static func learn(_ speed: Double, isLimit: Bool) {
        let link = NetworkStatus.shared.liveLink
        if !isLimit, (remembered(link) ?? 0) >= speed { return }
        UserDefaults.standard.set([speed, Date().timeIntervalSince1970], forKey: "live.speed.\(link)")
    }
}
