import Foundation
import TorrServerKit
setvbuf(stdout, nil, _IONBF, 0)
// The torrent engine takes over the standard output.
FileManager.default.createFile(atPath: "/tmp/probe.txt", contents: nil)
let file = FileHandle(forWritingAtPath: "/tmp/probe.txt")!
let began = Date()
func print(_ parts: String...) { file.write(Data("\(Int(Date().timeIntervalSince(began)))s \(parts.joined(separator: " "))\n".utf8)) }

func lookup(_ name: String) -> String {
    var hints = addrinfo(); hints.ai_family = AF_INET; hints.ai_socktype = SOCK_STREAM
    var res: UnsafeMutablePointer<addrinfo>?
    let rc = getaddrinfo(name, "80", &hints, &res)
    guard rc == 0, let a = res else { return "no address" }
    defer { freeaddrinfo(res) }
    var host = [CChar](repeating: 0, count: 1025)
    getnameinfo(a.pointee.ai_addr, a.pointee.ai_addrlen, &host, 1025, nil, 0, NI_NUMERICHOST)
    return String(cString: host)
}
func fetch(_ url: String, live: Bool) async -> String {
    let config = URLSessionConfiguration.ephemeral
    config.timeoutIntervalForRequest = 12
    if live { ControlD.cover(config) }
    let session = URLSession(configuration: config)
    defer { session.invalidateAndCancel() }
    do {
        let (data, r) = try await session.data(from: URL(string: url)!)
        return "\((r as! HTTPURLResponse).statusCode), \(data.count) bytes"
    } catch { return "FAILS (\((error as NSError).domain) \((error as NSError).code))" }
}
func engine(_ path: String, _ body: [String: Any]) async -> String {
    var r = URLRequest(url: URL(string: "http://127.0.0.1:8091/" + path)!)
    r.httpMethod = "POST"; r.setValue("application/json", forHTTPHeaderField: "Content-Type")
    r.httpBody = try! JSONSerialization.data(withJSONObject: body)
    return (try? await URLSession.shared.data(for: r)).map { String(decoding: $0.0.prefix(160), as: UTF8.self) } ?? "no answer"
}

func run() async {
    if CommandLine.arguments.contains("dead") {
        // The resolver is set and can't be reached.
        Keychain.set("https://freedns.controld.com/p2", for: "controld.resolver")
        print("Control D out of reach, a channel:", await fetch("http://example.org/", live: true), "| the app:", await fetch("http://example.org/", live: false))
        do { try await ControlD.enable("p2"); print("enabled?!") } catch { print("turning it on says:", error.localizedDescription) }
        return
    }
    print("Control D off: a channel's request to doubleclick.net:", await fetch("http://doubleclick.net:8099/channels.txt", live: true))
    do { try await ControlD.enable("p2"); print("Control D on:", ControlD.active!.url.absoluteString) } catch { print("enable failed:", error.localizedDescription); return }
    for name in ["doubleclick.net", "film.sfbench.example.com"] {
        print("\(name) for the app:", lookup(name), "| request:", await fetch("http://\(name):8099/channels.txt", live: false), "| as a channel:", await fetch("http://\(name):8099/channels.txt", live: true))
    }
    print("a channel, https:", await fetch("https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8", live: true))
    print("a channel, http:", await fetch("http://example.net/", live: true))
    print("a channel at an address:", await fetch("http://127.0.0.1:8099/channels.txt", live: true))
    print("check:", await ControlDCheck.diagnose(URL(string: "http://doubleclick.net:8099/channels.txt")!, with: ControlD.active!).map { $0.text } ?? "nothing to say")
    print("check:", await ControlDCheck.diagnose(URL(string: "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8")!, with: ControlD.active!).map { $0.text } ?? "nothing to say")

    // A channel that goes on for the whole time.
    let channel = Task { () -> (Int, Int) in
        var ok = 0, bad = 0
        while !Task.isCancelled {
            let r = await fetch("https://test-streams.mux.dev/x36xhzz/url_\(ok % 6)/193039199_mp4_h264_aac_hd_7.m3u8", live: true)
            if r.hasPrefix("FAILS") { bad += 1 } else { ok += 1 }
            try? await Task.sleep(nanoseconds: 300_000_000)
        }
        return (ok, bad)
    }
    let dir = NSTemporaryDirectory() + "torrserver"
    try? FileManager.default.createDirectory(atPath: dir, withIntermediateDirectories: true)
    print("torrent engine:", TorrserverkitStartServer(8091, dir).isEmpty ? "started" : "not started")
    for _ in 0..<40 { if (try? await URLSession.shared.data(from: URL(string: "http://127.0.0.1:8091/echo")!)) != nil { break }; try? await Task.sleep(nanoseconds: 250_000_000) }
    let trackers = "&tr=http%3A%2F%2Fdoubleclick.net%3A8098%2Fblocked-by-controld%2Fannounce&tr=http%3A%2F%2Ftracker.sfbench.example.com%3A8098%2Funknown-to-controld%2Fannounce"
    print("torrent:", await engine("torrents", ["action": "add", "link": "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=bench" + trackers, "save_to_db": false]))
    try? await Task.sleep(nanoseconds: 25_000_000_000)
    channel.cancel()
    let (ok, bad) = await channel.value
    print("the channel meanwhile: \(ok) answers, \(bad) failures")
    ControlD.pause()
    print("Play without Control D, doubleclick.net as a channel:", await fetch("http://doubleclick.net:8099/channels.txt", live: true))
    ControlD.resume()
    print("back on:", await fetch("http://doubleclick.net:8099/channels.txt", live: true))
}
let done = DispatchSemaphore(value: 0)
Task.detached { await run(); done.signal() }
done.wait()
