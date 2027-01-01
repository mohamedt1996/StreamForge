import XCTest
@testable import StreamForge

final class SubtitleSyncTests: XCTestCase {
    private func clock(_ t: Double, _ comma: String = ",") -> String {
        String(format: "%02d:%02d:%02d%@%03d", Int(t) / 3600, Int(t) / 60 % 60, Int(t) % 60, comma, Int((t * 1000).rounded()) % 1000)
    }

    // MARK: Reading subtitles

    func testReadsTimesAndLeavesOutWhatNobodySays() throws {
        var lines: [(Double, Double, String)] = (0..<30).map { i -> (Double, Double, String) in
            let from = 10 + Double(i) * 5
            return (from, from + 2.5, "مرحبا بك")
        }
        lines[3].2 = "[door slams]"
        lines[4].2 = "<i>♪ la la la ♪</i>"
        lines[5].2 = "(SIGHS) <i>Well…</i>"
        lines[6].2 = "Downloaded from www.OpenSubtitles.org"
        lines[7] = (44, 47, "overlaps the one before")
        var srt = ""
        for (i, line) in lines.enumerated() { srt += "\(i + 1)\r\n\(clock(line.0)) --> \(clock(line.1))\r\n\(line.2)\r\n\r\n" }
        let times = try XCTUnwrap(SubtitleTimes(file: Data(srt.utf8)))
        XCTAssertEqual(times.count, 27)
        XCTAssertEqual(times.from[0], 10, accuracy: 1e-6); XCTAssertEqual(times.to[0], 12.5, accuracy: 1e-6)
        for gone in [25.0, 30, 40] { XCTAssertFalse(times.from.contains(gone)) }
        XCTAssertTrue(times.from.contains(35))
        for i in 1..<times.count { XCTAssertGreaterThan(times.from[i], times.to[i - 1]) }
        let wide: Data = try XCTUnwrap(srt.data(using: String.Encoding.utf16))
        XCTAssertEqual(SubtitleTimes(file: wide)?.count, 27)
    }

    func testReadsTheOtherKindsToo() throws {
        var vtt = "WEBVTT\n\nSTYLE\n::cue { color: red }\n\n"
        for i in 0..<25 {
            let from = clock(Double(i) * 4, ".").dropFirst(3), to = clock(Double(i) * 4 + 2, ".").dropFirst(3)
            vtt += "\(from) --> \(to) line:90%\nHello\n\n"
        }
        XCTAssertEqual(SubtitleTimes(file: Data(vtt.utf8))?.count, 25)
        var ass = "[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
        for i in 0..<25 { ass += String(format: "Dialogue: 0,0:00:%02d.50,0:00:%02d.25,Default,,0,0,0,,{\\i1}Hello, you\\Nthere\n", i * 2, i * 2 + 1) }
        let times = try XCTUnwrap(SubtitleTimes(file: Data(ass.utf8)))
        XCTAssertEqual(times.count, 25); XCTAssertEqual(times.from[1], 2.5, accuracy: 1e-6); XCTAssertEqual(times.to[1], 3.25, accuracy: 1e-6)
        XCTAssertNil(SubtitleTimes(file: Data("<html>Not found</html>".utf8)))
        XCTAssertNil(SubtitleTimes(file: Data("1\n00:00:01,000 --> 00:00:02,000\nToo little\n".utf8)))
    }

    // MARK: Matching

    /// The same numbers in every run.
    private struct Chance {
        var seed: UInt64 = 7
        mutating func next() -> Double { seed = (seed &* 1103515245 &+ 12345) & 0x7fffffff; return Double(seed) / Double(0x7fffffff) }
        mutating func bell() -> Double { (0..<12).reduce(-6.0) { s, _ in s + next() } }
    }
    private var chance = Chance()
    private lazy var film: SubtitleTimes = {
        var from: [Double] = [], to: [Double] = [], t = 0.0
        while t < 5400 {
            t += 0.3 + chance.next() * chance.next() * 12; from.append(t)
            t += 0.9 + chance.next() * 3; to.append(t)
        }
        return SubtitleTimes(from: from, to: to)
    }()
    /// What a detector that is often wrong hears in the film.
    private func heard(from: Double, seconds: Double, gap: ClosedRange<Double>? = nil) -> [Float] {
        (0..<Int(seconds * 50)).map { i in
            let t = from + Double(i) / 50
            if let gap, gap.contains(t) { return .nan }
            let k = film.to.firstIndex { $0 > t }
            let speaks = k.map { t > film.from[$0] + 0.05 && t < film.to[$0] - 0.2 } ?? false
            return Float((speaks ? 0.75 : 0.25) + 0.35 * chance.bell())
        }
    }
    /// The film's subtitle as it comes when it's early or late, or made for another number of pictures a second.
    private func off(_ shift: Double, _ rate: Double = 1) -> SubtitleTimes {
        SubtitleTimes(from: film.from.map { ($0 - shift) / rate }, to: film.to.map { ($0 - shift) / rate })
    }

    func testBringsAShiftedSubtitleBack() throws {
        for shift in [0, 2.3, -7.75, 41, -58] {
            let fit = try XCTUnwrap(HeardVoices(start: 1200, voice: heard(from: 1200, seconds: 120)).match(off(shift)))
            XCTAssertEqual(fit.delay(at: 1260), shift, accuracy: 0.3)
            XCTAssertTrue(SyncPlan.sure(fit, seconds: 120), "\(shift): \(fit)")
        }
    }

    func testBringsAnotherSpeedBack() throws {
        for rate in [25025.0 / 24000, 24000.0 / 25025, 25.0 / 24] {
            let fit = try XCTUnwrap(HeardVoices(start: 3000, voice: heard(from: 3000, seconds: 180)).match(off(1.5, rate)))
            XCTAssertTrue(SyncPlan.sure(fit, seconds: 180), "\(rate): \(fit)")
            let right = SubtitleFit(shift: 1.5, rate: rate)
            XCTAssertEqual(fit.delay(at: 3090), right.delay(at: 3090), accuracy: 0.35)
            // Ten minutes on it is still close: the speed was found too.
            XCTAssertEqual(fit.delay(at: 3690), right.delay(at: 3690), accuracy: 1)
        }
    }

    func testLeavesAnotherFilmsSubtitleAlone() throws {
        let from = (0..<900).map { Double($0) * 6.1 + sin(Double($0) * 1.7) }
        let other = SubtitleTimes(from: from, to: from.enumerated().map { $1 + 1.5 + abs(sin(Double($0) * 0.9)) })
        let fit = try XCTUnwrap(HeardVoices(start: 1200, voice: heard(from: 1200, seconds: 240)).match(other))
        XCTAssertFalse(SyncPlan.sure(fit, seconds: 240), "\(fit)")
        XCTAssertNil(HeardVoices(start: 0, voice: [Float](repeating: .nan, count: 100)).match(film))
    }

    func testWaitsWhileHardlyAnybodySpeaks() throws {
        var fit = try XCTUnwrap(HeardVoices(start: 1200, voice: heard(from: 1200, seconds: 300, gap: 1225...1500)).match(off(2)))
        XCTAssertLessThan(fit.lines, 12)
        fit.lead = 1; fit.margin = 1; fit.score = 1
        XCTAssertFalse(SyncPlan.sure(fit, seconds: 300))
    }

    func testAHoleInWhatWasHeardDoesNoHarm() throws {
        let fit = try XCTUnwrap(HeardVoices(start: 1200, voice: heard(from: 1200, seconds: 200, gap: 1250...1300)).match(off(5)))
        XCTAssertEqual(fit.delay(at: 1300), 5, accuracy: 0.3)
    }

    // MARK: What to listen to

    func testListensToWhatIsLoadedAroundTheViewer() throws {
        var plan = SyncPlan()
        func loaded(_ a: Double, _ b: Double, rate: Double = 250_000) -> SyncPlan.Loaded { .init(ranges: [a...b], bytes: (b - a) * rate, toTheEnd: false) }
        // Nothing while the film itself waits for data.
        XCTAssertNil(plan.next(position: 1000, duration: 6000, loaded: loaded(990, 1005)))
        XCTAssertNil(plan.next(position: 1000, duration: 6000, loaded: nil))
        XCTAssertEqual(plan.next(position: 1000, duration: 6000, loaded: loaded(980, 1100)), .init(from: 980.5, to: 1000.5))
        plan.add(start: 979, voice: [Float](repeating: 0, count: 21 * 50), end: 1000.5)
        // On from there, without hearing the last seconds again.
        XCTAssertEqual(plan.next(position: 1001, duration: 6000, loaded: loaded(980, 1100)), .init(from: 1001, to: 1021))
        // A film of 70 Mbit/s comes in smaller pieces.
        XCTAssertEqual(SyncPlan().next(position: 1000, duration: 6000, loaded: loaded(980, 1020, rate: 9e6)), .init(from: 980.5, to: 984.5))
        // The rest of a film, however short.
        XCTAssertEqual(SyncPlan().next(position: 5980, duration: 5991, loaded: loaded(5970, 5990)), .init(from: 5970.5, to: 5990))
    }

    func testLooksAgainLaterAndGivesUpInTime() {
        let silence = [Float](repeating: 0, count: 1000)
        var plan = SyncPlan()
        XCTAssertTrue(plan.wants(100))
        plan.settled(at: 100)
        XCTAssertFalse(plan.wants(400)); XCTAssertTrue(plan.wants(700))
        // A second look without an answer ends, and what was found stays.
        for i in 0..<13 { plan.add(start: 700 + Double(i) * 20, voice: silence, end: 720 + Double(i) * 20) }
        XCTAssertFalse(plan.wants(720)); XCTAssertFalse(plan.wants(1300)); XCTAssertTrue(plan.wants(1700))
        // The same answer again and again: looks grow rarer. Another one: back to the start.
        plan.settled(at: 1300, asBefore: true); XCTAssertFalse(plan.wants(2000)); XCTAssertTrue(plan.wants(3300))
        plan.settled(at: 3300); XCTAssertTrue(plan.wants(3800))
        // What is heard twice counts once.
        var twice = SyncPlan()
        twice.add(start: 0, voice: silence, end: 20); twice.add(start: 10, voice: silence, end: 30); twice.add(start: 5, voice: silence, end: 25)
        XCTAssertEqual(twice.progress, 30, accuracy: 1e-6)
        // A film whose voices never fit.
        var hopeless = SyncPlan()
        for i in 0..<31 { hopeless.add(start: Double(i) * 20, voice: silence, end: Double(i + 1) * 20) }
        XCTAssertFalse(hopeless.wants(300))
    }

    // MARK: Hearing

    /// Something like a voice from 4 to 8 s: a buzz with its overtones that comes and goes four times a second.
    private func sound() -> [Float] {
        var seed: UInt64 = 1
        return (0..<8000 * 12).map { i in
            seed = (seed &* 1103515245 &+ 12345) & 0x7fffffff
            let noise = (Double(seed) / Double(0x7fffffff) - 0.5) * 0.01, t = Double(i) / 8000
            guard (4...8).contains(t) else { return Float(noise) }
            let pitch = 2 * Double.pi * (130 * t + 4 * sin(2 * Double.pi * 0.7 * t))
            let buzz = (1...20).reduce(0.0) { $0 + sin(pitch * Double($1)) / Double($1) }
            let swell: Double = 0.5 - 0.5 * cos(2 * Double.pi * 4 * t)
            return Float(noise + buzz * swell * 0.15)
        }
    }

    func testHearsWhatTheReferenceHears() {
        let voice = VoiceDetector.listen(sound())
        XCTAssertEqual(voice.count, 1 + (8000 * 12 - 256) / 160)
        // From scripts/subsync/export.py, which holds the detector as it was taught.
        for (i, value) in Self.expected { XCTAssertEqual(voice[i], value, accuracy: 0.03, "at \(i)") }
    }

    func testHearsTheSameInSmallPieces() {
        let sound = sound(), whole = VoiceDetector.listen(sound)
        var hearing = Hearing()
        for at in stride(from: 0, to: 12, by: 4) {
            // Each begins a little late, as between two keyframes.
            let from = at * 8000 + (at > 0 ? 1600 : 0)
            let (start, voice) = hearing.hear(at: 100 + Double(from) / 8000, Array(sound[from..<(at + 4) * 8000]))
            XCTAssertEqual(start, 100, accuracy: 1e-3)
            if at == 8 {
                XCTAssertEqual(voice.count, whole.count)
                XCTAssertGreaterThan(Double(zip(voice, whole).filter { abs($0 - $1) < 0.2 }.count), 0.93 * Double(whole.count))
            }
        }
        // Elsewhere in the film it starts anew, and never holds more than half a minute.
        hearing.join(at: 500, sound); XCTAssertEqual(hearing.start, 500, accuracy: 1e-6); XCTAssertEqual(hearing.sound, sound)
        hearing.join(at: 512, sound); XCTAssertEqual(hearing.start, 500, accuracy: 1e-3)
        hearing.join(at: 524, sound); XCTAssertEqual(hearing.start, 506, accuracy: 1e-3); XCTAssertEqual(hearing.sound.count, 30 * 8000)
    }

    func testTakesTheMiddleChannelOfSurroundSound() throws {
        func wav(_ channels: Int, _ mask: Int, _ value: (Int) -> Int) -> Data {
            var d = Data()
            func put(_ v: Int, _ bytes: Int) { for i in 0..<bytes { d.append(UInt8(truncatingIfNeeded: v >> (8 * i))) } }
            d += Data("RIFF".utf8); put(60 + 200 * channels, 4); d += Data("WAVEfmt ".utf8); put(40, 4)
            put(0xfffe, 2); put(channels, 2); put(8000, 4); put(16000 * channels, 4); put(2 * channels, 2); put(16, 2); put(22, 2); put(16, 2); put(mask, 4)
            d += Data(count: 16); d += Data("data".utf8); put(200 * channels, 4)
            for _ in 0..<100 { for c in 0..<channels { put(value(c), 2) } }
            return d
        }
        XCTAssertEqual(try XCTUnwrap(VoiceDetector.voiceChannel(wav: wav(6, 0x60f) { $0 == 2 ? 16384 : 3277 }))[50], 0.5, accuracy: 1e-3)
        // An empty middle: everything together.
        XCTAssertEqual(try XCTUnwrap(VoiceDetector.voiceChannel(wav: wav(6, 0x60f) { $0 < 2 ? 16384 : 0 }))[50], 0.5 * 2 / 6, accuracy: 1e-3)
        XCTAssertEqual(try XCTUnwrap(VoiceDetector.voiceChannel(wav: wav(2, 3) { $0 == 0 ? -16384 : 0 }))[50], -0.25, accuracy: 1e-3)
        XCTAssertEqual(VoiceDetector.voiceChannel(wav: wav(1, 4) { _ in 1 })?.count, 100)
        XCTAssertNil(VoiceDetector.voiceChannel(wav: Data(count: 10)))
    }

    private static let expected: [Int: Float] = [20: 0.026, 100: 0.015, 150: 0.016, 190: 0.022, 210: 0.819, 250: 0.957, 300: 0.928, 330: 0.943, 370: 0.976, 395: 0.986, 420: 0.029, 500: 0.016, 580: 0.016]
}
