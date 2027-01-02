#if os(tvOS)
import Foundation
import Network
import Observation
import SwiftUI

/// Apple TV: listens for paired phones while the app is open and does what they say (docs/REMOTE.md).
@MainActor
@Observable
final class RemoteTV {
    static let shared = RemoteTV()
    static let service = "_sfremote._tcp"

    /// A phone wants to pair: the same number is on its screen.
    struct Request: Identifiable {
        let id = UUID()
        var name: String
        var code: String
    }

    private struct Phone {
        var id: String
        var name: String
        var link: RemoteLink
    }

    private(set) var request: Request?
    private(set) var connected: [String] = []
    private(set) var paired: [RemotePairs.Device] = []
    /// What to type on the phone when it doesn't find this TV.
    private(set) var address: String?
    private(set) var enabled = UserDefaults.standard.object(forKey: "remote.enabled") as? Bool ?? true

    /// The open player, set by PlayerView.
    @ObservationIgnored weak var model: PlayerModel?
    @ObservationIgnored private let pairs = RemotePairs(store: "remote.phones")
    @ObservationIgnored private var listener: NWListener?
    @ObservationIgnored private var phones: [Phone] = []
    /// When each phone last asked where the film is.
    @ObservationIgnored private var following: [String: Date] = [:]
    @ObservationIgnored private var visitors = 0
    @ObservationIgnored private var refusals = 0
    @ObservationIgnored private var asking: (link: RemoteLink, pairing: RemoteLink.Pairing)?
    @ObservationIgnored private var pusher: Task<Void, Never>?
    @ObservationIgnored private var starting: Task<Void, Never>?
    @ObservationIgnored private var foreground = false
    /// The usual port, unless another app has it.
    @ObservationIgnored private var usualPort = true

    private init() { paired = pairs.all }

    private var me: RemoteSelf { RemoteSelf(id: RemotePairs.myID, name: SyncService.deviceName) }

    func setForeground(_ on: Bool) {
        foreground = on
        if on { start() } else { stop() }
    }

    func enable(_ on: Bool) {
        enabled = on
        UserDefaults.standard.set(on, forKey: "remote.enabled")
        if on, foreground { start() } else { stop() }
    }

    func forget(_ id: String) {
        pairs.remove(id)
        paired = pairs.all
        for phone in phones where phone.id == id { phone.link.finish(["t": .string("bye")]) }
    }

    // MARK: Listening

    private func start() {
        guard enabled, listener == nil, let listener = newListener() else { return }
        refusals = 0
        // No name: Bonjour uses the one from the Apple TV's settings, such as "Living Room".
        listener.service = NWListener.Service(type: Self.service, txtRecord: NWTXTRecord(["id": RemotePairs.myID, "v": "1"]))
        listener.newConnectionHandler = { connection in
            Task { @MainActor in await RemoteTV.shared.serve(connection) }
        }
        listener.stateUpdateHandler = { state in
            if case .ready = state {
                Task { @MainActor in RemoteTV.shared.readAddress() }
                return
            }
            guard case .failed(let error) = state else { return }
            Task { @MainActor in
                if case .posix(.EADDRINUSE) = error { RemoteTV.shared.usualPort = false }
                // The network went away; try again when it may be back.
                RemoteTV.shared.stop()
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                if RemoteTV.shared.foreground { RemoteTV.shared.start() }
            }
        }
        listener.start(queue: .main)
        self.listener = listener
        pusher = Task { [weak self] in await self?.pushStates() }
    }

    private func newListener() -> NWListener? {
        guard usualPort, let port = NWEndpoint.Port(rawValue: RemoteAddress.port) else { return try? NWListener(using: RemoteLink.parameters) }
        let tcp = RemoteLink.parameters
        // The app was left and opened again a moment later.
        tcp.allowLocalEndpointReuse = true
        return (try? NWListener(using: tcp, on: port)) ?? (try? NWListener(using: RemoteLink.parameters))
    }

    /// Also when the settings open: the network may have changed.
    func readAddress() {
        guard let port = listener?.port?.rawValue, let mine = RemoteAddress.mine() else { return address = nil }
        address = port == RemoteAddress.port ? mine : "\(mine):\(port)"
    }

    private func stop() {
        address = nil
        listener?.cancel()
        listener = nil
        pusher?.cancel()
        for phone in phones { phone.link.finish(["t": .string("bye")]) }
        asking?.link.close()
        asking = nil
        request = nil
    }

    /// One phone, from hello to goodbye.
    private func serve(_ connection: NWConnection) async {
        guard visitors < 8 else { return connection.cancel() }
        visitors += 1
        let link = RemoteLink(connection)
        defer {
            visitors -= 1
            link.close()
        }
        do {
            try await link.open()
            let first = try await link.read()
            switch first["t"]?.stringValue {
            case "who":
                // Says no more than the announcement on the network does.
                link.finish(["t": .string("who"), "v": .integer(1), "id": .string(RemotePairs.myID), "name": .string(SyncService.deviceName)])
                try? await Task.sleep(nanoseconds: 500_000_000)
            case "pair":
                try await pair(link, first)
            case "hello":
                guard let id = first["id"]?.stringValue, let key = pairs.key(id), let device = pairs.all.first(where: { $0.id == id }) else {
                    link.finish(["t": .string("unknown")])
                    try? await Task.sleep(nanoseconds: 500_000_000)
                    return
                }
                try await link.tvHello(me, first, pairKey: key)
                // The same phone again: its old connection died without a goodbye.
                for old in phones where old.id == id { old.link.close() }
                let phone = Phone(id: id, name: device.name, link: link)
                phones.append(phone)
                connected = phones.map(\.name)
                defer {
                    phones.removeAll { $0.link === link }
                    connected = phones.map(\.name)
                }
                link.send(RemoteWire.state(state.withRadio))
                while true {
                    let message = try await link.read()
                    switch message["t"]?.stringValue {
                    case "ping": link.send(["t": .string("pong")])
                    case "clock":
                        following[id] = Date()
                        if let now = filmTime { link.send(now.json(at: message["at"]?.doubleValue)) }
                    default: handle(message, phone)
                    }
                }
            default:
                break
            }
        } catch {}
    }

    private func pair(_ link: RemoteLink, _ first: SyncJSON) async throws {
        // The question can't be shown over the player; and somebody who keeps asking has to wait until the app is opened again.
        guard asking == nil, refusals < 3, PlayerCoordinator.shared.current == nil, PlayerCoordinator.shared.multiview == nil else {
            link.finish(["t": .string("busy")])
            try? await Task.sleep(nanoseconds: 500_000_000)
            return
        }
        let pairing = try await link.tvPair(me, first)
        guard asking == nil else { return }
        asking = (link, pairing)
        let question = Request(name: pairing.otherName, code: pairing.code)
        request = question
        link.waitAtMost(120)
        // Until it was answered here, or the phone gave up.
        _ = try? await link.read()
        if asking?.link === link { asking = nil }
        if request?.id == question.id { request = nil }
    }

    func answer(_ yes: Bool) {
        guard let asking else { return }
        self.asking = nil
        request = nil
        if yes {
            pairs.save(asking.pairing.otherID, name: asking.pairing.otherName, key: asking.pairing.key)
            paired = pairs.all
        } else {
            refusals += 1
        }
        asking.link.finish(["t": .string(yes ? "allowed" : "denied")])
    }

    // MARK: Telling the phone

    private func pushStates() async {
        var last: RemoteState?
        while !Task.isCancelled {
            try? await Task.sleep(nanoseconds: 500_000_000)
            if phones.isEmpty { last = nil; continue }
            let now = state.withRadio
            guard now != last else { continue }
            last = now
            let message = RemoteWire.state(now)
            for phone in phones { phone.link.send(message) }
        }
    }

    private var filmTime: FilmTime? { PlayerCoordinator.shared.current == nil ? nil : model?.filmTime }

    /// The film started, stopped or jumped: phones that go along with it shouldn't have to find out.
    func filmTurned() {
        let close = phones.filter { Date().timeIntervalSince(following[$0.id] ?? .distantPast) < 5 }
        guard !close.isEmpty, let now = filmTime else { return }
        for phone in close { phone.link.send(now.json(at: nil)) }
    }

    private var state: RemoteState {
        var s = RemoteState(tab: AppRouter.shared.tab, kids: ProfileStore.shared.isKidsMode, clock: true)
        guard PlayerCoordinator.shared.current != nil, let m = model else { return s }
        let item = m.request.item
        s.player = RemotePlaying(title: m.title, subtitle: m.subtitle, poster: item.poster ?? item.backdrop,
                                 item: SyncKeys.itemKey(item) == nil ? nil : item,
                                 live: m.isLive, paused: m.isPaused, buffering: m.isBuffering,
                                 // Whole seconds: the phone counts on by itself between them.
                                 position: m.position.isFinite ? m.position.rounded(.down) : 0, duration: m.duration.isFinite ? m.duration.rounded(.down) : 0,
                                 next: m.isLive || m.nextEpisode != nil, skip: m.activeSkip?.buttonTitle,
                                 audio: m.audioTracks.map { RemoteTrack(id: $0.id, name: $0.displayName, on: $0.isSelected, lang: $0.lang) },
                                 subtitles: m.subtitleTracks.map { RemoteTrack(id: $0.id, name: $0.displayName, on: $0.isSelected, lang: $0.lang) },
                                 episode: m.request.episode, file: m.request.source.filename, size: m.request.source.sizeBytes)
        return s
    }

    // MARK: Doing what the phone says

    private func note(_ phone: Phone, _ text: String) { phone.link.send(["t": .string("note"), "text": .string(text)]) }

    private func handle(_ m: SyncJSON, _ phone: Phone) {
        guard !ProfileStore.shared.needsSelection else { return note(phone, "Choose a profile on the TV first".localizedUI) }
        switch m["t"]?.stringValue {
        case "place":
            let front = m["front"]?.boolValue ?? false
            if PlayerCoordinator.shared.current != nil && !front { return }
            guard let place = RemoteWire.place(m) else { return }
            if case .detail(let item)? = place.route, !allowed(item) { return note(phone, "Not available in the kids profile on the TV".localizedUI) }
            starting?.cancel()
            if front { closePlayer() }
            go(place)
        case "play":
            if let play = RemoteWire.play(m) { start(play, phone) }
        case "channel", "catchup":
            guard let id = m["id"]?.intValue else { return }
            guard let channel = DispatcharrStore.shared.channel(id) else {
                return note(phone, String(format: "The TV doesn't have %@".localizedUI, m["name"]?.stringValue ?? ""))
            }
            starting?.cancel()
            if m["t"]?.stringValue == "channel" {
                if let model, model.isLive { model.switchChannel(channel) } else { present { PlayerCoordinator.shared.playChannel(channel, in: []) } }
            } else if let start = m["start"]?.doubleValue, let end = m["end"]?.doubleValue {
                let programme = XCEPGListing(id: "remote-\(Int(start))", title: m["title"]?.stringValue ?? channel.name, description: "",
                                             start: Date(timeIntervalSince1970: start / 1000), end: Date(timeIntervalSince1970: end / 1000), hasArchive: true)
                present { PlayerCoordinator.shared.playCatchup(channel, programme: programme) }
            }
        case "radio":
            guard !ProfileStore.shared.isKidsMode else { return note(phone, "Not available in the kids profile on the TV".localizedUI) }
            guard let id = m["id"]?.stringValue, let data = m["station"], let station = ServerSync.station(id, data) else { return }
            starting?.cancel()
            closePlayer()
            go(.init(tab: .live, route: .radio))
            RadioPlayer.shared.play(station)
        case "do":
            if let what = m["what"]?.stringValue { act(what, m["value"]?.doubleValue) }
        default:
            break
        }
    }

    private func go(_ place: RemoteWire.Place) {
        let router = AppRouter.shared
        router.tab = place.tab
        var path = NavigationPath()
        if let route = place.route { path.append(route) }
        router.paths[place.tab] = path
        if let query = place.query { router.pendingSearch = query }
    }

    private func allowed(_ item: MediaItem) -> Bool {
        guard ProfileStore.shared.isKidsMode else { return true }
        switch item.origin {
        // The kids profile's own library was filtered already.
        case .dispatcharrMovie: return VODIndex.shared.movies.contains { $0.id == item.id }
        case .dispatcharrSeries: return VODIndex.shared.series.contains { $0.id == item.id }
        default: return SyncKeys.itemKey(item) != nil && KidsFilter.allows(item)
        }
    }

    private func start(_ play: RemoteWire.Play, _ phone: Phone) {
        guard allowed(play.item) else { return note(phone, "Not available in the kids profile on the TV".localizedUI) }
        starting?.cancel()
        if let source = play.source { return run(play.request(source)) }
        // Playing from a file on the phone: the TV looks for its own copy.
        closePlayer()
        if SyncKeys.itemKey(play.item) != nil { go(.init(tab: play.item.type == .series ? .series : .movies, route: .detail(play.item))) }
        note(phone, "Finding sources on the TV…".localizedUI)
        starting = Task { [weak self] in
            let sources = SourcesModel(item: play.item, episode: play.episode)
            await sources.load()
            guard !Task.isCancelled, let self else { return }
            guard let best = sources.sorted.first else { return self.note(phone, "The TV found no source".localizedUI) }
            self.run(play.request(best))
        }
    }

    private func run(_ request: PlaybackRequest) {
        if PlayerCoordinator.shared.current != nil, let model { model.play(request) } else { present { PlayerCoordinator.shared.play(request) } }
    }

    /// The player covers the screen; another cover has to be gone before it can open.
    private func present(_ open: @escaping @MainActor () -> Void) {
        let coordinator = PlayerCoordinator.shared
        guard coordinator.current != nil || coordinator.multiview != nil else { return open() }
        coordinator.current = nil
        coordinator.multiview = nil
        starting = Task {
            try? await Task.sleep(nanoseconds: 650_000_000)
            if !Task.isCancelled { open() }
        }
    }

    private func closePlayer() {
        PlayerCoordinator.shared.current = nil
        PlayerCoordinator.shared.multiview = nil
    }

    private func act(_ what: String, _ value: Double?) {
        let m = PlayerCoordinator.shared.current == nil ? nil : model
        let radio = RadioPlayer.shared
        if m == nil, PlayerCoordinator.shared.multiview == nil, radio.station != nil {
            switch what {
            case "toggle", "ok": return radio.toggle()
            case "play": return radio.resume()
            case "pause": return radio.pause()
            case "next": return radio.next()
            case "previous": return radio.previous()
            case "stop": return radio.stop()
            default: break
            }
        }
        let step = Double(AppSettings.shared.values.seekStep)
        switch what {
        case "toggle", "ok": m?.togglePause()
        case "play": m?.setPausedByUser(false)
        case "pause": m?.setPausedByUser(true)
        case "seek": if let value { m?.seek(to: value) }
        case "seekBy": if let value { m?.seek(by: value) }
        case "left": m?.seek(by: -step)
        case "right": m?.seek(by: step)
        case "next": if let m { if m.isLive { m.zap(1) } else { m.playNextEpisode() } }
        case "previous": if let m { if m.isLive { m.zap(-1) } else { m.seek(to: 0) } }
        case "stop": closePlayer()
        case "audio": if let m, let t = m.audioTracks.first(where: { $0.id == value.map { Int($0) } }) { m.selectAudio(t) }
        case "subtitle": if let m { m.selectSubtitle(m.subtitleTracks.first { $0.id == value.map { Int($0) } }) }
        case "skip": if let m, let s = m.activeSkip { m.skip(s) }
        case "volumeBy": m?.changeVolume(by: Int(value ?? 0))
        case "home":
            closePlayer()
            go(.init(tab: .home))
        case "back":
            let router = AppRouter.shared
            if PlayerCoordinator.shared.current != nil || PlayerCoordinator.shared.multiview != nil { closePlayer() }
            else if var path = router.paths[router.tab], !path.isEmpty { path.removeLast(); router.paths[router.tab] = path }
            else { router.tab = .home }
        default: break
        }
    }
}
#endif
