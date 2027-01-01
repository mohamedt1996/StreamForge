import Foundation
import Network
import CryptoKit

/// Who this device is to the other one.
struct RemoteSelf {
    var id: String
    var name: String
}

/// A connection before and after the handshake (docs/REMOTE.md).
@MainActor
final class RemoteLink {
    enum Failure: Error, Equatable { case closed, bad, busy }

    private static let maxFrame = 1 << 20
    /// Before the other side proved who it is.
    private static let maxHandshake = 4096

    private let connection: NWConnection
    private var sending: RemoteSeal?
    private var receiving: RemoteSeal?
    private var proven = false
    private(set) var isClosed = false
    private var silence: Task<Void, Never>?

    /// Small messages leave at once instead of waiting for more.
    static var parameters: NWParameters {
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        return NWParameters(tls: nil, tcp: tcp)
    }

    init(_ connection: NWConnection) { self.connection = connection }

    /// Waits until the other side can be reached.
    func open(within seconds: Double = 8) async throws {
        connection.start(queue: .main)
        waitAtMost(seconds)
        while true {
            switch connection.state {
            case .ready:
                waitAtMost(15)
                return
            case .failed, .cancelled:
                throw Failure.closed
            default:
                try await Task.sleep(nanoseconds: 50_000_000)
                if isClosed { throw Failure.closed }
            }
        }
    }

    func close() {
        guard !isClosed else { return }
        isClosed = true
        silence?.cancel()
        connection.cancel()
    }

    /// Closes the connection when nothing arrives for this long.
    func waitAtMost(_ seconds: Double) {
        silence?.cancel()
        silence = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            if !Task.isCancelled { self?.close() }
        }
    }

    func send(_ message: [String: SyncJSON]) {
        guard let frame = try? frame(message) else { return }
        connection.send(content: frame, completion: .contentProcessed { _ in })
    }

    /// Sends the message, then closes.
    func finish(_ message: [String: SyncJSON]) {
        guard !isClosed, let frame = try? frame(message) else { return close() }
        connection.send(content: frame, completion: .contentProcessed { [weak self] _ in
            Task { @MainActor in self?.close() }
        })
    }

    private func frame(_ message: [String: SyncJSON]) throws -> Data {
        guard !isClosed else { throw Failure.closed }
        var body = try JSONEncoder().encode(SyncJSON.object(message))
        guard body.count < Self.maxFrame - 16 else { throw Failure.bad }
        if sending != nil { body = try sending!.seal(body) }
        return withUnsafeBytes(of: UInt32(body.count).bigEndian) { Data($0) } + body
    }

    enum Arrived {
        case message(SyncJSON)
        /// Bytes that aren't JSON, such as sound.
        case data(Data)
    }

    /// The next message; data between them is left out.
    func read() async throws -> SyncJSON {
        while true {
            if case .message(let m) = try await readAny() { return m }
        }
    }

    func readAny() async throws -> Arrived {
        let head = try await exactly(4)
        let size = head.reduce(0) { $0 << 8 | Int($1) }
        guard size > 0, size <= (proven ? Self.maxFrame : Self.maxHandshake) else { throw Failure.bad }
        var body = try await exactly(size)
        if receiving != nil {
            body = try receiving!.open(body)
            proven = true
            waitAtMost(15)
            // JSON never begins with this byte.
            if body.first == 1 { return .data(body.dropFirst()) }
        }
        return .message(try JSONDecoder().decode(SyncJSON.self, from: body))
    }

    private func exactly(_ count: Int) async throws -> Data {
        guard !isClosed else { throw Failure.closed }
        let connection = connection
        return try await withCheckedThrowingContinuation { continuation in
            connection.receive(minimumIncompleteLength: count, maximumLength: count) { data, _, _, _ in
                if let data, data.count == count { continuation.resume(returning: data) } else { continuation.resume(throwing: Failure.closed) }
            }
        }
    }

    /// Id and name of whoever listens there; the id is nil for a TV app that doesn't know the question yet.
    func phoneWho() async throws -> (id: String?, name: String?) {
        send(["t": .string("who"), "v": .integer(1)])
        let answer = try await read()
        guard ["who", "bye"].contains(answer["t"]?.stringValue) else { throw Failure.bad }
        return (answer["id"]?.stringValue.map { String($0.prefix(64)) }, answer["name"]?.stringValue.map { String($0.prefix(60)) })
    }

    struct Pairing {
        var otherID: String
        var otherName: String
        var code: String
        var key: Data
    }

    private static func bytes(_ o: SyncJSON, _ key: String, _ count: Int) throws -> Data {
        guard let d = o[key]?.stringValue.flatMap({ Data(base64Encoded: $0) }), d.count == count else { throw Failure.bad }
        return d
    }

    private static func text(_ d: Data) -> SyncJSON { .string(d.base64EncodedString()) }

    // MARK: Phone

    func phonePair(_ me: RemoteSelf) async throws -> Pairing {
        let keys = P256.KeyAgreement.PrivateKey()
        let mine = keys.publicKey.x963Representation
        let nonce = RemoteCrypto.nonce()
        send(["t": .string("pair"), "v": .integer(1), "id": .string(me.id), "name": .string(me.name),
              "commit": Self.text(RemoteCrypto.commitment(phoneKey: mine, phoneNonce: nonce))])
        let answer = try await read()
        guard answer["t"]?.stringValue == "pair" else { throw answer["t"]?.stringValue == "busy" ? Failure.busy : Failure.bad }
        let theirs = try Self.bytes(answer, "key", 65)
        let theirNonce = try Self.bytes(answer, "nonce", 32)
        guard let tvID = answer["id"]?.stringValue else { throw Failure.bad }
        let secret = try RemoteCrypto.shared(keys, theirs)
        send(["t": .string("reveal"), "key": Self.text(mine), "nonce": Self.text(nonce)])
        return Pairing(otherID: tvID, otherName: answer["name"]?.stringValue ?? "TV",
                       code: RemoteCrypto.code(phoneKey: mine, tvKey: theirs, phoneNonce: nonce, tvNonce: theirNonce),
                       key: RemoteCrypto.pairKey(secret: secret, phoneNonce: nonce, tvNonce: theirNonce, phoneID: me.id, tvID: tvID))
    }

    /// False when the TV no longer knows this phone.
    /// `purpose`: what the connection is for, when it isn't the remote itself.
    func phoneHello(_ me: RemoteSelf, tvID: String, pairKey: Data, purpose: String? = nil) async throws -> Bool {
        let keys = P256.KeyAgreement.PrivateKey()
        let nonce = RemoteCrypto.nonce()
        var hello: [String: SyncJSON] = ["t": .string("hello"), "v": .integer(1), "id": .string(me.id), "key": Self.text(keys.publicKey.x963Representation), "nonce": Self.text(nonce)]
        if let purpose { hello["for"] = .string(purpose) }
        send(hello)
        let answer = try await read()
        if answer["t"]?.stringValue == "unknown" { return false }
        guard answer["t"]?.stringValue == "hello", answer["id"]?.stringValue == tvID else { throw Failure.bad }
        let secret = try RemoteCrypto.shared(keys, Self.bytes(answer, "key", 65))
        let session = try RemoteCrypto.sessionKeys(pairKey: pairKey, secret: secret, phoneNonce: nonce, tvNonce: Self.bytes(answer, "nonce", 32))
        sending = RemoteSeal(session.phone)
        receiving = RemoteSeal(session.tv)
        send(["t": .string("ready")])
        return true
    }

    // MARK: TV

    func tvPair(_ me: RemoteSelf, _ first: SyncJSON) async throws -> Pairing {
        guard let phoneID = first["id"]?.stringValue?.prefix(64) else { throw Failure.bad }
        let commit = try Self.bytes(first, "commit", 32)
        let keys = P256.KeyAgreement.PrivateKey()
        let mine = keys.publicKey.x963Representation
        let nonce = RemoteCrypto.nonce()
        send(["t": .string("pair"), "v": .integer(1), "id": .string(me.id), "name": .string(me.name), "key": Self.text(mine), "nonce": Self.text(nonce)])
        let reveal = try await read()
        let theirs = try Self.bytes(reveal, "key", 65)
        let theirNonce = try Self.bytes(reveal, "nonce", 32)
        guard RemoteCrypto.commitment(phoneKey: theirs, phoneNonce: theirNonce) == commit else { throw Failure.bad }
        let secret = try RemoteCrypto.shared(keys, theirs)
        return Pairing(otherID: String(phoneID), otherName: String((first["name"]?.stringValue ?? "Phone").prefix(40)),
                       code: RemoteCrypto.code(phoneKey: theirs, tvKey: mine, phoneNonce: theirNonce, tvNonce: nonce),
                       key: RemoteCrypto.pairKey(secret: secret, phoneNonce: theirNonce, tvNonce: nonce, phoneID: String(phoneID), tvID: me.id))
    }

    /// Returns once the phone proved that it holds the key.
    func tvHello(_ me: RemoteSelf, _ first: SyncJSON, pairKey: Data) async throws {
        let theirs = try Self.bytes(first, "key", 65)
        let theirNonce = try Self.bytes(first, "nonce", 32)
        let keys = P256.KeyAgreement.PrivateKey()
        let nonce = RemoteCrypto.nonce()
        let secret = try RemoteCrypto.shared(keys, theirs)
        send(["t": .string("hello"), "v": .integer(1), "id": .string(me.id), "key": Self.text(keys.publicKey.x963Representation), "nonce": Self.text(nonce)])
        let session = RemoteCrypto.sessionKeys(pairKey: pairKey, secret: secret, phoneNonce: theirNonce, tvNonce: nonce)
        sending = RemoteSeal(session.tv)
        receiving = RemoteSeal(session.phone)
        guard try await read()["t"]?.stringValue == "ready" else { throw Failure.bad }
    }
}

/// The devices this one is paired with. The keys are in the Keychain.
struct RemotePairs {
    struct Device: Codable, Identifiable, Hashable {
        var id: String
        var name: String
    }

    let store: String

    var all: [Device] {
        guard let data = UserDefaults.standard.data(forKey: store) else { return [] }
        return (try? JSONDecoder().decode([Device].self, from: data)) ?? []
    }

    func key(_ id: String) -> Data? { Keychain.get("\(store).\(id)").flatMap { Data(base64Encoded: $0) } }

    func save(_ id: String, name: String, key: Data) {
        Keychain.set(key.base64EncodedString(), for: "\(store).\(id)")
        write(all.filter { $0.id != id } + [Device(id: id, name: name)])
    }

    func remove(_ id: String) {
        Keychain.set(nil, for: "\(store).\(id)")
        write(all.filter { $0.id != id })
    }

    private func write(_ list: [Device]) { UserDefaults.standard.set(try? JSONEncoder().encode(list), forKey: store) }

    /// A random name for this install.
    static var myID: String {
        if let id = UserDefaults.standard.string(forKey: "remote.id") { return id }
        let id = UUID().uuidString.lowercased()
        UserDefaults.standard.set(id, forKey: "remote.id")
        return id
    }
}

/// Where phones find a TV without searching by name (docs/REMOTE.md).
enum RemoteAddress {
    static let port: UInt16 = 47180

    /// This device's own address on the home network.
    static func mine() -> String? {
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0 else { return nil }
        defer { freeifaddrs(list) }
        var found: [String: String] = [:]
        var next = list
        while let i = next?.pointee {
            next = i.ifa_next
            guard let address = i.ifa_addr, address.pointee.sa_family == UInt8(AF_INET), i.ifa_flags & UInt32(IFF_UP) != 0 else { continue }
            let name = String(cString: i.ifa_name)
            guard name.hasPrefix("en") else { continue }
            var text = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(address, socklen_t(address.pointee.sa_len), &text, socklen_t(text.count), nil, 0, NI_NUMERICHOST) == 0 else { continue }
            let host = String(cString: text)
            if !host.hasPrefix("169.254.") { found[name] = host }
        }
        return found.min { $0.key < $1.key }?.value
    }

    /// The other addresses of a home network: the last number differs.
    static func neighbours(_ mine: String) -> [String] {
        let base = mine.split(separator: ".").dropLast().joined(separator: ".")
        return (1...254).map { "\(base).\($0)" }.filter { $0 != mine }
    }

    /// "192.168.1.20" or "192.168.1.20:47180", as typed; nil when it can't be an address.
    static func parse(_ text: String) -> (host: String, port: UInt16)? {
        // Arabic keyboards type their own digits, and a comma where the number pad has no period.
        let plain = String(text.trimmingCharacters(in: .whitespacesAndNewlines).map { c -> Character in
            if let n = c.wholeNumberValue, n < 10 { return Character(String(n)) }
            return c == "," || c == "٫" ? "." : c
        })
        let parts = plain.split(separator: ":", omittingEmptySubsequences: false)
        guard let first = parts.first, parts.count <= 2 else { return nil }
        let numbers = first.split(separator: ".", omittingEmptySubsequences: false).map { UInt8($0) }
        guard numbers.count == 4, !numbers.contains(nil) else { return nil }
        var port = Self.port
        if parts.count == 2 {
            guard let typed = UInt16(parts[1]), typed > 0 else { return nil }
            port = typed
        }
        return (numbers.compactMap { $0 }.map(String.init).joined(separator: "."), port)
    }
}
