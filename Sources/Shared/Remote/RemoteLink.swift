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

    init(_ connection: NWConnection) { self.connection = connection }

    /// Waits until the other side can be reached.
    func open() async throws {
        connection.start(queue: .main)
        waitAtMost(8)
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

    func read() async throws -> SyncJSON {
        let head = try await exactly(4)
        let size = head.reduce(0) { $0 << 8 | Int($1) }
        guard size > 0, size <= (proven ? Self.maxFrame : Self.maxHandshake) else { throw Failure.bad }
        var body = try await exactly(size)
        if receiving != nil {
            body = try receiving!.open(body)
            proven = true
            waitAtMost(15)
        }
        return try JSONDecoder().decode(SyncJSON.self, from: body)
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
    func phoneHello(_ me: RemoteSelf, tvID: String, pairKey: Data) async throws -> Bool {
        let keys = P256.KeyAgreement.PrivateKey()
        let nonce = RemoteCrypto.nonce()
        send(["t": .string("hello"), "v": .integer(1), "id": .string(me.id), "key": Self.text(keys.publicKey.x963Representation), "nonce": Self.text(nonce)])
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
