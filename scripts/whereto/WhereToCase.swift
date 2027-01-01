import XCTest
import SwiftUI
@testable import StreamForge

/// Opens real titles in the real app and asks for a picture. Tests only, never merged.
@MainActor
final class WhereToCase: XCTestCase {
    private let shots = URL(fileURLWithPath: "/tmp/sf-shots")
    private func wait(_ s: Double) async { try? await Task.sleep(nanoseconds: UInt64(s * 1_000_000_000)) }
    private func shoot(_ name: String, after s: Double) async {
        await wait(s)
        #if os(tvOS)
        let p = "tv-"
        #else
        let p = Locale.current.language.languageCode?.identifier == "ar" ? "ar-" : ""
        #endif
        let ask = shots.appendingPathComponent(p + name + ".ask")
        try? Data().write(to: ask)
        for _ in 0..<240 where FileManager.default.fileExists(atPath: ask.path) { await wait(0.5) }
        print("SHOT \(p + name) missed: \(FileManager.default.fileExists(atPath: ask.path))")
    }

    func testTitles() async throws {
        let settings = AppSettings.shared, router = AppRouter.shared
        print("LIVE automatic country \(WatchCountry.automatic), key \(!settings.effectiveTMDBKey.isEmpty)")
        settings.values.streamingCountryStored = "EG"
        await wait(8)
        let tmdb = MetadataService.shared.tmdb
        for (id, name, type) in [(632702, "Kira & El Gin", MediaType.movie), (139471, "Family Matter", .series), (84958, "Loki", .series)] {
            let found = try await tmdb.watchProviders(id: id, type: type).listing(in: "EG")
            print("LIVE \(name): \(found.offers.map { "\($0.name) \($0.kinds)" }) page \(found.page?.absoluteString ?? "-")")
            router.push(.detail(MediaItem(id: "bench:\(id)", type: type, title: name, tmdbID: id, origin: .tmdb(id: id))))
            await shoot("\(id)", after: 14)
            #if os(tvOS)
            // The row is further down: bring it up as the remote would.
            if let scroll = scrollView() { scroll.setContentOffset(CGPoint(x: 0, y: min(700, max(0, scroll.contentSize.height - scroll.bounds.height))), animated: false) }
            await shoot("\(id)-row", after: 2)
            #endif
            router.paths[router.tab] = NavigationPath()
            await wait(1)
        }
        let host = UIHostingController(rootView: NavigationStack { StreamingCountryList {} }.environment(settings).preferredColorScheme(.dark).tint(Theme.accent))
        host.modalPresentationStyle = .fullScreen
        presenter?.present(host, animated: false)
        await shoot("countries", after: 3)
        host.dismiss(animated: false)
        await wait(1)
        router.push(.settings)
        await shoot("settings", after: 3)
        router.paths[router.tab] = NavigationPath()
        // None of the services is installed here: the app's own addresses must say so, so that the website comes next.
        for app in StreamingApp.all {
            for step in app.steps(title: "Kira & El Gin", series: false, country: "EG", language: "en") where step.appOnly || step.url.scheme != "https" {
                let opened = await UIApplication.shared.open(step.url, options: step.appOnly ? [.universalLinksOnly: true] : [:])
                print("LIVE open \(app.key) \(step.url.absoluteString) appOnly \(step.appOnly): \(opened)")
            }
        }
        #if os(iOS)
        let site = URL(string: "https://www.netflix.com/search?q=Kira")!
        print("LIVE website opens: \(await UIApplication.shared.open(site))")
        await wait(1)
        #endif
    }

    private var presenter: UIViewController? {
        UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows).first(where: \.isKeyWindow)?.rootViewController
    }
    private func scrollView() -> UIScrollView? {
        func all(_ v: UIView) -> [UIScrollView] { ((v as? UIScrollView).map { [$0] } ?? []) + v.subviews.flatMap(all) }
        return presenter.flatMap { all($0.view) }.filter { $0.window != nil && $0.contentSize.height > $0.bounds.height + 100 && $0.bounds.width > 600 }.last
    }
}
