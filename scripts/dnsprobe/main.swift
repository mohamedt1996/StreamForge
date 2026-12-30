import Foundation
import Network

setvbuf(stdout, nil, _IONBF, 0)

func lookup(_ name: String, _ port: String = "443", flags: Int32 = 0) -> String {
    var hints = addrinfo()
    hints.ai_family = AF_UNSPEC
    hints.ai_socktype = SOCK_STREAM
    hints.ai_flags = flags
    var res: UnsafeMutablePointer<addrinfo>?
    let t = Date()
    let rc = getaddrinfo(name, port, &hints, &res)
    let ms = Int(Date().timeIntervalSince(t) * 1000)
    guard rc == 0 else { return "\(name): ERROR \(rc) \(String(cString: gai_strerror(rc))) (\(ms) ms)" }
    var out: [String] = []
    var p = res
    while let a = p {
        var host = [CChar](repeating: 0, count: 1025)
        getnameinfo(a.pointee.ai_addr, a.pointee.ai_addrlen, &host, 1025, nil, 0, NI_NUMERICHOST)
        out.append(String(cString: host))
        p = a.pointee.ai_next
    }
    freeaddrinfo(res)
    return "\(name): \(out.prefix(4).joined(separator: ", ")) (\(ms) ms)"
}

func connects(_ name: String, _ port: String) -> String {
    var hints = addrinfo()
    hints.ai_family = AF_UNSPEC
    hints.ai_socktype = SOCK_STREAM
    var res: UnsafeMutablePointer<addrinfo>?
    let rc = getaddrinfo(name, port, &hints, &res)
    guard rc == 0, let a = res else { return "connect \(name):\(port): lookup failed \(rc)" }
    let fd = socket(a.pointee.ai_family, a.pointee.ai_socktype, a.pointee.ai_protocol)
    defer { close(fd); freeaddrinfo(res) }
    var tv = timeval(tv_sec: 10, tv_usec: 0)
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))
    let ok = connect(fd, a.pointee.ai_addr, a.pointee.ai_addrlen)
    return "connect \(name):\(port): \(ok == 0 ? "ok" : String(cString: strerror(errno)))"
}

func fetch(_ url: String) -> String {
    let sem = DispatchSemaphore(value: 0)
    var out = ""
    let t = Date()
    let session = URLSession(configuration: .ephemeral)
    session.dataTask(with: URLRequest(url: URL(string: url)!, timeoutInterval: 15)) { _, r, e in
        out = (r as? HTTPURLResponse).map { "HTTP \($0.statusCode)" } ?? "ERROR \(e?.localizedDescription ?? "?")"
        sem.signal()
    }.resume()
    sem.wait()
    return "URLSession \(url): \(out) (\(Int(Date().timeIntervalSince(t) * 1000)) ms)"
}

func battery(_ title: String) {
    print("== \(title)")
    for n in ["example.com", "doubleclick.net", "github.com", "no-such-name-here.example", "127.0.0.1", "192.168.8.208", "localhost"] { print(lookup(n)) }
    print(connects("github.com", "443"))
    print(connects("example.org", "80"))
    print(fetch("https://www.wikipedia.org/"))
    print(fetch("https://doubleclick.net/"))
    print(fetch("http://example.net/"))
}

func use(_ url: String?, _ servers: [String]) {
    let c = NWParameters.PrivacyContext.default
    if let url {
        c.requireEncryptedNameResolution(true, fallbackResolver: .https(URL(string: url)!, serverAddresses: servers.map { .hostPort(host: NWEndpoint.Host($0), port: 443) }))
    } else {
        c.requireEncryptedNameResolution(false, fallbackResolver: nil)
    }
    c.flushCache()
}

let free = ["76.76.2.11", "76.76.10.11", "2606:1a40::11", "2606:1a40:1::11"]
battery("system DNS")
use("https://freedns.controld.com/p2", free)
battery("Control D p2, as the app does it")
use("https://freedns.controld.com/p2", ["76.76.2.11", "76.76.10.11"])
battery("Control D p2, IPv4 bootstrap only")
use("https://freedns.controld.com/p2", [])
battery("Control D p2, no bootstrap")
use("https://nothing.invalid/x", ["192.0.2.1"])
battery("dead resolver (anything that works here ignores Control D)")
use(nil, [])
battery("off again")
