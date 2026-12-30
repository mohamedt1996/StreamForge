import SwiftUI

/// The home sync server answers on two addresses. The app uses whichever one works, and away from
/// home both are reached through Tailscale. Change the addresses here and in HomeServer.kt.
enum HomeServer {
    static let addresses = ["http://192.168.8.208:8484", "http://192.168.8.209:8484"]

    static let help = "StreamForge can't see your server. Open Tailscale and connect to it, then come back here. If you are at home, check that the server is on."

    private static let lock = NSLock()
    nonisolated(unsafe) private static var working = addresses[0]

    /// The address that answered last.
    static var current: String {
        get { lock.withLock { working } }
        set { lock.withLock { working = newValue } }
    }

    static func isHome(_ url: String) -> Bool {
        guard let base = SyncServerAPI.normalize(url) else { return false }
        return addresses.contains(base.absoluteString.lowercased())
    }

    /// On the home network: the sync server itself, or something next to it such as Dispatcharr.
    static func isNear(_ url: URL) -> Bool {
        guard let host = url.host else { return false }
        return addresses.contains { address in
            guard let home = URL(string: address)?.host, let dot = home.lastIndex(of: ".") else { return false }
            return host.hasPrefix(home[...dot]) && host.split(separator: ".").count == 4
        }
    }

    /// Only reachable from inside a home network (or through Tailscale).
    static func isPrivate(_ address: String) -> Bool {
        guard let host = URL(string: address)?.host else { return false }
        let n = host.split(separator: ".").compactMap { Int($0) }
        guard n.count == 4 else { return !host.contains(".") || host.hasSuffix(".local") || host.hasSuffix(".lan") }
        switch (n[0], n[1]) {
        case (10, _), (127, _), (192, 168), (172, 16...31), (100, 64...127): return true
        default: return false
        }
    }

    /// The server's playlists carry the address they were made with: point them at the one that works.
    static func live(_ url: URL?) -> URL? {
        guard let text = url?.absoluteString,
              let address = addresses.first(where: { text == $0 || text.hasPrefix($0 + "/") }) else { return url }
        return URL(string: current + text.dropFirst(address.count))
    }

    /// The addresses where a sync server answers now, both asked at once.
    static func answering() async -> [String] {
        await withTaskGroup(of: String?.self) { group in
            for address in addresses {
                group.addTask {
                    guard let url = URL(string: address) else { return nil }
                    // The body too: a hotel's sign-in page answers everything.
                    guard let (status, body) = try? await SyncServerAPI(base: url, token: nil).raw("GET", "healthz", timeout: 5),
                          status == 200, String(decoding: body, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines) == "ok" else { return nil }
                    return address
                }
            }
            var up: Set<String> = []
            for await address in group { if let address { up.insert(address) } }
            return addresses.filter(up.contains)
        }
    }

    #if os(iOS)
    /// Opens Tailscale, or its App Store page when it isn't installed.
    @MainActor
    static func openTailscale(_ openURL: OpenURLAction) {
        openURL(URL(string: "tailscale://")!) { opened in
            if !opened { openURL(URL(string: "https://apps.apple.com/app/id1470499037")!) }
        }
    }
    #endif
}

/// For the player's error panel.
struct OpenTailscaleButton: View {
    @Environment(\.openURL) private var openURL

    var body: some View {
        #if os(iOS)
        Button("Open Tailscale") { HomeServer.openTailscale(openURL) }.buttonStyle(.borderedProminent).tint(Theme.accent)
        #endif
    }
}

/// Shown when the home server answers on neither of its addresses. Closes by itself once it does.
struct TailscaleAlert: ViewModifier {
    @Environment(\.openURL) private var openURL
    @Environment(PlayerCoordinator.self) private var player
    private var sync: ServerSync { .shared }

    func body(content: Content) -> some View {
        content
            .alert("Can't see your server", isPresented: Binding(
                get: { sync.homePrompt && player.current == nil }, // Never over a film.
                set: { if !$0, player.current == nil { sync.homePrompt = false } }
            )) {
                #if os(iOS)
                Button("Open Tailscale") { HomeServer.openTailscale(openURL) }
                #endif
                Button("Try again") { sync.retryHome() }
                Button("Not now", role: .cancel) { sync.snoozeHomePrompt() }
            } message: {
                Text(verbatim: HomeServer.help.localizedUI)
            }
    }
}
