#if os(iOS)
import AVFoundation
import Foundation
import Observation

/// Plays nothing, all the time: iOS puts an app that isn't on screen to sleep as soon as it is silent, such as
/// between two episodes.
@MainActor
private final class Quiet {
    private let player: AVAudioPlayer?
    private var triedAt = -Double.infinity

    init() {
        // A second of silence: WAV, one channel, 8000 samples of 16 bits.
        var wav = Data("RIFF".utf8)
        func add(_ n: UInt32) { withUnsafeBytes(of: n.littleEndian) { wav.append(contentsOf: $0) } }
        add(36 + 16_000)
        wav += Data("WAVEfmt ".utf8)
        add(16)
        add(1 | 1 << 16)
        add(8_000)
        add(16_000)
        add(2 | 16 << 16)
        wav += Data("data".utf8)
        add(16_000)
        wav += Data(count: 16_000)
        player = try? AVAudioPlayer(data: wav, fileTypeHint: AVFileType.wav.rawValue)
        player?.numberOfLoops = -1
    }

    /// Another player in the app, or a phone call, may have stopped it.
    func keep() {
        guard let player, !player.isPlaying, FilmClock.now - triedAt > 1 else { return }
        triedAt = FilmClock.now
        try? AVAudioSession.sharedInstance().setActive(true)
        player.play()
    }

    func stop() { player?.stop() }
}

/// This device plays the film's sound in the language its listener picked, in step with the picture on the TV:
/// one of the film's own soundtracks, or else its subtitles read aloud (docs/REMOTE.md, "Hearing the film").
@MainActor
@Observable
final class FilmListener {
    static let shared = FilmListener()

    struct Choice: Hashable {
        /// Two letters, or three where a language has no two. Nil for a soundtrack that doesn't say.
        var language: String?
        /// Read the subtitles aloud although there may be a soundtrack.
        var aloud: Bool
        /// The soundtrack tapped on, for telling apart two in one language.
        var track: String?
    }

    enum Status: Equatable {
        case starting
        /// Nothing plays on the TV, or the film stands still.
        case waiting
        case playing
        /// The TV can't be reached at the moment.
        case away
        case failed(String)
    }

    /// What plays here now.
    enum Kind: Equatable {
        case track(Int)
        /// A subtitle track of the film.
        case text(Int)
        /// Subtitles of an add-on.
        case file(String)
    }

    private(set) var choice: Choice?
    private(set) var status = Status.waiting
    private(set) var kind: Kind?
    /// What is read aloud at the moment.
    private(set) var line: String?
    /// How far off the sound was lately, in seconds; nil while nobody knows.
    private(set) var off: Double?
    /// Subtitles of the add-ons for what the TV plays, in languages that this device can speak.
    private(set) var files: [StremioSubtitle] = []
    private(set) var isLooking = false
    /// Name of the sound output, and whether everybody in the room hears it.
    private(set) var output = ""
    private(set) var isLoud = false
    /// The listener's own fine tuning in seconds, for each sound output. Above 0 is later.
    private(set) var later = 0.0
    /// The same for subtitles that were made for another copy of the film. Only for this film.
    private(set) var textLater = 0.0
    /// Languages that this device can read aloud.
    private(set) var voices: Set<String> = []

    var isOn: Bool { choice != nil }
    var isReading: Bool {
        switch kind {
        case .text, .file: true
        default: false
        }
    }

    /// A television needs a moment for its picture, and sound that is early is noticed sooner than sound that is late.
    static let usual = 0.05

    private let remote = RemotePhone.shared
    private var loop: Task<Void, Never>?
    private var quiet: Quiet?
    private var sound: FilmSound?
    private var voice: FilmVoice?
    private var pipe: SoundPipe?
    private var link: RemoteLink?
    private var linking: Task<Void, Never>?
    private var linkedAt = -Double.infinity
    /// The number of the last question to the TV, and when it was asked.
    private var question = 0
    private var askedAt = -Double.infinity
    /// The TV couldn't just then, such as while the film opens: asked again a few times.
    private var noes = 0
    private var againAt: Double?
    /// The turn of the film that the lines being read belong to.
    private var turn = 0
    /// What the TV plays, as far as the choice depends on it.
    private struct Film: Equatable {
        var number: Int
        var item: String?
        var episode: EpisodeRef?
        var audio: [RemoteTrack]
        var text: [RemoteTrack]
        var shares: Bool

        /// Which soundtrack the TV itself plays doesn't matter here.
        static func == (a: Film, b: Film) -> Bool {
            a.number == b.number && a.item == b.item && a.episode?.id == b.episode?.id && a.shares == b.shares
                && a.audio.map { [String($0.id), $0.name] } == b.audio.map { [String($0.id), $0.name] } && a.text.map(\.id) == b.text.map(\.id)
        }
    }
    private var film: Film?
    /// What didn't work for this film.
    private var refused: [Kind] = []
    private var filesFor: String?
    private var fetching: Task<Void, Never>?
    /// Since when there is nothing to do here.
    private var idleSince: Double?
    private var observers: [NSObjectProtocol] = []

    private init() {}

    // MARK: Choosing

    func start(_ new: Choice) {
        let first = choice == nil
        RadioPlayer.shared.makeWay()
        choice = new
        refused = []
        film = nil
        textLater = 0
        status = .starting
        guard first else { return }
        remote.staysConnected = true
        remote.followFilm(true)
        idleSince = nil
        session()
        observe()
        quiet = Quiet()
        loop = Task { [weak self] in
            while !Task.isCancelled {
                self?.tick()
                try? await Task.sleep(nanoseconds: 100_000_000)
            }
        }
    }

    func stop() {
        guard choice != nil else { return }
        choice = nil
        loop?.cancel()
        loop = nil
        silence()
        sound?.close()
        sound = nil
        quiet?.stop()
        quiet = nil
        linking?.cancel()
        linking = nil
        link?.close()
        link = nil
        film = nil
        status = .waiting
        remote.followFilm(false)
        remote.staysConnected = false
        for o in observers { NotificationCenter.default.removeObserver(o) }
        observers = []
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    /// Other subtitles in the same language.
    var others: Int {
        guard case .file(let id) = kind, let f = files.first(where: { $0.id == id }) else { return 0 }
        return files.filter { SpokenLanguage.code($0.lang) == SpokenLanguage.code(f.lang) }.count - 1
    }

    func tryOther() {
        guard case .file(let id) = kind, let f = files.first(where: { $0.id == id }) else { return }
        let same = files.filter { SpokenLanguage.code($0.lang) == SpokenLanguage.code(f.lang) }
        guard let i = same.firstIndex(of: f), same.count > 1 else { return }
        textLater = 0
        read(same[(i + 1) % same.count])
    }

    func nudge(_ by: Double) {
        if isReading {
            textLater = min(60, max(-60, ((textLater + by) * 10).rounded() / 10))
        } else {
            later = min(2, max(-2, ((later + by) * 100).rounded() / 100))
            var all = UserDefaults.standard.dictionary(forKey: Self.store) as? [String: Double] ?? [:]
            all[route] = later
            UserDefaults.standard.set(all, forKey: Self.store)
        }
    }

    // MARK: The sound output

    private static let store = "listen.later"
    private var route: String { AVAudioSession.sharedInstance().currentRoute.outputs.first?.uid ?? "" }

    func readOutput() {
        let out = AVAudioSession.sharedInstance().currentRoute.outputs.first
        output = out?.portName ?? ""
        isLoud = out.map { [AVAudioSession.Port.builtInSpeaker, .airPlay, .HDMI, .carAudio].contains($0.portType) } ?? true
        later = (UserDefaults.standard.dictionary(forKey: Self.store) as? [String: Double])?[route] ?? Self.usual
        voices = FilmVoice.languages()
    }

    private func session() {
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .moviePlayback)
        try? session.setActive(true)
        readOutput()
    }

    private func observe() {
        let center = NotificationCenter.default, session = AVAudioSession.sharedInstance()
        observers = [
            center.addObserver(forName: AVAudioSession.routeChangeNotification, object: session, queue: .main) { [weak self] note in
                let why = (note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt).flatMap(AVAudioSession.RouteChangeReason.init(rawValue:))
                MainActor.assumeIsolated { () -> Void in self?.outputChanged(why) }
            },
            center.addObserver(forName: AVAudioSession.interruptionNotification, object: session, queue: .main) { [weak self] note in
                let over = (note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt).flatMap(AVAudioSession.InterruptionType.init(rawValue:)) == .ended
                MainActor.assumeIsolated { () -> Void in if over { self?.outputChanged(.newDeviceAvailable) } }
            },
        ]
    }

    private func outputChanged(_ why: AVAudioSession.RouteChangeReason?) {
        readOutput()
        // Starting a player sets the category and is told here too.
        guard why == .newDeviceAvailable || why == .oldDeviceUnavailable || why == .override || why == .routeConfigurationChange else { return }
        // The earphones are out: the phone must not go on aloud in a room where everybody watches.
        if why == .oldDeviceUnavailable, isLoud { return stop() }
        try? AVAudioSession.sharedInstance().setActive(true)
        sound?.outputChanged()
        voice?.outputChanged()
    }

    // MARK: Every moment

    private func tick() {
        guard let choice else { return }
        let now = FilmClock.now
        quiet?.keep()
        guard remote.isActive else { return idle(.away, now, atMost: 120) }
        guard let p = remote.state.player, !p.live else { return idle(.waiting, now, atMost: 15 * 60) }
        // Another TV app would take it for the remote's own connection, and close that.
        if p.shares { connectSound(now) }
        let clock = remote.clock
        guard clock.isReady, let number = clock.film else { return }
        let new = Film(number: number, item: p.item?.id, episode: p.episode, audio: p.audio, text: p.subtitles, shares: p.shares)
        if new != film {
            if film?.item != new.item || film?.episode?.id != new.episode?.id { textLater = 0 }
            if film?.number != new.number { silence() }
            film = new
            refused = []
            look(p)
            choose(choice, p, now)
        } else if kind == nil {
            choose(choice, p, now)
        }
        // A film that stands still for an hour isn't watched any more.
        if clock.rate > 0 { idleSince = nil } else if idleSince == nil { idleSince = now } else if now - idleSince! > 60 * 60 { return stop() }
        if let kind, let againAt, now > againAt { ask(kind, clock, now) }
        switch kind {
        case .track(let id):
            guard let sound else { return }
            if sound.follow(clock, later: later) == .data, now - askedAt > 4 { ask(.track(id), clock, now) }
            off = sound.off
            show(playing: sound.isPlaying, clock)
        case .text, .file:
            // The TV goes on sending from where it was: after a jump that would be the wrong lines.
            if case .text(let id) = kind, turn != clock.turns, clock.rate > 0 { ask(.text(id), clock, now) }
            voice?.follow(clock, later: later + textLater)
            off = nil
            line = voice?.now?.text
            show(playing: voice?.isPlaying ?? false, clock)
        case nil:
            break
        }
    }

    private func show(playing: Bool, _ clock: FilmClock) {
        let new: Status = clock.rate == 0 ? .waiting : playing ? .playing : .starting
        if status != new { status = new }
    }

    /// Nothing to play: quiet, and off after a while, or the phone would stay awake for nobody.
    private func idle(_ why: Status, _ now: Double, atMost: Double) {
        if kind != nil { silence() }
        film = nil
        if status != why { status = why }
        if idleSince == nil { idleSince = now }
        if now - idleSince! > atMost { stop() }
    }

    private func silence() {
        sound?.stop()
        pipe?.end()
        pipe = nil
        voice?.close()
        voice = nil
        kind = nil
        line = nil
        off = nil
        noes = 0
        againAt = nil
    }

    // MARK: What to play

    private func choose(_ c: Choice, _ p: RemotePlaying, _ now: Double) {
        let clock = remote.clock
        if !c.aloud, p.shares {
            let tracks = p.audio.filter { !refused.contains(.track($0.id)) }
            let same = tracks.filter { c.language != nil && SpokenLanguage.code($0.lang) == c.language }
            // The one tapped on, or in the next film the one that is called the same, or just one in the language.
            if let t = tracks.first(where: { $0.name == c.track && (c.language == nil || SpokenLanguage.code($0.lang) == c.language) }) ?? same.first {
                guard kind != .track(t.id), link != nil else { return }
                silence()
                if sound == nil { sound = FilmSound() }
                guard sound != nil else { return fail("The iPhone couldn't play this soundtrack.") }
                kind = .track(t.id)
                status = .starting
                return ask(.track(t.id), clock, now)
            }
        }
        guard let language = c.language, voices.contains(language) else {
            return fail("This film has no soundtrack in this language, and the iPhone has no voice for it.")
        }
        let texts = p.subtitles.filter { $0.text && SpokenLanguage.code($0.lang) == language && !refused.contains(.text($0.id)) }
        // Some only translate the signs, or the few lines that are in yet another language.
        if p.shares, let t = texts.first(where: { $0.name.range(of: "forced|signs|songs", options: [.regularExpression, .caseInsensitive]) == nil }) ?? texts.first {
            guard kind != .text(t.id), link != nil else { return }
            silence()
            voice = FilmVoice(language: language)
            kind = .text(t.id)
            status = .starting
            return ask(.text(t.id), clock, now)
        }
        if let f = files.first(where: { SpokenLanguage.code($0.lang) == language && !refused.contains(.file($0.id)) }) { return read(f) }
        // The TV says what it can share a moment after the film began.
        guard !isLooking, !p.buffering else { return }
        fail("This film has neither a soundtrack nor subtitles in this language.")
    }

    private func fail(_ why: String) {
        if kind != nil { silence() }
        if status != .failed(why) { status = .failed(why) }
    }

    private func refuse(_ what: Kind) {
        refused.append(what)
        silence()
    }

    /// Subtitles from the internet, read aloud.
    private func read(_ f: StremioSubtitle) {
        guard let language = SpokenLanguage.code(f.lang) else { return }
        if kind == .file(f.id) { return }
        silence()
        voice = FilmVoice(language: language)
        kind = .file(f.id)
        status = .starting
        Task { [weak self] in
            var request = URLRequest(url: f.url)
            request.timeoutInterval = 20
            let data = (try? await URLSession.shared.data(for: request))?.0 ?? Data()
            let lines = await Task.detached { SpokenLines.parse(SpokenLines.decode(data, language: language)) }.value
            guard let self, self.kind == .file(f.id) else { return }
            if lines.isEmpty { self.refuse(.file(f.id)) } else { self.voice?.set(lines) }
        }
    }

    /// Asks the add-ons for subtitles; also for the list, before anything was picked.
    func look(_ p: RemotePlaying) {
        guard let item = p.item else {
            files = []
            return
        }
        let id: String?
        if let e = p.episode { id = e.stremioVideoID ?? item.imdbID.map { "\($0):\(e.season):\(e.episode)" } } else { id = item.type == .movie ? item.stremioID : nil }
        let about = id ?? item.id + (p.episode?.id ?? "")
        guard filesFor != about else { return }
        filesFor = about
        files = []
        fetching?.cancel()
        isLooking = false
        guard let id else { return }
        isLooking = true
        fetching = Task { [weak self] in
            let found = await AddonManager.shared.subtitles(type: item.type == .movie ? "movie" : "series", id: id, videoSize: p.size, filename: p.file)
            guard !Task.isCancelled, let self else { return }
            let known = self.voices.isEmpty ? FilmVoice.languages() : self.voices
            self.files = found.filter { SpokenLanguage.code($0.lang).map(known.contains) ?? false }
            self.isLooking = false
        }
    }

    // MARK: The TV's side

    private func connectSound(_ now: Double) {
        guard link == nil, linking == nil, now - linkedAt > 2 else { return }
        linkedAt = now
        linking = Task { [weak self] in
            let link = try? await RemotePhone.shared.openSound()
            guard let self, !Task.isCancelled, self.choice != nil else {
                link?.close()
                return
            }
            self.linking = nil
            guard let link else { return }
            self.link = link
            // Whatever came over the connection before has ended with it.
            if case .track(let id) = self.kind { self.ask(.track(id), self.remote.clock, FilmClock.now) }
            if case .text(let id) = self.kind { self.ask(.text(id), self.remote.clock, FilmClock.now) }
            let pinger = Task {
                while !Task.isCancelled {
                    try? await Task.sleep(nanoseconds: 5_000_000_000)
                    link.send(["t": .string("ping")])
                }
            }
            await self.receive(link)
            pinger.cancel()
            link.close()
            if self.link === link { self.link = nil }
        }
    }

    private func ask(_ what: Kind, _ clock: FilmClock, _ now: Double) {
        guard let link, let number = clock.film, let at = clock.position(at: now) else { return }
        pipe?.end()
        pipe = nil
        question += 1
        askedAt = now
        againAt = nil
        turn = clock.turns
        let track: Int, t: String
        switch what {
        case .track(let id): (track, t) = (id, "hear")
        case .text(let id): (track, t) = (id, "read")
        case .file: return
        }
        // A little earlier than needed, so that it is all there.
        link.send(["t": .string(t), "n": .integer(question), "film": .integer(number), "track": .integer(track), "at": .number(max(0, at - later - 1))])
    }

    private func receive(_ link: RemoteLink) async {
        while !Task.isCancelled, let arrived = try? await link.readAny() {
            guard self.link === link else { return }
            switch arrived {
            case .data(let bytes):
                pipe?.append(bytes)
            case .message(let m):
                guard m["n"]?.intValue == question else { continue }
                switch m["t"]?.stringValue {
                case "sound": answered(m)
                case "line":
                    guard case .text = kind, let start = m["start"]?.doubleValue, let text = m["text"]?.stringValue else { continue }
                    let end = m["end"]?.doubleValue ?? start + max(1.5, Double(text.count) * 0.07)
                    SpokenLines.tidy([SpokenLine(start: start, end: end, text: text)]).forEach { voice?.add($0) }
                default: break
                }
            }
        }
    }

    private func answered(_ m: SyncJSON) {
        guard let kind else { return }
        if m["none"]?.boolValue == true {
            noes += 1
            if noes > 2 { refuse(kind) } else { againAt = FilmClock.now + 3 }
            return
        }
        if m["over"]?.boolValue == true {
            // The TV opens the film anew, or something else.
            againAt = FilmClock.now + 1
            return
        }
        noes = 0
        guard case .track = kind else { return }
        let zero = m["zero"]?.doubleValue ?? 0
        if let url = m["url"]?.stringValue.flatMap(URL.init(string:)), RemoteWire.reachable(url) {
            var headers: [String: String] = [:]
            if case .object(let h)? = m["headers"] { headers = h.compactMapValues(\.stringValue) }
            sound?.play(.address(url, headers: headers, index: m["index"]?.intValue ?? 1), zero: zero)
        } else if m["url"] == nil {
            let new = SoundPipe()
            pipe = new
            sound?.play(.pipe(new), zero: zero)
        } else { refuse(kind) }
    }
}
#endif
