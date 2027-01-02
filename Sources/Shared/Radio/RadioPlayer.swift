import AVFoundation
import MediaPlayer
import Network
import Nuke
import Observation
import UIKit

/// Plays radio, apart from the video player and from every screen of the app: it goes on while the person looks
/// around, with the screen off, and the lock screen, a headset, a watch or a car can control it. Another surface
/// (CarPlay) needs only this, `RadioDirectory` and the stations in `LibraryStore`.
@MainActor
@Observable
final class RadioPlayer {
    static let shared = RadioPlayer()

    private(set) var station: RadioStation?
    /// What next and previous go through: the list the station was picked from.
    private(set) var list: [RadioStation] = []
    private(set) var isPaused = false
    private(set) var isWaiting = false
    private(set) var errorText: String?
    /// What is on, when the station says it.
    private(set) var song: String?
    private(set) var artwork: UIImage?

    var isPlaying: Bool { station != nil && !isPaused && errorText == nil }
    var hasNext: Bool { list.count > 1 }

    @ObservationIgnored private var engine: RadioEngine?
    /// Each opening has a number: news from an older one is not about this one.
    @ObservationIgnored private var turn = 0
    @ObservationIgnored private var opening: Task<Void, Never>?
    @ObservationIgnored private var watch: Task<Void, Never>?
    @ObservationIgnored private var tries = 0
    @ObservationIgnored private var heardAt = Date()
    @ObservationIgnored private var lastPosition = 0.0
    /// Where the directory says the station is now, asked once the saved address failed.
    @ObservationIgnored private var addresses: [String] = []
    @ObservationIgnored private var observers: [NSObjectProtocol] = []
    @ObservationIgnored private var pausedByOther = false
    @ObservationIgnored private var background: UIBackgroundTaskIdentifier = .invalid
    /// When this station was last heard; nil: not yet.
    @ObservationIgnored private var soundAt: Date?
    /// Waiting to try again.
    @ObservationIgnored private var isResting = false
    @ObservationIgnored private var quiet: AVAudioPlayer?
    @ObservationIgnored private var network: NWPathMonitor?

    /// Waits until the station is heard. False when it can't be.
    func started() async -> Bool {
        for _ in 0..<120 {
            if station == nil || isPaused || errorText != nil { return false }
            if !isWaiting { return true }
            try? await Task.sleep(nanoseconds: 250_000_000)
        }
        return false
    }

    private static let waits: [Double] = [0.5, 2, 5, 10, 15]

    private init() {}

    // MARK: For screens, the lock screen and the car

    /// `here`: on this device even while the phone controls a TV, as Siri is asked for.
    func play(_ next: RadioStation, in list: [RadioStation] = [], here: Bool = false) {
        #if os(iOS)
        if !here, RemotePhone.shared.takes(next) { return }
        #endif
        // From a favorite, next and previous go through the favorites: that is what someone driving can count on.
        let favorites = LibraryStore.shared.favoriteRadio
        if favorites.count > 1, favorites.contains(where: { $0.id == next.id }) { self.list = favorites }
        else if !list.isEmpty { self.list = list }
        else if !self.list.contains(where: { $0.id == next.id }) { self.list = [next] + favorites }
        LibraryStore.shared.recordStation(next)
        if station?.id != next.id { artwork = nil }
        station = next
        loadArtwork(next)
        start()
    }

    func toggle() { isPlaying ? pause() : resume() }

    /// Live radio can't wait: pausing closes the stream, and playing opens it where the station is then.
    func pause() {
        guard station != nil else { return }
        isPaused = true
        pausedByOther = false
        silence()
        publish()
    }

    func resume() {
        guard station != nil else { return }
        start()
    }

    func next() { step(1) }
    func previous() { step(-1) }

    func stop() {
        silence()
        station = nil
        song = nil
        errorText = nil
        artwork = nil
        isPaused = false
        pausedByOther = false
        for o in observers { NotificationCenter.default.removeObserver(o) }
        observers = []
        network?.cancel()
        network = nil
        releaseCommands()
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    /// A film or channel starts: it takes the sound and the lock screen. The station stays in the bar, paused.
    func makeWay() {
        guard station != nil else { return }
        isPaused = true
        pausedByOther = false
        silence()
        releaseCommands()
    }

    private func step(_ by: Int) {
        guard let station, let next = Self.neighbour(of: station, in: list, by) else { return }
        play(next, in: list)
    }

    nonisolated static func neighbour(of station: RadioStation, in list: [RadioStation], _ by: Int) -> RadioStation? {
        guard list.count > 1 else { return nil }
        guard let i = list.firstIndex(where: { $0.id == station.id }) else { return list.first }
        return list[(i + by + list.count) % list.count]
    }

    // MARK: Playing

    private func start() {
        guard let station else { return }
        isPaused = false
        pausedByOther = false
        errorText = nil
        song = nil
        tries = 0
        soundAt = nil
        addresses = []
        #if os(iOS)
        // This phone plays either the film that is on the TV or the radio.
        FilmListener.shared.stop()
        #endif
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .default)
        try? session.setActive(true)
        observe()
        takeCommands()
        if station.channelID == nil { Task { await RadioDirectory.shared.played(station.id) } }
        open()
        publish()
    }

    private func open() {
        guard let station else { return }
        turn += 1
        let turn = self.turn
        isResting = false
        isWaiting = true
        heardAt = Date()
        lastPosition = 0
        stayAwake()
        engine?.shutdown()
        engine = RadioEngine(userAgent: AppSettings.shared.values.customUserAgent) { [weak self] event in
            guard let self, self.turn == turn else { return }
            self.heard(event)
        }
        opening?.cancel()
        let retry = tries > 0
        opening = Task { [weak self] in
            guard let self else { return }
            do {
                let (url, plan) = try await self.address(of: station, retry: retry)
                guard !Task.isCancelled, self.turn == turn else { return }
                self.engine?.open(url, channel: station.channelID != nil, plan: plan)
            } catch {
                guard !Task.isCancelled, self.turn == turn else { return }
                self.lost(error.localizedDescription)
            }
        }
        watch?.cancel()
        watch = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 2_000_000_000)
                guard let self, !Task.isCancelled, self.turn == turn else { return }
                // Nothing for this long: the connection is dead even if nobody says so.
                if Date().timeIntervalSince(self.heardAt) > 25 { return self.lost(nil) }
            }
        }
    }

    private func address(of station: RadioStation, retry: Bool) async throws -> (URL, LivePlan?) {
        guard let id = station.channelID else {
            if retry, addresses.isEmpty {
                let now = await RadioDirectory.shared.addresses(station.id).filter { $0 != station.address }
                addresses = now + [station.address]
            }
            let now = retry ? addresses[(tries - 1) % addresses.count] : station.address
            guard let url = URL(string: now) else { throw HTTPError.badURL(now) }
            return (url, nil)
        }
        guard let live = DispatcharrStore.shared.liveSource(id),
              let url = retry && !ServerSync.shared.homeUnreachable ? live.client.liveURL(live.id) : live.client.playURL(live.id) else {
            throw HTTPError.transport("That channel isn't available on this server or profile.".localizedUI)
        }
        return (url, try await LiveTuner.plan(channel: id, url: url))
    }

    private func heard(_ event: RadioEngine.Event) {
        switch event {
        case .position(let seconds):
            guard seconds != lastPosition else { return }
            lastPosition = seconds
            heardAt = Date()
            if seconds > 0 { soundAt = heardAt }
            if isWaiting, seconds > 0 {
                isWaiting = false
                sleepAgain()
                publish()
            }
            if seconds > 30 { tries = 0 }
        case .waiting(let waiting):
            // Before the first sound it waits anyway.
            guard lastPosition > 0, waiting != isWaiting else { return }
            isWaiting = waiting
            waiting ? stayAwake() : sleepAgain()
        case .song(let bytes):
            let now = RadioStation.song(RadioStation.text(bytes, country: station?.country), on: station?.name ?? "")
            guard now != song else { return }
            song = now
            publish()
        case .ended(let reason):
            lost(reason)
        }
    }

    /// The stream broke off or didn't open: again, a little later each time. A station that was heard gets ten
    /// minutes, which is a long tunnel; one that wasn't gets three tries.
    private func lost(_ reason: String?) {
        guard station != nil, !isPaused else { return }
        if let soundAt { guard Date().timeIntervalSince(soundAt) < 600 else { return fail() } } else if tries >= 2 { return fail() }
        let wait = Self.waits[min(tries, Self.waits.count - 1)]
        tries += 1
        isWaiting = true
        stayAwake()
        turn += 1
        let turn = self.turn
        watch?.cancel()
        opening?.cancel()
        engine?.shutdown()
        engine = nil
        isResting = true
        opening = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
            guard let self, !Task.isCancelled, self.turn == turn else { return }
            self.open()
        }
    }

    private func fail() {
        silence()
        errorText = "This station isn't answering.".localizedUI
        publish()
    }

    private func silence() {
        turn += 1
        isResting = false
        opening?.cancel()
        watch?.cancel()
        engine?.shutdown()
        engine = nil
        isWaiting = false
        sleepAgain()
    }

    /// Without sound iOS puts an app in the background to sleep within seconds, and a station that is gone in a tunnel
    /// would never come back. While it connects again, the app plays silence.
    private func stayAwake() {
        if quiet == nil, soundAt != nil {
            quiet = try? AVAudioPlayer(data: Self.silentSecond)
            quiet?.numberOfLoops = -1
            quiet?.play()
        }
        guard background == .invalid else { return }
        background = UIApplication.shared.beginBackgroundTask(withName: "radio") { [weak self] in
            MainActor.assumeIsolated { self?.endBackground() }
        }
    }

    /// A second of nothing: 8000 samples of 8 bits, whose middle is 128.
    nonisolated static let silentSecond: Data = {
        func number(_ n: UInt32, _ bytes: Int) -> Data { Data((0..<bytes).map { UInt8((n >> (8 * UInt32($0))) & 255) }) }
        return Data("RIFF".utf8) + number(36 + 8000, 4) + Data("WAVEfmt ".utf8) + number(16, 4) + number(1, 2) + number(1, 2)
            + number(8000, 4) + number(8000, 4) + number(1, 2) + number(8, 2) + Data("data".utf8) + number(8000, 4) + Data(repeating: 128, count: 8000)
    }()

    private func sleepAgain() {
        quiet?.stop()
        quiet = nil
        endBackground()
    }

    private func endBackground() {
        guard background != .invalid else { return }
        UIApplication.shared.endBackgroundTask(background)
        background = .invalid
    }

    // MARK: The rest of the device

    private func observe() {
        guard observers.isEmpty else { return }
        // The network is back: no need to wait for the next try.
        let network = NWPathMonitor()
        network.pathUpdateHandler = { [weak self] path in
            guard path.status == .satisfied else { return }
            Task { @MainActor in
                guard let self, self.isResting, !self.isPaused else { return }
                self.opening?.cancel()
                self.open()
            }
        }
        network.start(queue: .global(qos: .utility))
        self.network = network
        let center = NotificationCenter.default, session = AVAudioSession.sharedInstance()
        observers = [
            center.addObserver(forName: AVAudioSession.interruptionNotification, object: session, queue: .main) { [weak self] note in
                let began = (note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt) == AVAudioSession.InterruptionType.began.rawValue
                let options = AVAudioSession.InterruptionOptions(rawValue: note.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0)
                MainActor.assumeIsolated { () -> Void in self?.interrupted(began: began, goOn: options.contains(.shouldResume)) }
            },
            center.addObserver(forName: AVAudioSession.routeChangeNotification, object: session, queue: .main) { [weak self] note in
                let gone = (note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt) == AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue
                // Headphones pulled out, or the car switched off: not on through the phone's own speaker.
                if gone { MainActor.assumeIsolated { () -> Void in if self?.isPlaying == true { self?.pause() } } }
            },
        ]
    }

    private func interrupted(began: Bool, goOn: Bool) {
        if began {
            guard isPlaying else { return }
            pause()
            pausedByOther = true
        } else if pausedByOther, goOn {
            resume()
        }
    }

    private func takeCommands() {
        let center = MPRemoteCommandCenter.shared()
        releaseCommands()
        center.togglePlayPauseCommand.addTarget { [weak self] _ in self?.toggle(); return .success }
        center.playCommand.addTarget { [weak self] _ in self?.resume(); return .success }
        center.pauseCommand.addTarget { [weak self] _ in self?.pause(); return .success }
        center.stopCommand.addTarget { [weak self] _ in self?.pause(); return .success }
        guard hasNext else { return }
        center.nextTrackCommand.addTarget { [weak self] _ in self?.next(); return .success }
        center.previousTrackCommand.addTarget { [weak self] _ in self?.previous(); return .success }
    }

    private func releaseCommands() {
        let center = MPRemoteCommandCenter.shared()
        for command in [center.togglePlayPauseCommand, center.playCommand, center.pauseCommand, center.stopCommand,
                        center.nextTrackCommand, center.previousTrackCommand, center.changePlaybackPositionCommand] { command.removeTarget(nil) }
    }

    private func publish() {
        guard let station else { return }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: station.name,
            MPMediaItemPropertyArtist: errorText ?? song ?? station.detail,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
            MPNowPlayingInfoPropertyIsLiveStream: true,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? 1.0 : 0.0,
        ]
        if let artwork { info[MPMediaItemPropertyArtwork] = MPMediaItemArtwork(boundsSize: artwork.size) { _ in artwork } }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }

    private func loadArtwork(_ station: RadioStation) {
        guard artwork == nil else { return }
        artwork = Self.picture(nil, name: station.name)
        guard let url = station.pictureURL else { return }
        Task { [weak self] in
            guard let logo = try? await ImagePipeline.shared.image(for: url), logo.size.width > 0, let self, self.station?.id == station.id else { return }
            self.artwork = Self.picture(logo, name: station.name)
            self.publish()
        }
    }

    /// A square for the lock screen: station logos come in every shape, small, and often transparent.
    nonisolated static func picture(_ logo: UIImage?, name: String) -> UIImage {
        let side = 600.0, size = CGSize(width: side, height: side)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: size, format: format).image { context in
            let colors = [UIColor(red: 0.30, green: 0.20, blue: 0.55, alpha: 1).cgColor, UIColor(red: 0.08, green: 0.07, blue: 0.14, alpha: 1).cgColor]
            if let shade = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: colors as CFArray, locations: nil) {
                context.cgContext.drawLinearGradient(shade, start: .zero, end: CGPoint(x: side, y: side), options: [])
            }
            guard let logo else {
                let initials = String(name.split(separator: " ").prefix(2).compactMap(\.first)).uppercased() as NSString
                let look: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: 220, weight: .bold), .foregroundColor: UIColor.white]
                let box = initials.size(withAttributes: look)
                return initials.draw(at: CGPoint(x: (side - box.width) / 2, y: (side - box.height) / 2), withAttributes: look)
            }
            let room = side * 0.8, scale = min(room / logo.size.width, room / logo.size.height)
            let shown = CGSize(width: logo.size.width * scale, height: logo.size.height * scale)
            logo.draw(in: CGRect(x: (side - shown.width) / 2, y: (side - shown.height) / 2, width: shown.width, height: shown.height))
        }
    }
}
