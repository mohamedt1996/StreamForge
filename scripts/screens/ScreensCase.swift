import XCTest
import SwiftUI
#if os(iOS)
import WebKit
#endif
@testable import StreamForge

/// What the tours of the iPhone and Apple TV apps share: run.sh photographs the simulator when asked.
@MainActor
class ScreensCase: XCTestCase {
    private let shots = URL(fileURLWithPath: "/tmp/sf-shots")
    #if os(tvOS)
    private let prefix = "tv-"
    #else
    private let prefix = ""
    #endif

    func wait(_ seconds: Double) async { try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000)) }

    /// Asks run.sh for a picture and waits until it was taken.
    func shoot(_ name: String, after seconds: Double) async {
        await wait(seconds)
        let ask = shots.appendingPathComponent(prefix + name + ".ask")
        try? Data().write(to: ask)
        for _ in 0..<240 where FileManager.default.fileExists(atPath: ask.path) { await wait(0.5) }
        print("SHOT \(prefix + name) missed: \(FileManager.default.fileExists(atPath: ask.path))")
    }

    private var presenter: UIViewController? {
        UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows).first(where: \.isKeyWindow)?.rootViewController
    }

    func page<V: View>(_ name: String, seconds: Double, _ view: V) async {
        let host = show(view)
        await shoot(name, after: seconds)
        await close(host)
    }

    private func show(_ view: some View) -> UIViewController {
        let host = UIHostingController(rootView: NavigationStack { inline(view) }
            .environment(AppSettings.shared).environment(DispatcharrStore.shared).environment(AddonManager.shared).environment(LibraryStore.shared)
            .environment(TorrentEngine.shared).environment(TraktService.shared).environment(PlayerCoordinator.shared).environment(AppRouter.shared)
            .environment(ProfileStore.shared).environment(GuideStore.shared).environment(ReminderCenter.shared).environment(DownloadManager.shared)
            .preferredColorScheme(.dark).tint(Theme.accent))
        host.modalPresentationStyle = UIModalPresentationStyle.fullScreen
        host.overrideUserInterfaceStyle = .dark
        presenter?.present(host, animated: false)
        return host
    }

    private func close(_ host: UIViewController) async {
        host.dismiss(animated: false)
        await wait(1)
    }

    private func inline(_ view: some View) -> some View {
        #if os(iOS)
        view.navigationBarTitleDisplayMode(.inline)
        #else
        view
        #endif
    }

    #if os(iOS)
    /// The server's web page at one of its addresses, signed in.
    private struct WebPicture: UIViewRepresentable {
        var url: URL, token: String
        func makeUIView(context: Context) -> WKWebView {
            let config = WKWebViewConfiguration()
            config.websiteDataStore = .nonPersistent()
            config.userContentController.addUserScript(WKUserScript(source: "sessionStorage.setItem('sf_token', '\(token)')", injectionTime: .atDocumentStart, forMainFrameOnly: true))
            let web = WKWebView(frame: .zero, configuration: config)
            web.load(URLRequest(url: url))
            return web
        }
        func updateUIView(_ web: WKWebView, context: Context) {}
    }
    #endif

    /// Live TV with the made-up playlist of sample.py (run.sh starts it), and the filter in the app and on the web page.
    func channelFilter(_ server: String) async throws {
        struct Row: Decodable { var id: String; var loading: Bool; var checking: Bool }
        struct List: Decodable { var playlists: [Row] }
        let sync = ServerSync.shared, store = DispatcharrStore.shared
        func playlists() async throws -> [Row] { try JSONDecoder().decode(List.self, from: await sync.extraRequest("GET", "api/playlists")).playlists }
        if try await playlists().isEmpty {
            let body = ["label": "Sample channels", "url": "http://127.0.0.1:8485/sample.m3u?at=203.0.113.5:8485", "address": server]
            _ = try await sync.extraRequest("POST", "api/playlists", body: JSONEncoder().encode(body))
        }
        let id = try await playlists()[0].id
        func settled(_ busy: (Row) -> Bool) async throws {
            while let row = try await playlists().first, busy(row) { await wait(0.5) }
        }
        try await settled(\.loading)
        for _ in 0..<2 { // two failures in a row count as dead
            _ = try await sync.extraRequest("POST", "api/playlists/\(id)/check", body: Data("{}".utf8))
            try await settled(\.checking)
        }
        await sync.syncNow()
        await store.refreshAll(force: true)
        for _ in 0..<40 where store.channels.isEmpty { await wait(0.5) }
        XCTAssertEqual(store.channels.count, 20)
        XCTAssertEqual(store.channels.filter { $0.state == "blocked" }.count, 4)

        await page("filter-live", seconds: 6, LiveTVView())
        await page("filter-sheet", seconds: 3, ChannelFilterSheet(filter: .constant(ChannelFilter(picks: [.country: "EG"])), channels: store.channels))
        ScreensTour.filter = Self.playable
        await page("filter-chosen", seconds: 4, LiveTVView())
        ScreensTour.filter = ChannelFilter()
        try await live(Self.playable.apply(store.channels))
        #if os(iOS)
        let signIn = try XCTUnwrap(sync.dashboardSignIn)
        for (name, address) in [("filter-web-playlists", "/#/playlists"), ("filter-web", "/#/channels?id=\(id)&state=blocked")] {
            await page(name, seconds: 6, WebPicture(url: URL(string: server + address)!, token: signIn.token))
        }
        #endif
    }
    private static let playable = ChannelFilter(picks: [.country: "EG", .state: "ok"])

    private func line(_ kbps: Int) async throws { _ = try await URLSession.shared.data(from: URL(string: "http://127.0.0.1:8485/speed/\(kbps)")!) }

    /// Some sample channels answer only to the headers that the playlist names: nothing may ask without them.
    private func settings() async throws {
        let (data, _) = try await URLSession.shared.data(from: URL(string: "http://127.0.0.1:8485/refused")!)
        XCTAssertEqual(String(decoding: data, as: UTF8.self), "[]", "asked without the channel's connection settings")
        XCTAssertEqual(ScreensTour.player?.livePlan?.own["User-Agent"]?.hasPrefix("Sample Box/"), true)
    }

    /// The system lets the app read plain http by itself, wherever it is. Nobody has to answer.
    private func plainHTTP() async {
        for host in ["203.0.113.5", ProcessInfo.processInfo.environment["SF_LOCAL"] ?? "localhost", "localhost", "sample.example"] {
            var code = 0
            do { _ = try await URLSession.shared.data(for: URLRequest(url: URL(string: "http://\(host):8485/refused")!, timeoutInterval: 15)) } catch { code = (error as NSError).code }
            print("LIVE http \(host) \(code)")
            XCTAssertNotEqual(code, NSURLErrorAppTransportSecurityRequiresSecureConnection, host)
        }
    }

    /// Opens the first of the channels, as a tap on it does.
    private func open(_ list: [XCChannel]) throws -> UIViewController {
        XCTAssertEqual(list.map(\.name), ["Nile News (1080p)", "Nile Cinema HD", "Alexandria TV (576p)"])
        PlayerCoordinator.shared.playChannel(try XCTUnwrap(list.first), in: list)
        let request = try XCTUnwrap(PlayerCoordinator.shared.current)
        PlayerCoordinator.shared.current = nil // shown here, not by the app underneath
        return show(PlayerView(request: request))
    }

    private func playing(_ name: String, _ height: Int? = nil, within seconds: Double) async {
        let end = Date().addingTimeInterval(seconds)
        var now = ""
        while Date() < end {
            if let p = ScreensTour.player {
                let shown = p.livePlan.flatMap { plan in plan.master.map { $0.variants[plan.index].height ?? 0 } } ?? 0
                now = "\(p.currentChannel?.name ?? "-") \(shown)p started \(p.hasStarted) waiting \(p.isBuffering) \(p.errorText ?? "")"
                if p.currentChannel?.name == name, shown == height ?? shown, p.hasStarted, !p.isBuffering { return print("LIVE", now) }
            }
            await wait(0.5)
        }
        XCTFail("\(name) in \(height ?? 0)p, but: \(now)")
    }

    /// Plays the filtered channels: the next one is the filter's next, and a slow line brings the lower quality.
    private func live(_ list: [XCChannel]) async throws {
        await plainHTTP()
        try await line(0)
        let host = try open(list)
        await playing(list[0].name, 360, within: 60)
        await shoot("live-1-high", after: 3)
        ScreensTour.player?.zap(1)
        await playing(list[1].name, 360, within: 40)
        ScreensTour.player?.zap(1)
        await playing(list[2].name, 360, within: 40)
        try await line(700)
        await playing(list[2].name, 180, within: 90)
        await shoot("live-2-low", after: 3)
        try await line(0)
        try await settings()
        await close(host)
    }

    /// The player with its picture.
    func picture() async throws {
        await wait(12)
        let host = try open(Self.playable.apply(DispatcharrStore.shared.channels))
        await playing("Nile News (1080p)", within: 60)
        await shoot("live-3-picture", after: 4)
        await close(host)
    }

    /// The app just opened, with the sync server out of reach (run.sh saw to that) and the playlist saved before.
    func away() async throws {
        let sync = ServerSync.shared, store = DispatcharrStore.shared
        XCTAssertTrue(sync.isSignedIn)
        await wait(30)
        XCTAssertFalse(sync.homePrompt, "asks for Tailscale just because the app opened")
        XCTAssertEqual(store.channels.count, 20)
        ScreensTour.filter = Self.playable
        await page("away-1-live", seconds: 4, LiveTVView())
        ScreensTour.filter = ChannelFilter()
        let list = Self.playable.apply(store.channels)
        try await line(0)
        let host = try open(list)
        await playing(list[0].name, within: 60) // in the quality for the slow line it remembers
        ScreensTour.player?.zap(1)
        await playing(list[1].name, within: 40)
        await shoot("away-2-playing", after: 3)
        XCTAssertFalse(sync.homePrompt, "asks for Tailscale for a channel that plays without the server")
        try await settings()
        await close(host)
        await sync.syncNow()
        for _ in 0..<40 where !sync.homePrompt { await wait(0.5) }
        XCTAssertTrue(sync.homePrompt, "doesn't ask for Tailscale when the server itself is needed")
        await shoot("away-3-sync", after: 2)
    }
}
