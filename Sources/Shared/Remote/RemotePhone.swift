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
    private(set) var state = RemoteState()
    /// When `state` arrived, to count the position on until the next one.
    private(set) var stateAt = Date()
    private(set) var paired: [RemotePairs.Device] = []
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
    @ObservationIgnored private var looking = false
    @ObservationIgnored private var foreground = false
    @ObservationIgnored private var page: RemoteWire.Place?
    @ObservationIgnored private var showing: Task<Void, Never>?

    private static let last = "remote.last", lastAt = "remote.last.at"
    /// Reconnecting by itself is for a phone that went to sleep during a film, not for the next day.
    private static let reconnect: TimeInterval = 2 * 60 * 60

    private init() { paired = pairs.all }

    var isActive: Bool { connected != nil }

    // MARK: Finding TVs

    func setForeground(_ on: Bool) {
        foreground = on
        // iOS suspends the app soon after, which would leave the connection half dead.
        if !on, isActive || link != nil {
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
            return
        }
        tvs = []
        let browser = NWBrowser(for: .bonjourWithTXTRecord(type: "_sfremote._tcp", domain: nil), using: .tcp)
        browser.browseResultsChangedHandler = { results, _ in
            let found: [TV] = results.compactMap { result in
                guard case .service(let name, _, _, _) = result.endpoint, case .bonjour(let txt) = result.metadata, let id = txt["id"] else { return nil }
                return TV(id: id, name: name, endpoint: result.endpoint)
            }
            Task { @MainActor in RemotePhone.shared.found(found) }
        }
        browser.stateUpdateHandler = { state in
            guard case .failed = state else { return }
            Task { @MainActor in
                RemotePhone.shared.browser = nil
                RemotePhone.shared.error = "Couldn't look for TVs on this network".localizedUI
            }
        }
        browser.start(queue: .main)
        self.browser = browser
    }

    private func found(_ list: [TV]) {
        guard browser != nil else { return }
        var seen = Set<String>()
        tvs = list.sorted { $0.name < $1.name }.filter { seen.insert($0.id).inserted }
        if link == nil, pairing == nil, let id = returning, let tv = tvs.first(where: { $0.id == id }) { connect(tv) }
    }

    func isPaired(_ tv: TV) -> Bool { pairs.key(tv.id) != nil }

    // MARK: Connecting

    private var me: RemoteSelf { RemoteSelf(id: RemotePairs.myID, name: SyncService.deviceName) }

    func connect(_ tv: TV) {
        close()
        error = nil
        connecting = tv.name
        let link = RemoteLink(NWConnection(to: tv.endpoint, using: .tcp))
        self.link = link
        session = Task { [weak self] in await self?.run(tv, link) }
    }

    private func run(_ tv: TV, _ link: RemoteLink) async {
        do {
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
                guard self.link === link else { return }
                switch m["t"]?.stringValue {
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
        guard connected == nil else { return }
        connected = tv.name
        connecting = nil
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
    }

    private func lost(_ why: String?) {
        close()
        error = why
        // Found again: connects by itself.
        discover()
    }

    private func close() {
        pinger?.cancel()
        showing?.cancel()
        link?.close()
        link = nil
        session = nil
        connected = nil
        connecting = nil
        pairing = nil
        state = RemoteState()
    }

    /// Back to playing on this phone.
    func disconnect() {
        UserDefaults.standard.removeObject(forKey: Self.last)
        close()
        isOpen = false
        discover()
    }

    func cancelPairing() { close() }

    func forget(_ id: String) {
        pairs.remove(id)
        paired = pairs.all
        if isActive { disconnect() }
    }

    // MARK: Commands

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
        guard isActive else { return false }
        link?.send(RemoteWire.play(request))
        said()
        return true
    }

    func takes(_ channel: XCChannel, programme: XCEPGListing? = nil) -> Bool {
        guard isActive else { return false }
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

    private func said() { note = String(format: "Playing on %@".localizedUI, connected ?? "") }
}
#endif
