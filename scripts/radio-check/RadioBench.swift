import XCTest
import SwiftUI
import AVFoundation
import MediaPlayer
import AppIntents
@testable import StreamForge

/// Plays radio in the real app on a simulator.
@MainActor
final class RadioBench: ScreensCase {
    private let radio = RadioPlayer.shared
    private let local = "http://127.0.0.1:8486"
    private func say(_ words: String) { print("RADIO \(words)") }
    private var now: String { "\(radio.station?.name ?? "-") playing=\(radio.isPlaying) waiting=\(radio.isWaiting) song=\(radio.song ?? "-") error=\(radio.errorText ?? "-")" }

    private func bench(_ path: String, _ name: String = "Bench FM", country: String = "EG") -> RadioStation { RadioStation(id: "bench" + path, name: name, address: local + path, country: country) }
    private func heard(_ seconds: Double = 30) async -> Bool {
        for _ in 0..<Int(seconds * 4) { if radio.isPlaying, !radio.isWaiting { return true }; await wait(0.25) }
        return false
    }
    private func seen() async throws -> [String: Int] {
        try JSONSerialization.jsonObject(with: await URLSession.shared.data(from: URL(string: local + "/seen")!).0) as? [String: Int] ?? [:]
    }
    private func mark(_ name: String) { try? Data().write(to: URL(fileURLWithPath: "/tmp/sf-shots/" + name)) }

    func test1Pages() async throws {
        let library = LibraryStore.shared
        UserDefaults.standard.set("EG", forKey: "radio.country")
        let egypt = try await RadioDirectory.shared.search(RadioQuery(country: "EG"))
        XCTAssertGreaterThan(egypt.count, 50)
        await page("radio-egypt", seconds: 8, RadioView())
        for s in egypt.prefix(6) { library.toggleFavorite(s) }
        XCTAssertEqual(library.favoriteRadio.count, 6)
        radio.play(library.favoriteRadio[0])
        let ok = await heard(); XCTAssertTrue(ok, now)
        await wait(4); say("favorite: \(now)")
        await page("radio-favorites", seconds: 3, RadioView())
        #if os(iOS)
        await shoot("radio-bar", after: 2)
        await page("radio-home", seconds: 6, HomeView())
        await page("radio-live", seconds: 3, LiveTVView())
        await page("radio-sheet", seconds: 3, RadioSheet())
        #endif
    }

    /// What the lock screen, a headset and a car are told.
    func test2System() async throws {
        let library = LibraryStore.shared
        let favorites = library.favoriteRadio
        XCTAssertEqual(favorites.count, 6)
        radio.play(favorites[1]); _ = await heard()
        let info = MPNowPlayingInfoCenter.default().nowPlayingInfo ?? [:]
        say("told: \(info[MPMediaItemPropertyTitle] ?? "-") | \(info[MPMediaItemPropertyArtist] ?? "-") | live \(info[MPNowPlayingInfoPropertyIsLiveStream] ?? "-") | picture \((info[MPMediaItemPropertyArtwork] as? MPMediaItemArtwork)?.bounds.size ?? .zero)")
        XCTAssertEqual(info[MPMediaItemPropertyTitle] as? String, favorites[1].name)
        XCTAssertNotNil(info[MPMediaItemPropertyArtwork])
        radio.next(); XCTAssertEqual(radio.station?.id, favorites[2].id)
        radio.previous(); radio.previous(); XCTAssertEqual(radio.station?.id, favorites[0].id)
        radio.previous(); XCTAssertEqual(radio.station?.id, favorites[5].id, "around")
        XCTAssertEqual(MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPMediaItemPropertyTitle] as? String, favorites[5].name)
        let center = MPRemoteCommandCenter.shared()
        XCTAssertTrue(center.nextTrackCommand.isEnabled && center.previousTrackCommand.isEnabled && center.playCommand.isEnabled)
        radio.pause(); await wait(1)
        XCTAssertFalse(radio.isPlaying); XCTAssertEqual(MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPNowPlayingInfoPropertyPlaybackRate] as? Double, 0)
        radio.toggle(); let ok = await heard(); XCTAssertTrue(ok, now)

        // A call, and a navigation prompt that stops the sound.
        func interrupt(_ type: AVAudioSession.InterruptionType, resume: Bool = false) {
            NotificationCenter.default.post(name: AVAudioSession.interruptionNotification, object: AVAudioSession.sharedInstance(),
                userInfo: [AVAudioSessionInterruptionTypeKey: type.rawValue, AVAudioSessionInterruptionOptionKey: resume ? AVAudioSession.InterruptionOptions.shouldResume.rawValue : 0])
        }
        interrupt(.began); await wait(2); XCTAssertFalse(radio.isPlaying)
        interrupt(.ended, resume: true); await wait(1); let back = await heard(); XCTAssertTrue(back, "after a call: \(now)"); say("after a call: \(now)")
        radio.pause(); interrupt(.began); interrupt(.ended, resume: true); await wait(2); XCTAssertFalse(radio.isPlaying, "paused by the person stays paused")
    }

    func test3Titles() async throws {
        let sung = "عمرو دياب - تملي معاك"
        for (path, country, expected) in [("/utf8", "EG", sung), ("/old", "EG", sung), ("/latin", "FR", "Beyoncé - Déjà vu"), ("/emoji", "US", "Party 🎉 - Song")] {
            radio.play(bench(path, country: country)); let ok = await heard(); XCTAssertTrue(ok, now); await wait(3)
            say("title \(path): \(radio.song ?? "-") sound out: \(radio.engine?.bench("current-ao") ?? "-")")
            XCTAssertEqual(radio.song, expected)
        }
    }

    func test4BreaksOff() async throws {
        radio.play(bench("/utf8")); _ = await heard()
        _ = try await URLSession.shared.data(from: URL(string: local + "/cut")!)
        await wait(3); say("cut: \(now)")
        await wait(22); XCTAssertTrue(radio.isPlaying && !radio.isWaiting, now); say("after the cut: \(now)")
        radio.play(RadioStation(id: "none", name: "Nobody", address: "http://127.0.0.1:9/none"))
        await wait(12); XCTAssertNotNil(radio.errorText); say("nobody: \(now)")
    }

    #if os(iOS)
    func test5Background() async throws {
        radio.play(bench("/utf8")); _ = await heard()
        mark("away"); await wait(6)
        let before = try await seen()["/utf8"] ?? 0, began = Date()
        for _ in 0..<6 { await wait(10); say("state \(UIApplication.shared.applicationState.rawValue) (2: background) \(now) heard \(radio.engine?.bench("time-pos") ?? "-")") }
        XCTAssertEqual(UIApplication.shared.applicationState, .background)
        let went = (try await seen()["/utf8"] ?? 0) - before
        say("background: \(Int(Date().timeIntervalSince(began))) s, \(went) s fetched")
        XCTAssertGreaterThan(went, 50)
        // The station breaks off while the app is in the background: back by itself.
        _ = try await URLSession.shared.data(from: URL(string: local + "/cut")!)
        await wait(25); XCTAssertTrue(radio.isPlaying && !radio.isWaiting, now); say("cut in the background: \(now) left \(UIApplication.shared.backgroundTimeRemaining)")
        radio.next(); await wait(1); say("next in the background: \(now)")
        mark("back"); await wait(6)
    }
    #endif

    func test6Siri() async throws {
        let query = StationQuery()
        let found = try await query.entities(matching: "nogoum")
        print("SIRI nogoum: \(found.prefix(4).map(\.name))"); XCTAssertFalse(found.isEmpty)
        let suggested = try await query.suggestedEntities(); print("SIRI knows: \(suggested.map(\.name))")
        let intent = PlayStationIntent(); intent.station = found[0]
        _ = try await intent.perform(); print("SIRI plays: \(now)"); XCTAssertEqual(radio.station?.id, found[0].id)
        radio.stop()
        _ = try await PlayRadioIntent().perform(); print("SIRI plays the last one: \(now)"); XCTAssertTrue(radio.isPlaying)
    }

    func test7FilmTakesTheSound() async throws {
        radio.play(bench("/utf8")); _ = await heard()
        radio.makeWay(); XCTAssertFalse(radio.isPlaying); XCTAssertNotNil(radio.station)
        radio.toggle(); let ok = await heard(); XCTAssertTrue(ok)
        radio.stop(); XCTAssertNil(radio.station); XCTAssertNil(MPNowPlayingInfoCenter.default().nowPlayingInfo)
    }

    func test8Sample() async throws {
        var played = 0, all = 0
        for (kind, query) in [("egypt", RadioQuery(country: "EG")), ("arabic", RadioQuery(language: "arabic")), ("world", RadioQuery()), ("quran", RadioQuery(genre: "quran"))] {
            for s in try await RadioDirectory.shared.search(query).prefix(12) {
                all += 1
                radio.play(s); let began = Date(), ok = await heard()
                if ok { played += 1; await wait(2.5) }
                print("SAMPLE \(kind) \(ok ? "OK" : "NO") \(Int(Date().timeIntervalSince(began)))s \(s.name) [\(s.codec ?? "-")] song=\(radio.song ?? "-") error=\(radio.errorText ?? "-")")
            }
        }
        radio.stop()
        print("SAMPLE DONE \(played) of \(all)")
        XCTAssertGreaterThan(Double(played), Double(all) * 0.85)
    }
}
