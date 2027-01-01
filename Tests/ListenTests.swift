import XCTest
@testable import StreamForge

final class ListenTests: XCTestCase {
    // MARK: Staying in step

    /// A sound that starts `delay` after it was told to, whose clock runs `drift` too slow, seen with an error of up to 8 ms.
    private struct Sound {
        var delay: Double
        var drift = 0.0
        var speed = 1.0
        var position = 0.0
        var silentUntil = 0.0

        mutating func run(_ dt: Double, now: Double) {
            let playing = min(dt, max(0, now - silentUntil))
            position += playing * speed * (1 - drift)
        }
    }

    private func follow(_ sound: inout Sound, for seconds: Double, jumpAt: Double? = nil) -> [(at: Double, off: Double)] {
        var step = SoundStep(), now = 0.0, film = 100.0, out: [(Double, Double)] = [], wobble = 0.0
        func act(_ a: SoundStep.Act) {
            switch a {
            case .nothing: break
            case .speed(let v): sound.speed = v
            case .jump(let beyond):
                sound.position = film + beyond
                sound.silentUntil = now + sound.delay
                sound.speed = 1
            }
        }
        act(step.begin(at: 0))
        while now < seconds {
            now += 0.1
            film += 0.1
            sound.run(0.1, now: now)
            if let jumpAt, abs(now - jumpAt) < 0.05 {
                film += 300
                act(step.begin(at: now))
            }
            wobble = (wobble + 0.618).truncatingRemainder(dividingBy: 1)
            act(step.next(error: film - sound.position + (wobble - 0.5) * 0.016, at: now))
            out.append((now, film - sound.position))
        }
        return out
    }

    func testSettlesQuicklyAndStays() {
        for delay in [0.0, 0.15, 0.6] {
            var sound = Sound(delay: delay, drift: 0.0002)
            let way = follow(&sound, for: 60, jumpAt: 30)
            for (at, off) in way where (at > 6 && at < 29.9) || at > 36 { XCTAssertLessThan(abs(off), 0.02, "\(delay) at \(at)") }
        }
    }

    func testJumpsOnlyWhenItMust() {
        var step = SoundStep()
        XCTAssertEqual(step.begin(at: 0), .jump(beyond: 0.05))
        XCTAssertEqual(step.next(error: 5, at: 0.2), .nothing)
        for i in 0..<30 {
            let act = step.next(error: 0.001, at: 0.5 + Double(i) / 10)
            XCTAssertEqual(act, .nothing)
        }
        // 0.2 s off after a while: made up for without a jump.
        var last = SoundStep.Act.nothing
        for i in 0..<5 { let a = step.next(error: 0.2, at: 4 + Double(i) / 10); if a != .nothing { last = a } }
        XCTAssertEqual(last, .speed(1.01))
        for i in 0..<5 { let a = step.next(error: -0.6, at: 5 + Double(i) / 10); if a != .nothing { last = a } }
        guard case .jump = last else { return XCTFail("\(last)") }
    }

    // MARK: Lines

    func testReadsSubtitleFiles() {
        let srt = "1\r\n00:00:02,000 --> 00:00:04,500\r\nHello <i>there</i>,\r\nhow are you?\r\n\r\n2\r\n01:00:31,250 --> 01:00:33,000 X1:40\r\n- Fine.\r\n- And you?\r\n3\r\n01:00:40,000 --> 01:00:41,000\r\n[door closes]\r\n"
        XCTAssertEqual(SpokenLines.parse(srt), [
            SpokenLine(start: 2, end: 4.5, text: "Hello there, how are you?"),
            SpokenLine(start: 3631.25, end: 3633, text: "Fine. And you?"),
        ])
        let vtt = "WEBVTT\n\nNOTE hello\n\n00:02.000 --> 00:04.000 line:90%\nمرحبا يا صديقي\n"
        XCTAssertEqual(SpokenLines.parse(vtt), [SpokenLine(start: 2, end: 4, text: "مرحبا يا صديقي")])
        let ass = "[Script Info]\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nDialogue: 0,0:00:01.00,0:00:02.50,Default,,0,0,0,,{\\i1}One, two{\\i0}\\Nthree\nDialogue: 0,0:00:01.00,0:00:02.50,Sign,,0,0,0,,{\\pos(1,2)}EXIT\n"
        XCTAssertEqual(SpokenLines.parse(ass), [SpokenLine(start: 1, end: 2.5, text: "One, two three")])
    }

    func testSaysOnlyWhatIsSaid() {
        XCTAssertEqual(SpokenLines.spoken("JOHN: Get (coughs) down!"), "Get down!")
        XCTAssertEqual(SpokenLines.spoken("- MAN 2: Who?\n- Me"), "Who? Me")
        XCTAssertEqual(SpokenLines.spoken("- Who\n- Me"), "Who. Me")
        XCTAssertEqual(SpokenLines.spoken("♪ La la la ♪"), "")
        XCTAssertEqual(SpokenLines.spoken("Listen: it's 10:30."), "Listen: it's 10:30.")
        XCTAssertEqual(SpokenLines.spoken("STOP RIGHT THERE! NOW."), "Stop right there! Now.")
        XCTAssertEqual(SpokenLines.spoken("..."), "")
        XCTAssertEqual(SpokenLines.spoken("(موسيقى)\n‏أين كنت؟"), "أين كنت؟")
        XCTAssertEqual(SpokenLines.spoken("Tom &amp; Jerry"), "Tom & Jerry")
    }

    func testReadsOldLetters() {
        XCTAssertEqual(SpokenLines.decode(Data([0xe3, 0xd1, 0xcd, 0xc8, 0xc7]), language: "ar"), "مرحبا")
        XCTAssertEqual(SpokenLines.decode(Data("é".utf8), language: "fr"), "é")
        XCTAssertEqual(SpokenLines.decode(Data([0xe9]), language: "fr"), "é")
    }

    func testPlansWhatToSay() {
        let line = SpokenLine(start: 10, end: 12, text: "a")
        // Time enough.
        XCTAssertEqual(SpokenTurn.plan(line, length: 1.5, free: 0, next: 13), SpokenTurn(begin: 10, pace: 1))
        // In a pause it may take longer than the subtitle shows.
        XCTAssertEqual(SpokenTurn.plan(line, length: 4, free: 0, next: nil), SpokenTurn(begin: 10, pace: 1))
        // Faster, to be done when the next one begins.
        XCTAssertEqual(SpokenTurn.plan(line, length: 2.6, free: 0, next: 12)?.pace ?? 0, 1.3, accuracy: 0.001)
        // Never so fast that nobody understands it.
        XCTAssertEqual(SpokenTurn.plan(line, length: 9, free: 0, next: 12)?.pace, 1.6)
        // After the line before, and not at all when it is long over.
        XCTAssertEqual(SpokenTurn.plan(line, length: 1, free: 11, next: 13), SpokenTurn(begin: 11, pace: 1))
        XCTAssertNil(SpokenTurn.plan(line, length: 1, free: 12.5, next: 13))
    }

    func testKnowsLanguages() {
        XCTAssertEqual(SpokenLanguage.code("fre"), "fr")
        XCTAssertEqual(SpokenLanguage.code("ara"), "ar")
        XCTAssertEqual(SpokenLanguage.code("pt-BR"), "pt")
        XCTAssertEqual(SpokenLanguage.code("pob"), "pt")
        XCTAssertEqual(SpokenLanguage.code("ger"), "de")
        XCTAssertEqual(SpokenLanguage.code("en"), "en")
        XCTAssertNil(SpokenLanguage.code("und"))
        XCTAssertNil(SpokenLanguage.code(nil))
    }
}
