#if os(iOS)
import SwiftUI
import WebKit

/// The server's own web page for admins, inside the app and signed in as this device. It is the same page as
/// in a browser, so whatever the server can do is here too. Apple TV has no web view: see ServerDashboardTV.
struct ServerDashboardView: View {
    private var sync: ServerSync { .shared }
    @State private var page = DashboardPage()

    var body: some View {
        Group {
            if let signIn = sync.dashboardSignIn {
                DashboardWebView(page: page, base: signIn.base, token: signIn.token)
                    // The server moved to its other address, or someone else signed in.
                    .id(signIn.base.absoluteString + signIn.token)
                    .ignoresSafeArea(.container, edges: .bottom)
                    .overlay { overlay }
            } else {
                ContentUnavailableView("Only for admins", systemImage: "lock", description: Text("Sign in with an admin account to see the dashboard."))
            }
        }
        .background(Theme.background.ignoresSafeArea())
        .navigationTitle("Dashboard")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button { page.reload() } label: { Label("Refresh", systemImage: "arrow.clockwise") }
            }
        }
        .alert("Couldn't download the file", isPresented: Binding(get: { page.downloadError != nil }, set: { if !$0 { page.downloadError = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(page.downloadError ?? "")
        }
    }

    @ViewBuilder
    private var overlay: some View {
        if let error = page.error {
            ContentUnavailableView {
                Label("Can't open the dashboard", systemImage: "wifi.exclamationmark")
            } description: {
                Text(error)
            } actions: {
                Button("Try again") { page.reload() }.buttonStyle(.borderedProminent)
            }
            .background(Theme.background)
        } else if page.loading {
            ProgressView()
        } else if page.downloading {
            HStack(spacing: 10) {
                ProgressView()
                Text("Downloading…")
            }
            .padding(16)
            .background(.regularMaterial, in: Capsule())
        }
    }
}

@MainActor
@Observable
final class DashboardPage {
    var loading = true
    var error: String?
    var downloading = false
    var downloadError: String?
    @ObservationIgnored fileprivate weak var web: WKWebView?
    @ObservationIgnored fileprivate var base: URL?

    func reload() {
        guard let web, let base else { return }
        error = nil
        loading = true
        if web.url == nil { web.load(URLRequest(url: base)) } else { web.reload() }
    }
}

private struct DashboardWebView: UIViewRepresentable {
    let page: DashboardPage
    let base: URL
    let token: String

    func makeCoordinator() -> Coordinator { Coordinator(page: page, base: base, token: token) }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        // Nothing stays behind: the sign-in is handed over again each time.
        config.websiteDataStore = .nonPersistent()
        config.userContentController.add(WeakHandler(context.coordinator), name: "streamforge")
        config.userContentController.addUserScript(WKUserScript(source: Self.script(base: base, token: token), injectionTime: .atDocumentStart, forMainFrameOnly: true))
        let web = WKWebView(frame: .zero, configuration: config)
        web.navigationDelegate = context.coordinator
        web.uiDelegate = context.coordinator
        web.isOpaque = false
        web.backgroundColor = .clear
        web.scrollView.backgroundColor = .clear
        web.allowsLinkPreview = false
        page.web = web
        page.base = base
        page.loading = true
        page.error = nil
        web.load(URLRequest(url: base))
        return web
    }

    func updateUIView(_ web: WKWebView, context: Context) {}

    static func dismantleUIView(_ web: WKWebView, coordinator: Coordinator) {
        web.stopLoading()
        web.configuration.userContentController.removeAllScriptMessageHandlers()
    }

    /// Signs the page in, and lets it hand over files and texts (server/PROTOCOL.md §1).
    static func script(base: URL, token: String) -> String {
        func quoted(_ s: String) -> String {
            guard let data = try? JSONEncoder().encode(s) else { return "\"\"" }
            return String(decoding: data, as: UTF8.self)
        }
        return """
        if (location.origin === new URL(\(quoted(base.absoluteString))).origin) {
          sessionStorage.setItem("sf_token", \(quoted(token)));
          const send = (m) => window.webkit.messageHandlers.streamforge.postMessage(m);
          window.StreamForgeApp = { download: (path, name) => send({ download: path, name }), copy: (text) => send({ copy: text }) };
        }
        """
    }

    /// The content controller keeps its handlers alive, which would keep the page alive too.
    private final class WeakHandler: NSObject, WKScriptMessageHandler {
        weak var target: Coordinator?
        init(_ target: Coordinator) { self.target = target }
        func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
            target?.received(message)
        }
    }

    @MainActor
    final class Coordinator: NSObject, WKNavigationDelegate, WKUIDelegate {
        let page: DashboardPage
        let base: URL
        let token: String

        init(page: DashboardPage, base: URL, token: String) {
            self.page = page
            self.base = base
            self.token = token
        }

        private func isServer(_ url: URL) -> Bool {
            func port(_ u: URL) -> Int { u.port ?? (u.scheme?.lowercased() == "https" ? 443 : 80) }
            return url.scheme?.lowercased() == base.scheme?.lowercased() && url.host?.lowercased() == base.host?.lowercased() && port(url) == port(base)
        }

        func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction, decisionHandler: @escaping @MainActor @Sendable (WKNavigationActionPolicy) -> Void) {
            guard let url = action.request.url, !isServer(url), url.scheme != "about" else { return decisionHandler(.allow) }
            // Release notes, an authenticator app: never inside the signed-in page.
            decisionHandler(.cancel)
            if action.navigationType == .linkActivated { UIApplication.shared.open(url) }
        }

        func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration, for action: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
            if let url = action.request.url, ["http", "https"].contains(url.scheme?.lowercased() ?? "") { UIApplication.shared.open(url) }
            return nil
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            page.loading = false
            page.error = nil
        }

        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) { failed(error) }
        func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) { failed(error) }
        func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { page.reload() }

        private func failed(_ error: Error) {
            page.loading = false
            if (error as? URLError)?.code != .cancelled { page.error = error.localizedDescription }
        }

        func received(_ message: WKScriptMessage) {
            guard message.frameInfo.isMainFrame, let body = message.body as? [String: Any] else { return }
            if let text = body["copy"] as? String { UIPasteboard.general.string = text }
            if let path = body["download"] as? String { download(path, name: body["name"] as? String ?? "StreamForge") }
        }

        private func download(_ path: String, name: String) {
            guard !page.downloading, path.hasPrefix("/api/admin/backups/") || path.hasPrefix("/recordings/"),
                  let url = URL(string: path, relativeTo: base)?.absoluteURL, isServer(url) else { return }
            var request = URLRequest(url: url)
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            page.downloading = true
            Task {
                defer { page.downloading = false }
                do {
                    let (file, response) = try await URLSession.shared.download(for: request)
                    guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
                    let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
                    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                    let named = folder.appendingPathComponent(name.replacingOccurrences(of: "/", with: "-"))
                    try FileManager.default.moveItem(at: file, to: named)
                    share(named, folder: folder)
                } catch {
                    page.downloadError = error.localizedDescription
                }
            }
        }

        private func share(_ file: URL, folder: URL) {
            guard let web = page.web, var top = web.window?.rootViewController else {
                try? FileManager.default.removeItem(at: folder)
                return
            }
            while let next = top.presentedViewController { top = next }
            let sheet = UIActivityViewController(activityItems: [file], applicationActivities: nil)
            sheet.popoverPresentationController?.sourceView = web
            sheet.popoverPresentationController?.sourceRect = CGRect(x: web.bounds.midX, y: web.bounds.midY, width: 1, height: 1)
            sheet.completionWithItemsHandler = { _, _, _, _ in try? FileManager.default.removeItem(at: folder) }
            top.present(sheet, animated: true)
        }
    }
}
#endif
