import Foundation
import Network
import UIKit
setvbuf(stdout, nil, _IONBF, 0)
let listener = try! NWListener(using: { let p = NWParameters.tcp; p.requiredLocalEndpoint = .hostPort(host: .ipv4(.loopback), port: .any); return p }())
listener.newConnectionHandler = { c in
    c.start(queue: .global())
    func serve() { c.receive(minimumIncompleteLength: 1, maximumLength: 9999) { d, _, _, _ in
        guard let d else { return c.cancel() }
        c.send(content: Data("seen \(String(decoding: d, as: UTF8.self).components(separatedBy: " ")[1])".utf8), completion: .contentProcessed { _ in serve() }) } }
    serve()
}
listener.start(queue: .global())
while (listener.port?.rawValue ?? 0) == 0 { usleep(10000) }
let site = listener.port!.rawValue
final class Line {
    let c: NWConnection
    init(_ port: Int) { c = NWConnection(host: "127.0.0.1", port: NWEndpoint.Port(rawValue: UInt16(port))!, using: .tcp); c.start(queue: .global()) }
    func ask(_ t: String) -> String {
        let s = DispatchSemaphore(value: 0); var out = "no answer"
        c.send(content: Data(t.utf8), completion: .idempotent)
        c.receive(minimumIncompleteLength: 1, maximumLength: 9999) { d, _, _, _ in out = d.map { String(decoding: $0, as: UTF8.self).components(separatedBy: "\r\n")[0] } ?? "closed"; s.signal() }
        _ = s.wait(timeout: .now() + 4); return out
    }
}
let before = LiveProxy.shared.url
let u = URL(string: before)!, pass = "Proxy-Authorization: Basic " + Data("sf:\(u.password!)".utf8).base64EncodedString()
let playing = Line(u.port!)
print("tunnel:", playing.ask("CONNECT 127.0.0.1:\(site) HTTP/1.1\r\n\(pass)\r\n\r\n"))
for i in 1...8 {
    let t = Date()
    NotificationCenter.default.post(name: UIApplication.willEnterForegroundNotification, object: nil)
    let now = LiveProxy.shared.url
    print("round \(i): same port \(now == before) after \(Int(Date().timeIntervalSince(t) * 1000)) ms, open one: \(playing.ask("GET /old\(i) HTTP/1.1\r\n\r\n")), new one: \(Line(URL(string: now)!.port!).ask("GET http://127.0.0.1:\(site)/new\(i) HTTP/1.1\r\n\(pass)\r\n\r\n"))")
}
