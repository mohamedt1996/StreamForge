import XCTest
import SwiftUI
import AVFoundation
@testable import StreamForge

/// The real iPhone app listens to the real TV app, which runs in an emulator on the same Mac (iphone.sh).
@MainActor
final class ListenBench: XCTestCase {
    private let remote = RemotePhone.shared, listener = FilmListener.shared
    private let desk = URL(fileURLWithPath: "/tmp/sf-listen")

    private func wait(_ s: Double) async { try? await Task.sleep(nanoseconds: UInt64(s * 1e9)) }
    private func say(_ s: String) { print("LISTEN " + s); fflush(stdout) }
    private func until(_ what: String, _ seconds: Double = 40, _ ok: () -> Bool) async -> Bool {
        let begin = Date()
        while Date().timeIntervalSince(begin) < seconds {
            if ok() { say("OK    \(what) after \(String(format: "%.1f", Date().timeIntervalSince(begin))) s"); return true }
            await wait(0.1)
        }
        say("WRONG \(what): player \(String(describing: remote.state.player?.title)) shares \(String(describing: remote.state.player?.shares)) status \(listener.status) kind \(String(describing: listener.kind)) connected \(String(describing: remote.connected)) clock \(remote.clock.isReady) error \(remote.error ?? "-")")
        XCTFail(what)
        return false
    }
    private func ask(_ name: String, _ seconds: Double = 60) async {
        let file = desk.appendingPathComponent(name + ".ask")
        try? Data().write(to: file)
        for _ in 0..<Int(seconds * 5) where FileManager.default.fileExists(atPath: file.path) { await wait(0.2) }
    }
    private func play(_ name: String) {
        let item = MediaItem(id: "bench:" + name, type: .other, title: name, origin: .tmdb(id: 0))
        let source = PlaybackSource(id: name, kind: .direct(URL(string: "http://10.0.2.2:8090/" + name)!, headers: [:]), title: name, provider: "Test", filename: name)
        XCTAssertTrue(remote.takes(PlaybackRequest(item: item, source: source)))
    }
    /// How far off the sound was by the listener's own view, sampled for a while.
    private func watch(_ what: String, _ seconds: Double) async {
        var all: [Double] = [], lost = 0
        for _ in 0..<Int(seconds * 10) {
            if listener.status == .playing, let off = listener.off { all.append(off * 1000) } else { lost += 1 }
            await wait(0.1)
        }
        let s = all.sorted()
        guard s.count > 10 else { say("WRONG \(what): hardly heard, status \(listener.status)"); return XCTFail(what) }
        let worst = s.map(abs).max()!
        say("\(abs(s[s.count / 2]) < 15 && lost < 30 ? "OK   " : "WRONG") \(what): off by median \(String(format: "%.1f", s[s.count / 2])) ms, 5% \(String(format: "%.1f", s[s.count / 20])), 95% \(String(format: "%.1f", s[s.count * 19 / 20])), worst \(String(format: "%.1f", worst)) ms, not in step for \(Double(lost) / 10) s, answers within \(String(format: "%.1f", (remote.clock.uncertainty ?? 0) * 1000)) ms")
    }

    func testListen() async throws {
        try? FileManager.default.createDirectory(at: desk, withIntermediateDirectories: true)
        // The home page's trailers leave a slow Mac nothing for the rest.
        AppSettings.shared.values.trailerAutoplayStored = false
        AppRouter.shared.tab = .settings
        await wait(5)
        say("voices: \(FilmVoice.languages().sorted().joined(separator: " "))")
        remote.isOpen = true
        remote.connect(address: "127.0.0.1")
        guard await until("number shown", 30, { remote.pairing != nil }) else { return }
        await ask("allow")
        remote.confirmPairing()
        guard await until("connected", 40, { remote.isActive }) else { return }
        play("film.mkv")
        guard await until("film plays on the TV", 60, { (remote.state.player?.position ?? 0) > 3 && remote.state.player?.shares == true }) else { return }
        say("audio \(remote.state.player!.audio) subtitles \(remote.state.player!.subtitles)")
        await ask("shot-remote")
        say("remote connected \(remote.isActive), still \(String(describing: remote.state.player?.position))")
        listener.start(.init(language: "fr", aloud: false, track: nil))
        say("started: \(listener.status)")
        _ = await until("French in step", 40) { listener.status == .playing && listener.off != nil }
        let out = AVAudioSession.sharedInstance()
        say("output \(listener.output) loud \(listener.isLoud) latency \(out.outputLatency) buffer \(out.ioBufferDuration) later \(listener.later)")
        // For the recording: nothing added.
        while listener.later > 0.001 { listener.nudge(-0.05) }
        await ask("record-french-start")
        await watch("French", 25)
        remote.act("toggle"); await wait(3)
        say("\(listener.status == .waiting ? "OK   " : "WRONG") paused: \(listener.status)")
        remote.act("toggle"); await wait(1.5)
        await watch("after a pause", 8)
        remote.act("seek", 150); await wait(1)
        _ = await until("in step after a jump forward", 20) { listener.status == .playing && listener.off != nil }
        await watch("after a jump forward", 8)
        remote.act("seekBy", -10); await wait(1)
        _ = await until("in step after a jump back", 20) { listener.status == .playing && listener.off != nil }
        await watch("after a jump back", 8)
        await ask("shot-playing")
        // With the screen off.
        await ask("away", 20)
        _ = await until("app in the background", 20) { UIApplication.shared.applicationState == .background }
        await wait(3)
        say("\(remote.isActive && listener.isOn ? "OK   " : "WRONG") still connected in the background, app is \(UIApplication.shared.applicationState == .background ? "there" : "not there")")
        await watch("in the background", 15)
        await ask("record-stop")
        await ask("back", 20)
        // Aloud: each line when it is due.
        for language in ["ar", "en"] {
            listener.start(.init(language: language, aloud: true, track: nil))
            guard await until("reading \(language)", 30, { listener.line != nil }) else { continue }
            var last = listener.line, late: [Double] = []
            for _ in 0..<250 {
                await wait(0.05)
                if listener.line != last, let line = listener.line, let n = line.split(whereSeparator: { !$0.isNumber }).first.flatMap({ Int($0) }), let at = remote.clock.position(at: FilmClock.now) {
                    last = line
                    late.append(at - Double(n * 4 - 1))
                }
            }
            say("\(late.count >= 2 && late.dropFirst().allSatisfy { abs($0 - listener.later) < 0.3 } ? "OK   " : "WRONG") \(language) aloud: begun \(late.map { String(format: "%.2f", $0) }) s after the line, last: \(last ?? "-")")
            await ask("shot-aloud-" + language)
        }
        listener.start(.init(language: "ar", aloud: false, track: nil))
        _ = await until("Arabic in step", 30) { listener.status == .playing && listener.off != nil }
        // The next film goes on in the same language by itself.
        play("film.mp4")
        _ = await until("the next film in Arabic", 60) { remote.state.player?.title == "film.mp4" && listener.status == .playing && listener.off != nil }
        await watch("next film", 10)
        play("hls/master.m3u8")
        _ = await until("no Arabic there in MKV, but in HLS", 60) { remote.state.player?.title == "hls/master.m3u8" && listener.status == .playing && listener.off != nil }
        await watch("HLS", 10)
        play("film.ts")
        _ = await until("says so when it can't", 60) { if case .failed = listener.status { remote.state.player?.title == "film.ts" } else { false } }
        await ask("shot-failed")
        remote.act("stop"); await wait(2)
        say("\(listener.status == .waiting ? "OK   " : "WRONG") waits when nothing plays: \(listener.status)")
        listener.stop()
        XCTAssertFalse(listener.isOn)
    }
}
