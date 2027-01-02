import XCTest
import AVKit
@testable import StreamForge

@MainActor
final class PiPBench: XCTestCase {
    private func until(_ seconds: Double, _ what: () -> Bool) async -> Double? {
        let from = Date()
        while Date().timeIntervalSince(from) < seconds {
            if what() { return Date().timeIntervalSince(from) }
            try? await Task.sleep(nanoseconds: 50_000_000)
        }
        return nil
    }
    private func run(_ name: String, _ path: String, live: Bool = false) async {
        let source = PlaybackSource(id: path, kind: .direct(URL(string: "http://127.0.0.1:8099" + path)!, headers: [:]), title: name, provider: "Bench")
        var request = PlaybackRequest(item: MediaItem(id: path, type: .movie, title: name, origin: .tmdb(id: 0)), source: source)
        if live { request.channelID = 1 }
        let model = PlayerModel(request: request)
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first!
        let window = UIWindow(windowScene: scene); window.rootViewController = UIViewController(); window.makeKeyAndVisible()
        let host = model.pip.hostView; host.frame = window.bounds; window.rootViewController!.view.addSubview(host)
        model.start()
        defer { model.stop(); window.isHidden = true }
        guard await until(60, { model.hasStarted && model.position > 3 }) != nil else { print("PIP \(name): doesn't play: \(model.errorText ?? "-") \(model.statusText ?? "-")"); return }
        let before = model.position
        model.togglePictureInPicture()
        var said: [String] = []
        let on = await until(110) { if let t = model.toast, said.last != t { said.append(t) }; return model.pip.isActive || !model.pip.isStarting }
        try? await Task.sleep(nanoseconds: 300_000_000); if let t = model.toast, said.last != t { said.append(t) }
        let active = model.pip.isActive
        if active { try? await Task.sleep(nanoseconds: 4_000_000_000); model.togglePictureInPicture() }
        let back = await until(30) { model.hasStarted && !model.isPaused && model.errorText == nil && (live || model.position > before - 3) }
        let at = model.position; try? await Task.sleep(nanoseconds: 3_000_000_000)
        print("PIP \(name): \(active ? "STARTED" : "NOT STARTED") after \(on.map { String(format: "%.1f", $0) } ?? "60+") s, said \(said), from \(Int(before)); back \(back.map { String(format: "%.1f", $0) } ?? "never"), at \(Int(at)), 3 s later \(String(format: "%.1f", model.position - at)) more, error \(model.errorText ?? "none")")
    }
    func testBench() async {
        print("PIP supported \(PiPController.isSupported), state \(UIApplication.shared.applicationState.rawValue)")
        await run("HLS", "/hls/list.m3u8")
        await run("slow film", "/slow.mkv")
        await run("channel, one connection", "/one.ts", live: true)
        await run("mkv named mp4", "/lies.mp4")
        await run("channel again", "/one.ts", live: true)
        await run("slow film again", "/slow.mkv")
        await run("HLS again", "/hls/list.m3u8")
    }
}
