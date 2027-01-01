#if os(iOS)
import AVFoundation

/// Reads the film's subtitles aloud with one of the device's own voices, each line when it is said on the TV.
@MainActor
final class FilmVoice {
    private let engine = AVAudioEngine()
    private let player = AVAudioPlayerNode()
    private let pace = AVAudioUnitTimePitch()
    private let synthesizer = AVSpeechSynthesizer()
    private let voice: AVSpeechSynthesisVoice
    private var format: AVAudioFormat?
    private var triedAt = -Double.infinity

    private(set) var lines: [SpokenLine] = []
    /// Lines turned into sound ahead of their moment, by when they begin. Nil: the voice has nothing to say for it.
    private var sounds: [Double: AVAudioPCMBuffer?] = [:]
    private var making: SpokenLine?
    /// Lines up to here are done with, in film seconds.
    private var past = -Double.infinity
    /// Until when the voice is busy.
    private var free = -Double.infinity
    private var turn: Int?
    private var later = 0.0
    private(set) var isPlaying = false
    /// What is said now, or was last.
    private(set) var now: SpokenLine?

    /// Turning a line into sound takes a moment, and a busy scene has many of them.
    private static let ahead = 25.0

    /// The best voice on this device for a language; nil when there is none.
    static func voice(_ language: String) -> AVSpeechSynthesisVoice? {
        let all = AVSpeechSynthesisVoice.speechVoices().filter { SpokenLanguage.code($0.language) == language && !$0.voiceTraits.contains(.isNoveltyVoice) }
        // The better recording first, then the accent iOS uses for the language here.
        let own = AVSpeechSynthesisVoice(language: language)?.language
        return all.max { a, b in
            (a.quality.rawValue, a.language == own ? 1 : 0) < (b.quality.rawValue, b.language == own ? 1 : 0)
        }
    }

    /// Languages that this device can speak.
    static func languages() -> Set<String> { Set(AVSpeechSynthesisVoice.speechVoices().compactMap { SpokenLanguage.code($0.language) }) }

    init?(language: String) {
        guard let voice = Self.voice(language) else { return nil }
        self.voice = voice
        engine.attach(player)
        engine.attach(pace)
    }

    // MARK: Lines

    /// Those of another file or film.
    func set(_ new: [SpokenLine]) {
        lines = new
        sounds = [:]
        now = nil
        turn = nil
    }

    /// One more, as the TV finds it in the film.
    func add(_ line: SpokenLine) {
        if let i = lines.firstIndex(where: { $0.start == line.start }) {
            guard !lines[i].text.contains(line.text) else { return }
            lines[i].text += " " + line.text
            lines[i].end = max(lines[i].end, line.end)
            sounds[line.start] = nil
        } else {
            lines.insert(line, at: lines.firstIndex { $0.start > line.start } ?? lines.endIndex)
        }
    }

    func close() {
        synthesizer.stopSpeaking(at: .immediate)
        player.stop()
        engine.stop()
    }

    /// The sound output changed, or a call is over.
    func outputChanged() {
        engine.stop()
        triedAt = -.infinity
        turn = nil
    }

    // MARK: Following

    /// A few times a second. `later`: how much later than the picture the listener wants to hear it.
    func follow(_ clock: FilmClock, later: Double) {
        guard clock.isReady, let film = clock.position(at: FilmClock.now) else { return }
        // Silence between the lines also keeps iOS from putting the app to sleep.
        run(format)
        let want = film - later
        if turn != clock.turns || abs(later - self.later) > 0.2 {
            turn = clock.turns
            player.stop()
            past = want - 0.7
            free = -.infinity
            now = nil
        }
        self.later = later
        sounds = sounds.filter { $0.key > want - 10 && $0.key < want + Self.ahead * 3 }
        make(from: max(past, want - 0.7), to: want + Self.ahead * max(1, clock.rate))
        isPlaying = clock.rate > 0 && engine.isRunning
        guard isPlaying else { return }
        while let i = lines.firstIndex(where: { $0.start > past }), lines[i].start <= want + 0.05 * clock.rate, free <= want + 0.05 * clock.rate {
            let line = lines[i]
            // Not turned into sound yet: wait for it, until it is too late.
            guard let made = sounds[line.start] else {
                if want - line.start < SpokenTurn.latest { return }
                past = line.start
                continue
            }
            past = line.start
            guard let sound = made else { continue }
            // While the film runs faster there is as much less time.
            let length = Double(sound.frameLength) / sound.format.sampleRate * clock.rate
            guard let plan = SpokenTurn.plan(line, length: length, free: want, next: i + 1 < lines.count ? lines[i + 1].start : nil) else { continue }
            run(sound.format)
            guard engine.isRunning, format == sound.format else { return }
            pace.rate = Float(plan.pace * max(1, clock.rate))
            player.scheduleBuffer(sound, at: nil, options: .interrupts)
            if !player.isPlaying { player.play() }
            free = want + length / plan.pace
            now = line
            return
        }
    }

    private func run(_ wanted: AVAudioFormat?) {
        guard let wanted = wanted ?? AVAudioFormat(standardFormatWithSampleRate: 22_050, channels: 1) else { return }
        // Without an output, such as during a call, the engine ends the app instead of saying so.
        let out = engine.outputNode.outputFormat(forBus: 0)
        guard out.sampleRate > 0, out.channelCount > 0 else { return }
        if format != wanted {
            player.stop()
            engine.connect(player, to: pace, format: wanted)
            engine.connect(pace, to: engine.mainMixerNode, format: wanted)
            format = wanted
        }
        guard !engine.isRunning, FilmClock.now - triedAt > 1 else { return }
        triedAt = FilmClock.now
        // Fails during a phone call; the next time will do.
        try? engine.start()
    }

    // MARK: Turning lines into sound

    /// What the synthesizer hands over, on a thread of its own.
    private final class Pieces: @unchecked Sendable {
        private let lock = NSLock()
        private var samples: [Float] = []
        private var rate = 22_050.0

        func add(_ piece: AVAudioPCMBuffer) {
            let n = Int(piece.frameLength)
            var new: [Float] = []
            if let data = piece.floatChannelData { new = Array(UnsafeBufferPointer(start: data[0], count: n)) }
            else if let data = piece.int16ChannelData { new = UnsafeBufferPointer(start: data[0], count: n).map { Float($0) / 32_768 } }
            else if let data = piece.int32ChannelData { new = UnsafeBufferPointer(start: data[0], count: n).map { Float($0) / 2_147_483_648 } }
            lock.lock()
            samples += new
            rate = piece.format.sampleRate
            lock.unlock()
        }

        /// One sound, without the silence around the words.
        func whole() -> AVAudioPCMBuffer? {
            lock.lock()
            defer { lock.unlock() }
            guard let begin = samples.firstIndex(where: { abs($0) > 0.004 }), let end = samples.lastIndex(where: { abs($0) > 0.004 }), end > begin,
                  let format = AVAudioFormat(standardFormatWithSampleRate: rate, channels: 1),
                  let out = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(end - begin + 1)), let to = out.floatChannelData else { return nil }
            out.frameLength = out.frameCapacity
            samples.withUnsafeBufferPointer { to[0].update(from: $0.baseAddress! + begin, count: end - begin + 1) }
            return out
        }
    }

    /// One at a time, the next one first.
    private func make(from: Double, to: Double) {
        guard making == nil, let line = lines.first(where: { $0.start > from && sounds[$0.start] == nil }), line.start < to else { return }
        making = line
        let words = AVSpeechUtterance(string: line.text)
        words.voice = voice
        let pieces = Pieces()
        Self.write(words, with: synthesizer, to: pieces) { Task { @MainActor [weak self] in self?.made(line, pieces) } }
        // Some voices never say that they are done.
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: 5_000_000_000)
            self?.made(line, pieces)
        }
    }

    private nonisolated static func write(_ words: AVSpeechUtterance, with synthesizer: AVSpeechSynthesizer, to pieces: Pieces, done: @escaping @Sendable () -> Void) {
        synthesizer.write(words) { buffer in
            // An empty one says that it was the last.
            if let piece = buffer as? AVAudioPCMBuffer, piece.frameLength > 0 { pieces.add(piece) } else { done() }
        }
    }

    private func made(_ line: SpokenLine, _ pieces: Pieces) {
        guard making == line else { return }
        making = nil
        // More of the same moment may have come in meanwhile.
        guard lines.contains(line) else { return }
        sounds[line.start] = .some(pieces.whole())
    }
}
#endif
