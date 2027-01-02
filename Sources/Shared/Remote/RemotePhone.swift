#if os(iOS)
import Foundation
import Network
import Observation

/// iPhone and iPad: finds TVs that have StreamForge open, and is their remote (docs/REMOTE.md).
@MainActor
@Observable
final class RemotePhone {
    static let shared = RemotePhone()

    struct TV: Identifiable, Hashable {
        var id: String
        var name: String
        var endpoint: NWEndpoint
        /// Only its address or its name on the network is known; it is asked for its id before connecting.
        var isUnknown: Bool { id.hasPrefix("?") }
    }

    /// Numbers to compare; `confirmed` is this side's yes, `allowed` the TV's.
    struct Pairing {
        var tv: TV
        var code: String
        var key: Data
        var confirmed = false
        var allowed = false
    }

    private(set) var tvs: [TV] = []
    /// Name of the TV this phone controls.
    private(set) var connected: String?
    private(set) var connecting: String?
    private(set) var pairing: Pairing?
    private(set) var error: String?
    /// iOS doesn't let the app look around on this network.
    private(set) var denied = false
    private(set) var state = RemoteState()
    /// When `state` arrived, to count the position on until the next one.
    private(set) var stateAt = Date()
    private(set) var paired: [RemotePairs.Device] = []
    /// Where the TV's film is, while somebody follows it (`followFilm`).
    @ObservationIgnored private(set) var clock = FilmClock()
    @ObservationIgnored private var followers = 0
    @ObservationIgnored private var asking: Task<Void, Never>?
    var note: String?
    /// The remote's own screen is open.
    var isOpen = false
    /// The TV shows the page this phone shows.
    var follow = UserDefaults.standard.object(forKey: "remote.follow") as? Bool ?? true {
        didSet {
            UserDefaults.standard.set(follow, forKey: "remote.follow")
            showPage()
        }
    }

    @ObservationIgnored private let pairs = RemotePairs(store: "remote.tvs")
    @ObservationIgnored private var link: RemoteLink?
    @ObservationIgnored private var session: Task<Void, Never>?
    @ObservationIgnored private var pinger: Task<Void, Never>?
    @ObservationIgnored private var browser: NWBrowser?
    @ObservationIgnored private var sweeper: Task<Void, Never>?
    /// Found by name, and by asking every address.
    @ObservationIgnored private var named: [TV] = []
    @ObservationIgnored private var swept: [TV] = []
    @ObservationIgnored private var looking = false
    @ObservationIgnored private var foreground = false
    @ObservationIgnored private var page: RemoteWire.Place?
    @ObservationIgnored private var showing: Task<Void, Never>?
    /// The TV of this connection, or of the one that was just lost.
    @ObservationIgnored private var current: TV?
    @ObservationIgnored private var comingBack: Task<Void, Never>?
    /// The film's sound plays here: stay connected with the screen off, and come back after a gap in the Wi-Fi.
    @ObservationIgnored var staysConnected = false

    private static let address = "remote.address", last = "remote.last", lastAt = "remote.last.at"
    /// Reconnecting by itself is for a phone that went to sleep during a film, not for the next day.
    private static let reconnect: TimeInterval = 2 * 60 * 60

    private init() { paired = pairs.all }

    var isActive: Bool { connected != nil }

    // MARK: Finding TVs

    func setForeground(_ on: Bool) {
        foreground = on
        // iOS suspends the app soon after, which would leave the connection half dead.
        if !on, !staysConnected, isActive || link != nil {
            UserDefaults.standard.set(Date(), forKey: Self.lastAt)
            close()
        }
        discover()
    }

    /// Only while the list is on screen, or to come back to the TV used a moment ago.
    func look(_ on: Bool) {
        looking = on
        if on { error = nil }
        discover()
    }

    private var returning: String? {
        guard let id = UserDefaults.standard.string(forKey: Self.last), let at = UserDefaults.standard.object(forKey: Self.lastAt) as? Date,
              Date().timeIntervalSince(at) < Self.reconnect else { return nil }
        return id
    }

    private func discover() {
        let want = foreground && (looking || (link == nil && returning != nil))
        guard want != (browser != nil) else { return }
        guard want else {
            browser?.cancel()
            browser = nil
            sweeper?.cancel()
            return
        }
        tvs = []
        named = []
        swept = []
        denied = false
        let browser = NWBrowser(for: .bonjourWithTXTRecord(type: "_sfremote._tcp", domain: nil), using: .tcp)
        browser.browseResultsChangedHandler = { results, _ in
            let found: [TV] = results.compactMap { result in
                guard case .service(let name, _, _, _) = result.endpoint else { return nil }
                // Not every router passes on the details that hold the id.
                var id = "?" + name
                if case .bonjour(let txt) = result.metadata, let known = txt["id"] { id = known }
                return TV(id: id, name: name, endpoint: result.endpoint)
            }
            Task { @MainActor in RemotePhone.shared.found(named: found) }
        }
        browser.stateUpdateHandler = { state in
            switch state {
            case .waiting(.dns(let code)) where code == Self.policyDenied:
                Task { @MainActor in RemotePhone.shared.denied = true }
            case .ready:
                Task { @MainActor in RemotePhone.shared.denied = false }
            case .failed:
                // Asking the addresses one by one goes on.
                Task { @MainActor in
                    if RemotePhone.shared.tvs.isEmpty { RemotePhone.shared.error = "Couldn't look for TVs on this network".localizedUI }
                }
            default: break
            }
        }
        browser.start(queue: .main)
        self.browser = browser
        sweep()
    }

    /// kDNSServiceErr_PolicyDenied: Local Network is off for the app.
    private nonisolated static let policyDenied: Int32 = -65570

    /// Some routers and TV boxes keep the search by name from arriving: then ask every address of the home network.
    private func sweep() {
        sweeper?.cancel()
        sweeper = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            while !Task.isCancelled, let self, self.browser != nil, self.link == nil {
                if self.tvs.isEmpty, let mine = RemoteAddress.mine() {
                    var rest = RemoteAddress.neighbours(mine)[...]
                    while !rest.isEmpty, self.named.isEmpty, self.link == nil, !Task.isCancelled {
                        let near = await Self.ask(Array(rest.prefix(48)))
                        rest = rest.dropFirst(48)
                        if !near.isEmpty, !Task.isCancelled { self.found(swept: near) }
                    }
                }
                guard self.looking else { return }
                try? await Task.sleep(nanoseconds: 8_000_000_000)
            }
        }
    }

    private static func ask(_ hosts: [String]) async -> [TV] {
        await withTaskGroup(of: TV?.self) { group in
            for host in hosts {
                group.addTask { @MainActor in
                    let endpoint = NWEndpoint.hostPort(host: NWEndpoint.Host(host), port: NWEndpoint.Port(rawValue: RemoteAddress.port)!)
                    return await Self.ask(TV(id: "?" + host, name: "TV (\(host))", endpoint: endpoint), within: 1)
                }
            }
            var all: [TV] = []
            for await tv in group { if let tv { all.append(tv) } }
            return all
        }
    }

    /// The same TV with its id and name; nil when StreamForge isn't open there.
    private static func ask(_ tv: TV, within seconds: Double) async -> TV? {
        let link = RemoteLink(NWConnection(to: tv.endpoint, using: RemoteLink.parameters))
        defer { link.close() }
        do {
            try await link.open(within: seconds)
            link.waitAtMost(3)
            let who = try await link.phoneWho()
            return TV(id: who.id ?? tv.id, name: who.name ?? tv.name, endpoint: tv.endpoint)
        } catch { return nil }
    }

    /// What was typed the last time.
    var typed: String { UserDefaults.standard.string(forKey: Self.address) ?? "" }

    /// Connects to the address that the TV shows in its settings.
    func connect(address: String) {
        guard let to = RemoteAddress.parse(address), let port = NWEndpoint.Port(rawValue: to.port) else {
            error = String(format: "Type the address as the TV shows it, such as %@".localizedUI, "192.168.1.20")
            return
        }
        UserDefaults.standard.set(address.trimmingCharacters(in: .whitespaces), forKey: Self.address)
        connect(TV(id: "?" + to.host, name: to.host, endpoint: .hostPort(host: NWEndpoint.Host(to.host), port: port)))
    }

    private func found(named list: [TV]) {
        named = list
        refreshList()
    }

    private func found(swept list: [TV]) {
        swept += list
        refreshList()
    }

    private func refreshList() {
        guard browser != nil else { return }
        if !tvs.isEmpty || !named.isEmpty { error = nil }
        let list = named.isEmpty ? swept : named
        var seen = Set<String>()
        tvs = list.sorted { $0.name < $1.name }.filter { seen.insert($0.id).inserted }
        if link == nil, pairing == nil, let id = returning, let tv = tvs.first(where: { $0.id == id }) { connect(tv) }
    }

    func isPaired(_ tv: TV) -> Bool { pairs.key(tv.id) != nil }

    // MARK: Connecting

    private var me: RemoteSelf { RemoteSelf(id: RemotePairs.myID, name: SyncService.deviceName) }

    func connect(_ tv: TV) {
        let again = tv == current
        close()
        if again { current = tv }
        error = nil
        connecting = tv.name
        let link = RemoteLink(NWConnection(to: tv.endpoint, using: RemoteLink.parameters))
        self.link = link
        session = Task { [weak self] in await self?.run(tv, link) }
    }

    private func run(_ to: TV, _ link: RemoteLink) async {
        var tv = to
        do {
            if tv.isUnknown, let known = await Self.ask(tv, within: 6) { tv = known }
            guard self.link === link else { return }
            try await link.open()
            guard let key = pairs.key(tv.id) else { return try await pair(tv, link) }
            guard try await link.phoneHello(me, tvID: tv.id, pairKey: key) else {
                // Forgotten on the TV: pair again.
                pairs.remove(tv.id)
                paired = pairs.all
                if self.link === link { connect(tv) }
                return
            }
            while true {
                let m = try await link.read()
                let now = FilmClock.now
                guard self.link === link else { return }
                switch m["t"]?.stringValue {
                case "clock":
                    guard let t = FilmTime(m) else { break }
                    let turns = clock.turns
                    clock.feed(t, asked: m["at"]?.doubleValue.map { $0 / 1000 }, got: now)
                    if clock.turns != turns { FilmShaker.shared.turned() }
                case "shake": if let shake = FilmShake(m) { FilmShaker.shared.take(shake) }
                case "state": arrived(tv, link, RemoteWire.state(m))
                case "note": note = m["text"]?.stringValue
                case "bye": throw RemoteLink.Failure.closed
                default: break
                }
            }
        } catch {
            guard self.link === link else { return }
            if connected != nil || pairing != nil { lost(nil) }
            else if error as? RemoteLink.Failure == .busy { lost("The TV can't pair right now. Close what it plays, or open StreamForge on it again.".localizedUI) }
            else { lost(String(format: "Couldn't connect to %@".localizedUI, tv.name)) }
        }
    }

    private func pair(_ tv: TV, _ link: RemoteLink) async throws {
        let p = try await link.phonePair(me)
        guard self.link === link else { return }
        connecting = nil
        var known = tv
        known.id = p.otherID
        if tv.isUnknown { known.name = p.otherName }
        pairing = Pairing(tv: known, code: p.code, key: p.key)
        link.waitAtMost(120)
        let answer = try await link.read()
        guard self.link === link else { return }
        guard answer["t"]?.stringValue == "allowed" else { return lost(String(format: "%@ said no".localizedUI, tv.name)) }
        pairing?.allowed = true
        finishPairing()
    }

    /// The person says both screens show the same number.
    func confirmPairing() {
        pairing?.confirmed = true
        finishPairing()
    }

    private func finishPairing() {
        guard let p = pairing, p.confirmed, p.allowed else { return }
        pairs.save(p.tv.id, name: p.tv.name, key: p.key)
        paired = pairs.all
        connect(p.tv)
    }

    private func arrived(_ tv: TV, _ link: RemoteLink, _ new: RemoteState) {
        let stopped = state.player != nil && new.player == nil
        state = new
        stateAt = Date()
        if stopped { showPage() }
        defer { FilmShaker.shared.update() }
        guard connected == nil else { return }
        connected = tv.name
        connecting = nil
        current = tv
        comingBack?.cancel()
        UserDefaults.standard.set(tv.id, forKey: Self.last)
        UserDefaults.standard.set(Date(), forKey: Self.lastAt)
        pinger = Task {
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                link.send(["t": .string("ping")])
                UserDefaults.standard.set(Date(), forKey: Self.lastAt)
            }
        }
        discover()
        showPage()
        askClock()
    }

    /// A connection of its own to the same TV for the film's sound, so that it never keeps the remote waiting.
    func openSound() async throws -> RemoteLink {
        guard connected != nil, let tv = current, let key = pairs.key(tv.id) else { throw RemoteLink.Failure.closed }
        let link = RemoteLink(NWConnection(to: tv.endpoint, using: RemoteLink.parameters))
        do {
            try await link.open()
            guard try await link.phoneHello(me, tvID: tv.id, pairKey: key, purpose: "sound") else { throw RemoteLink.Failure.closed }
            return link
        } catch {
            link.close()
            throw error
        }
    }

    /// Keeps `clock` right until called with false as often as with true.
    func followFilm(_ on: Bool) {
        followers += on ? 1 : -1
        askClock()
    }

    private func askClock() {
        guard followers > 0, connected != nil else {
            asking?.cancel()
            asking = nil
            return
        }
        guard asking == nil else { return }
        clock = FilmClock()
        asking = Task { [weak self] in
            var turns = -1, quick = 0
            while !Task.isCancelled, let self {
                self.link?.send(["t": .string("clock"), "at": .number(FilmClock.now * 1000)])
                if self.clock.turns != turns {
                    turns = self.clock.turns
                    quick = 8
                }
                quick -= 1
                try? await Task.sleep(nanoseconds: quick >= 0 ? 150_000_000 : 1_000_000_000)
            }
        }
    }

    private func lost(_ why: String?) {
        let was = current
        close()
        if staysConnected, let was {
            current = was
            comingBack?.cancel()
            comingBack = Task { [weak self] in
                try? await Task.sleep(nanoseconds: 2_000_000_000)
                if !Task.isCancelled, let self, self.staysConnected, self.link == nil { self.connect(was) }
            }
            return
        }
        error = why
        // Found again: connects by itself.
        discover()
    }

    private func close() {
        comingBack?.cancel()
        current = nil
        pinger?.cancel()
        asking?.cancel()
        asking = nil
        clock = FilmClock()
        showing?.cancel()
        link?.close()
        link = nil
        session = nil
        connected = nil
        connecting = nil
        pairing = nil
        state = RemoteState()
        FilmShaker.shared.update()
    }

    /// Back to playing on this phone.
    func disconnect() {
        UserDefaults.standard.removeObject(forKey: Self.last)
        FilmListener.shared.stop()
        close()
        isOpen = false
        discover()
    }

    func cancelPairing() { close() }

    func forget(_ id: String) {
        pairs.remove(id)
        paired = pairs.all
        if isActive || staysConnected { disconnect() }
    }

    // MARK: Commands

    /// The TV tells this phone about the film's big moments, or no longer does.
    func askForShakes(_ on: Bool) { link?.send(["t": .string("shake"), "on": .bool(on)]) }

    func act(_ what: String, _ value: Double? = nil) {
        var m: RemoteWire.Message = ["t": .string("do"), "what": .string(what)]
        if let value { m["value"] = .number(value) }
        link?.send(m)
    }

    /// Opens a page on the TV, also when it plays something.
    func open(_ tab: AppTab, _ route: Route? = nil) {
        // The phone's settings are its own business, but the remote may open the TV's.
        var m = RemoteWire.place(tab: tab, route: route, query: nil) ?? ["t": .string("place"), "tab": .string(tab.rawValue)]
        m["front"] = .bool(true)
        link?.send(m)
    }

    /// The page this phone shows now.
    func shows(_ tab: AppTab, _ route: Route?, query: String? = nil) {
        let new = RemoteWire.Place(tab: tab, route: route, query: query)
        guard new != page else { return }
        page = new
        showPage(after: query == nil ? 0.25 : 0.6)
    }

    private func showPage(after seconds: Double = 0.25) {
        showing?.cancel()
        guard isActive, follow, state.player == nil, let page else { return }
        showing = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            guard !Task.isCancelled, let self, self.isActive, self.state.player == nil,
                  let message = RemoteWire.place(tab: page.tab, route: page.route, query: page.query) else { return }
            self.link?.send(message)
        }
    }

    /// True when the TV plays it instead of this phone.
    func takes(_ request: PlaybackRequest) -> Bool {
        guard isActive else { return here() }
        link?.send(RemoteWire.play(request))
        said()
        return true
    }

    /// It plays on this phone: two sounds at once would be no good.
    private func here() -> Bool {
        FilmListener.shared.stop()
        return false
    }

    func takes(_ channel: XCChannel, programme: XCEPGListing? = nil) -> Bool {
        guard isActive else { return here() }
        var m: RemoteWire.Message = ["t": .string(programme == nil ? "channel" : "catchup"), "id": .integer(channel.id), "name": .string(channel.name)]
        if let p = programme {
            m["start"] = .number((p.start.timeIntervalSince1970 * 1000).rounded())
            m["end"] = .number((p.end.timeIntervalSince1970 * 1000).rounded())
            m["title"] = .string(p.title)
        }
        link?.send(m)
        said()
        return true
    }

    /// A radio station: one of a playlist is a channel there too.
    func takes(_ station: RadioStation) -> Bool {
        guard isActive else { return false }
        if let id = station.channelID {
            link?.send(["t": .string("channel"), "id": .integer(id), "name": .string(station.name)])
        } else {
            guard state.radio else { return false }
            link?.send(["t": .string("radio"), "id": .string(station.id), "station": ServerSync.stationJSON(station)])
        }
        said()
        return true
    }

    private func said() { note = String(format: "Playing on %@".localizedUI, connected ?? "") }
}
#endif
