import Foundation
import Observation
import Libmpv

/// Puts a subtitle from an addon on the voices by itself. It listens to what the player has already loaded, so it
/// costs no data: pieces of it are written to a small file, a second, silent player turns that into plain sound, and
/// `VoiceDetector` says where somebody speaks. `HeardVoices` then finds the shift that puts the subtitle there.
@MainActor
@Observable
final class SubtitleSync {
    enum State { case off, listening, moved, inTime, unsure, undone }

    private(set) var state = State.off
    /// What is added to the subtitle's times now, in seconds, on top of the viewer's own delay.
    private(set) var shift = 0.0
    /// The viewer's own delay.
    var own = 0.0 { didSet { push() } }
    /// Called when a subtitle was moved, with the shift.
    @ObservationIgnored var onMoved: ((Double) -> Void)?

    @ObservationIgnored private weak var player: MPVPlayer?
    @ObservationIgnored private var plan = SyncPlan()
    @ObservationIgnored private var hearing = Hearing()
    @ObservationIgnored private var fits: [String: SubtitleFit] = [:]
    /// Subtitles the viewer moved or put back by hand: theirs stays.
    @ObservationIgnored private var left: Set<String> = []
    @ObservationIgnored private var address: String?
    @ObservationIgnored private var times: SubtitleTimes?
    @ObservationIgnored private var reading: Task<Void, Never>?
    @ObservationIgnored private var listening: Task<Void, Never>?
    @ObservationIgnored private var broken = 0
    /// What was heard before hasn't been held against this subtitle yet.
    @ObservationIgnored private var due = false

    init(player: MPVPlayer) { self.player = player }

    /// Another film.
    func clear() {
        newSound()
        reading?.cancel(); reading = nil
        fits = [:]; left = []
        address = nil; times = nil; broken = 0
        state = .off
        move(to: 0)
    }

    /// Another sound track: what was heard no longer counts, what was found does.
    func newSound() {
        listening?.cancel(); listening = nil
        plan.clear(); hearing = Hearing()
    }

    /// The viewer set the delay by hand: nothing moves by itself any more, only a known drift goes on.
    func leave() {
        guard let address else { return }
        left.insert(address)
        if state == .listening { state = .undone }
    }

    func undo() {
        guard let address else { return }
        left.insert(address); fits[address] = nil
        state = .undone
        move(to: 0)
    }

    func again() {
        guard let address else { return }
        left.remove(address); fits[address] = nil; broken = 0
        plan.again(); due = true
        state = .listening
        move(to: 0)
    }

    /// Once a second. `position` and `duration` in seconds; `calm`: playing or paused, with enough loaded.
    func tick(position: Double, duration: Double, calm: Bool) {
        guard let player else { return }
        let file = PlayerPreferences.shared.values.subtitleSync ? player.string("current-tracks/sub/external-filename") : nil
        let now = file.flatMap { $0.hasPrefix("http") ? $0 : nil }
        if now != address { turn(to: now) }
        guard let a = address else { return }
        if let fit = fits[a] { move(to: Self.wanted(fit, position)) }
        guard let t = times, !left.contains(a), broken < 3, calm, listening == nil else { return }
        guard plan.wants(position) else {
            if fits[a] == nil, state == .listening { state = .unsure }
            return
        }
        let piece = due ? nil : plan.next(position: position, duration: duration, loaded: loaded())
        guard due || piece != nil else { return }
        due = false
        let hearing = hearing
        listening = Task { [weak self] in
            let heard = await Task.detached(priority: .utility) { piece.flatMap { Self.listen(player, $0, hearing) } }.value
            guard let self, !Task.isCancelled else { return }
            if let heard, let piece {
                self.broken = 0
                self.hearing = heard.hearing
                self.plan.add(start: heard.start, voice: heard.voice, end: piece.to)
            }
            if heard != nil || piece == nil {
                // The same sound serves every subtitle of this film.
                let plan = self.plan
                let fit = await Task.detached(priority: .utility) { plan.fit(t) }.value
                guard !Task.isCancelled else { return }
                if self.address == a, !self.left.contains(a), let fit { self.found(a, fit, position) }
            } else {
                self.broken += 1
                if self.broken >= 3, self.fits[a] == nil { self.state = .unsure }
            }
            self.listening = nil
        }
    }

    private func turn(to new: String?) {
        address = new; times = nil
        reading?.cancel()
        guard let new, let url = URL(string: new) else { state = .off; move(to: 0); return }
        state = left.contains(new) ? .undone : fits[new] != nil ? .moved : .listening
        move(to: 0)
        plan.again(); due = true
        reading = Task { [weak self] in
            let data = try? await URLSession.shared.data(from: url).0
            let read = await Task.detached { data.flatMap { SubtitleTimes(file: $0) } }.value
            guard let self, !Task.isCancelled, self.address == new else { return }
            self.times = read
            if read == nil { self.state = .unsure }
        }
    }

    /// A subtitle that is right, or too close to it to tell, stays as it is.
    private static func wanted(_ fit: SubtitleFit, _ position: Double) -> Double {
        fit.rate == 1 && abs(fit.shift) < SyncPlan.same ? 0 : fit.delay(at: position)
    }

    private func found(_ a: String, _ fit: SubtitleFit, _ position: Double) {
        let known = fits[a]
        let before = own + (known.map { Self.wanted($0, position) } ?? 0), after = Self.wanted(fit, position)
        plan.settled(at: position, asBefore: known != nil && abs(after - before) < SyncPlan.worthSaying)
        fits[a] = fit
        state = after == 0 ? .inTime : .moved
        // Set by hand for another subtitle, or before the viewer asked to line this one up.
        if own != 0 { own = 0 }
        move(to: after)
        if abs(after - before) >= SyncPlan.worthSaying { onMoved?(after) }
    }

    private func move(to new: Double) {
        guard new != shift, new == 0 || abs(new - shift) >= 0.02 else { return }
        shift = new
        push()
    }

    private func push() { player?.setDouble("sub-delay", own + shift) }

    // MARK: Listening

    private func loaded() -> SyncPlan.Loaded? {
        guard let state = player?.node("demuxer-cache-state") as? [String: Any] else { return nil }
        let ranges = (state["seekable-ranges"] as? [Any] ?? []).compactMap { $0 as? [String: Any] }.compactMap { r -> ClosedRange<Double>? in
            guard let a = r["start"] as? Double, let b = r["end"] as? Double, b >= a else { return nil }
            return a...b
        }
        return .init(ranges: ranges, bytes: Double(state["total-bytes"] as? Int ?? 0), toTheEnd: state["eof"] as? Bool ?? false)
    }

    /// Where the piece really starts, and how likely somebody speaks from there on.
    nonisolated private static func listen(_ player: MPVPlayer, _ piece: SyncPlan.Piece, _ hearing: Hearing) -> (start: Double, voice: [Float], hearing: Hearing)? {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("listen-\(UUID().uuidString)", isDirectory: true)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let film = folder.appendingPathComponent("piece.mkv"), sound = folder.appendingPathComponent("piece.wav")
        guard let start = player.writeLoaded(from: piece.from, to: piece.to, path: film.path) else { return nil }
        play(film, into: sound)
        guard let wav = try? Data(contentsOf: sound), let samples = VoiceDetector.voiceChannel(wav: wav) else { return nil }
        var hearing = hearing
        let (from, voice) = hearing.hear(at: start, samples)
        return voice.isEmpty ? nil : (from, voice, hearing)
    }

    /// A second player without picture or loudspeaker: as fast as it can, into a file.
    nonisolated private static func play(_ film: URL, into sound: URL) {
        guard let mpv = mpv_create() else { return }
        for (k, v) in [
            ("config", "no"), ("terminal", "no"), ("vo", "null"), ("vid", "no"), ("sid", "no"), ("cache", "no"), ("audio-display", "no"),
            ("ao", "pcm"), ("ao-pcm-file", sound.path), ("audio-samplerate", String(VoiceDetector.rate)), ("audio-format", "s16"),
            ("audio-channels", "auto"), ("gapless-audio", "no"),
        ] { mpv_set_option_string(mpv, k, v) }
        // The file is only complete once the player is gone.
        defer { mpv_terminate_destroy(mpv) }
        guard mpv_initialize(mpv) >= 0 else { return }
        let load: [String] = ["loadfile", film.path]
        var words: [UnsafePointer<CChar>?] = load.map { UnsafePointer(strdup($0)) }
        words.append(nil)
        mpv_command(mpv, &words)
        for word in words where word != nil { free(UnsafeMutablePointer(mutating: word)) }
        let end = Date().addingTimeInterval(30)
        while Date() < end {
            let id = mpv_wait_event(mpv, 1).pointee.event_id
            if id == MPV_EVENT_END_FILE || id == MPV_EVENT_SHUTDOWN { break }
        }
    }
}
