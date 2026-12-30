import CryptoKit
import Foundation

/// Where the channels of the sync server's playlists really are. The server only ever sends the player on to
/// these addresses, so with them at hand a channel starts without a trip home, and away from home without
/// Tailscale. They can hold a provider's sign-in: they are kept encrypted, only for playlists this device has
/// the password of, and for a week at most without word from the server.
enum ChannelAddresses {
    private struct Saved: Codable, Sendable {
        var at: Date
        var addresses: [String: String]
    }

    private struct Reply: Decodable { var addresses: [String: String] }

    private static let keep: TimeInterval = 7 * 24 * 3600
    private static let lock = NSLock()
    private static var loaded: [UUID: Saved] = [:]

    private static func file(_ server: UUID) -> String { "addresses-\(server.uuidString).enc" }

    /// Fetched along with the channels. Never holds them up, and older servers don't know the question.
    static func refresh(_ server: UUID, from url: URL) {
        Task.detached(priority: .utility) {
            do {
                let reply = try await HTTPClient.shared.get(Reply.self, url, timeout: 60)
                store(Saved(at: Date(), addresses: reply.addresses), for: server)
            } catch HTTPError.unauthorized {
                forget(server)
            } catch {}
        }
    }

    /// Reads a file the first time: call it off the main thread.
    static func address(_ server: UUID, channel: Int) -> String? {
        lock.lock()
        defer { lock.unlock() }
        if loaded[server] == nil { loaded[server] = read(server) ?? Saved(at: .distantPast, addresses: [:]) }
        guard let saved = loaded[server], (0...keep).contains(Date().timeIntervalSince(saved.at)) else { return nil }
        return saved.addresses[String(channel)]
    }

    static func forget(_ server: UUID) {
        lock.lock()
        defer { lock.unlock() }
        loaded[server] = nil
        FileStore.remove(file(server))
    }

    private static func store(_ saved: Saved, for server: UUID) {
        lock.lock()
        defer { lock.unlock() }
        loaded[server] = saved
        guard let json = try? JSONEncoder().encode(saved), let key = secret(create: true),
              let sealed = try? AES.GCM.seal(json, using: key).combined else { return FileStore.remove(file(server)) }
        try? sealed.write(to: FileStore.url(file(server)), options: .atomic)
    }

    private static func read(_ server: UUID) -> Saved? {
        guard let data = try? Data(contentsOf: FileStore.url(file(server))), let key = secret(create: false),
              let box = try? AES.GCM.SealedBox(combined: data), let json = try? AES.GCM.open(box, using: key) else { return nil }
        return try? JSONDecoder().decode(Saved.self, from: json)
    }

    private static func secret(create: Bool) -> SymmetricKey? {
        let name = "live.addresses.key"
        if let data = Keychain.get(name).flatMap({ Data(base64Encoded: $0) }) { return SymmetricKey(data: data) }
        guard create else { return nil }
        let key = SymmetricKey(size: .bits256)
        Keychain.set(key.withUnsafeBytes { Data($0).base64EncodedString() }, for: name)
        // Without a working keychain the addresses are only kept while the app runs.
        return Keychain.get(name) == nil ? nil : key
    }
}
