import XCTest
import SwiftUI
import Network
import WebKit
@testable import StreamForge

/// Opens the app's pages one after the other with sample titles; run.sh photographs the simulator.
@MainActor
final class ScreensTests: XCTestCase {
    private let shots = URL(fileURLWithPath: "/tmp/sf-shots")

    private func wait(_ seconds: Double) async { try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000)) }

    /// Asks run.sh for a picture and waits until it was taken.
    private func shoot(_ name: String, after seconds: Double) async {
        await wait(seconds)
        let ask = shots.appendingPathComponent(name + ".ask")
        try? Data().write(to: ask)
        for _ in 0..<240 where FileManager.default.fileExists(atPath: ask.path) { await wait(0.5) }
        print("SHOT \(name) remote open: \(RemotePhone.shared.isOpen) missed: \(FileManager.default.fileExists(atPath: ask.path))")
    }

    private func title(_ id: String, _ tmdb: Int, _ name: String, _ year: Int, _ type: MediaType, _ genres: [String]) -> MediaItem {
        func art(_ kind: String) -> URL? { URL(string: "https://images.metahub.space/\(kind)/medium/\(id)/img") }
        return MediaItem(id: "stremio:" + id, type: type, title: name, year: year, poster: art("poster"), backdrop: art("background"), logo: art("logo"),
                         genres: genres, imdbID: id, tmdbID: tmdb, origin: .stremio(addonID: "com.linvo.cinemeta", metaID: id))
    }

    private var presenter: UIViewController? {
        UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows).first(where: \.isKeyWindow)?.rootViewController
    }

    private func page<V: View>(_ name: String, seconds: Double, _ view: V) async {
        let host = UIHostingController(rootView: NavigationStack { view.navigationBarTitleDisplayMode(.inline) }
            .environment(AppSettings.shared).environment(DispatcharrStore.shared).environment(AddonManager.shared).environment(LibraryStore.shared)
            .environment(TorrentEngine.shared).environment(TraktService.shared).environment(PlayerCoordinator.shared).environment(AppRouter.shared)
            .environment(ProfileStore.shared).environment(GuideStore.shared).environment(ReminderCenter.shared).environment(DownloadManager.shared)
            .preferredColorScheme(.dark).tint(Theme.accent))
        host.modalPresentationStyle = UIModalPresentationStyle.fullScreen
        host.overrideUserInterfaceStyle = .dark
        presenter?.present(host, animated: false)
        await shoot(name, after: seconds)
        host.dismiss(animated: false)
        await wait(1)
    }

    /// Against the real sync server that run.sh starts: a first account, then the dashboard signed in with it.
    func testDashboard() async throws {
        let server = "http://127.0.0.1:8484"
        let setup = try await ServerSync.shared.setup(serverURL: server)
        XCTAssertTrue(setup.setup.needsSetup)
        await page("sign-in", seconds: 3, ServerSyncView())
        await page("create-account", seconds: 4, ServerSignUpView(url: server, username: "sara", password: "sample-password"))
        try await ServerSync.shared.createAccount(serverURL: server, username: "mohamed", password: "sample-password")
        XCTAssertTrue(ServerSync.shared.isAdmin)
        do {
            try await ServerSync.shared.signIn(serverURL: server, username: "nobody", password: "sample-password")
            XCTFail("signed in without an account")
        } catch SyncServerError.noAccount {}
        try await ServerAdmin.addUser("sara", password: "sample-password", admin: false)
        await page("account", seconds: 4, ServerSyncView())
        await page("dashboard", seconds: 8, ServerDashboardView())
        // The page signs in by itself only when the hand-over worked: the server then saw this device open it.
        let web = try await ServerAdmin.users()
        XCTAssertEqual(web.count, 2)
        try await channelFilter(server)
        await ServerSync.shared.signOut()
    }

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

    /// Live TV with the made-up playlist of sample.py (run.sh starts it), and the filter in the app and on the web page.
    private func channelFilter(_ server: String) async throws {
        struct Row: Decodable { var id: String; var loading: Bool; var checking: Bool }
        struct List: Decodable { var playlists: [Row] }
        let sync = ServerSync.shared, store = DispatcharrStore.shared
        let body = ["label": "Sample channels", "url": "http://127.0.0.1:8485/sample.m3u", "address": server]
        let id = try JSONDecoder().decode(Row.self, from: await sync.extraRequest("POST", "api/playlists", body: JSONEncoder().encode(body))).id
        func settled(_ busy: (Row) -> Bool) async throws {
            while let row = try JSONDecoder().decode(List.self, from: await sync.extraRequest("GET", "api/playlists")).playlists.first, busy(row) { await wait(0.5) }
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
        ScreensTour.filter = ChannelFilter(picks: [.country: "EG", .state: "ok"])
        await page("filter-chosen", seconds: 4, LiveTVView())
        ScreensTour.filter = ChannelFilter()
        let signIn = try XCTUnwrap(sync.dashboardSignIn)
        for (name, address) in [("filter-web-playlists", "/#/playlists"), ("filter-web", "/#/channels?id=\(id)&state=blocked")] {
            await page(name, seconds: 6, WebPicture(url: URL(string: server + address)!, token: signIn.token))
        }
    }

    private struct SavedCalendar: Codable { var profile: UUID; var at: Date; var entries: [Release] }

    func testTour() async throws {
        let dune = title("tt15239678", 693134, "Dune: Part Two", 2024, .movie, ["Science Fiction", "Adventure"])
        let oppenheimer = title("tt15398776", 872585, "Oppenheimer", 2023, .movie, ["Drama", "History"])
        let severance = title("tt11280740", 95396, "Severance", 2022, .series, ["Drama", "Mystery"])
        let shogun = title("tt2788316", 126308, "Shōgun", 2024, .series, ["Drama", "War"])
        let bear = title("tt14452776", 136315, "The Bear", 2022, .series, ["Drama", "Comedy"])
        let library = LibraryStore.shared, router = AppRouter.shared, remote = RemotePhone.shared

        // Sample dates: the calendar is about what comes next, which changes every week.
        func day(_ n: Int) -> String {
            let f = DateFormatter()
            f.locale = Locale(identifier: "en_US_POSIX")
            f.dateFormat = "yyyy-MM-dd"
            return f.string(from: Calendar.current.date(byAdding: .day, value: n, to: Date())!)
        }
        func episode(_ s: Int, _ e: Int, _ name: String) -> EpisodeRef { EpisodeRef(id: "s\(s)e\(e)", season: s, episode: e, title: name) }
        FileStore.save(SavedCalendar(profile: ProfileStore.shared.activeProfileID, at: Date(), entries: [
            Release(item: bear, date: day(-3), kind: .episode, episode: episode(5, 1, "Sample episode")),
            Release(item: severance, date: day(0), kind: .episode, episode: episode(3, 1, "Sample episode")),
            Release(item: shogun, date: day(1), kind: .episode, episode: episode(2, 4, "Sample episode")),
            Release(item: dune, date: day(5), kind: .home),
            Release(item: severance, date: day(7), kind: .episode, episode: episode(3, 2, "Sample episode")),
        ]), "calendar.json")

        _ = try? await AddonManager.shared.install(from: "https://v3-cinemeta.strem.io/manifest.json")
        for item in [shogun, bear, dune, severance] where !library.isFavorite(item) { library.toggleFavorite(item) }
        library.updateProgress(item: oppenheimer, episode: nil, position: 4_300, duration: 10_800)
        library.updateProgress(item: severance, episode: episode(1, 3, "In Perpetuity"), position: 1_500, duration: 3_300)

        await shoot("home", after: 25)
        router.push(.pick)
        await shoot("pick", after: 12)
        router.paths[.home] = NavigationPath()
        await wait(1)
        router.push(.calendar)
        await shoot("calendar", after: 6)
        router.paths[.home] = NavigationPath()
        await wait(1)
        router.push(.detail(dune))
        await shoot("title", after: 12)
        router.paths[.home] = NavigationPath()

        await wait(1)
        router.push(.watchTogether)
        await shoot("watch-together", after: 3)
        router.paths[.home] = NavigationPath()
        await wait(1)
        router.push(.settings)
        await shoot("settings", after: 3)
        router.paths[.home] = NavigationPath()

        await page("check", seconds: 25, SelfCheckView())
        let csv = FileManager.default.temporaryDirectory.appendingPathComponent("watchlist.csv")
        try "Date,Name,Year,Letterboxd URI\n2026-01-02,Dune: Part Two,2024,https://boxd.it/a\n2026-01-03,Oppenheimer,2023,https://boxd.it/b\n".write(to: csv, atomically: true, encoding: .utf8)
        ListImport.shared.open([csv])
        await page("import", seconds: 3, ImportListsView())
        AutoDownloads.shared.set(severance, true)
        await page("episodes", seconds: 3, AutoDownloadsView())

        await page("media-servers", seconds: 3, MediaServersSettingsView())
        await page("control-d", seconds: 3, ControlDSettingsView())

        func tv(_ name: String) -> RemotePhone.TV { .init(id: name, name: name, endpoint: .hostPort(host: "127.0.0.1", port: 9)) }
        remote.isOpen = true
        await wait(2)
        remote.tvs = [tv("Bedroom"), tv("Living room")]
        await shoot("remote-tvs", after: 2)
        remote.pairing = .init(tv: tv("Living room"), code: "482913", key: Data())
        await shoot("remote-pair", after: 2)
        remote.pairing = nil
        remote.connected = "Living room"
        remote.stateAt = Date()
        remote.state = RemoteState(tab: .home, title: nil, arrows: true, player: nil)
        await shoot("remote-arrows", after: 2)
        remote.stateAt = Date()
        remote.state = RemoteState(tab: .home, title: nil, arrows: false,
                                   player: RemotePlaying(title: dune.title, subtitle: "2024", poster: dune.poster, item: dune, position: 3_720, duration: 9_960,
                                                         audio: [RemoteTrack(id: 1, name: "English", on: true), RemoteTrack(id: 2, name: "French", on: false)],
                                                         subtitles: [RemoteTrack(id: 1, name: "Arabic", on: true)]))
        await shoot("remote-playing", after: 5)
        remote.isOpen = false
        await shoot("remote-bar", after: 4)
    }
}
