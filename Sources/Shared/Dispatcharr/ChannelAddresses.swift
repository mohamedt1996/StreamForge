import CryptoKit
import Foundation

/// The channels' own addresses in the sync server's playlists, so they play while that server is out of
/// reach, and the request headers that some of them only answer to. Both can hold a provider's sign-in, so the
/// files are encrypted with a key in the Keychain.
final class ChannelAddresses: @unchecked Sendable {
    static let shared = ChannelAddresses()

    private static let key = "addresses.key"
    private let lock = NSLock()
    private var maps: [UUID: Saved] = [:]
    private let writer = DispatchQueue(label: "streamforge.channel-addresses", qos: .utility)

    struct Saved: Codable, Equatable {
        var addresses: [Int: String] = [:]
        /// By channel, also of those whose address isn't saved.
        var headers: [Int: [String: String]] = [:]

        /// Earlier versions saved the addresses alone.
        static func read(_ data: Data) -> Saved? {
            let decoder = JSONDecoder()
            return (try? decoder.decode(Saved.self, from: data)) ?? (try? decoder.decode([Int: String].self, from: data)).map { Saved(addresses: $0) }
        }
    }

    private static func file(_ server: UUID) -> URL { FileStore.url("\(server.uuidString).addresses") }

    /// Only the sync server's playlists tell them.
    static func isPlaylist(_ server: DispatcharrServer) -> Bool { server.baseURL.contains("/playlists/") }

    /// An address on the home network is no help away from it: such a channel goes on asking the server, so the
    /// player can say that it can't be reached.
    static func isUseful(_ address: String) -> Bool {
        (address.hasPrefix("http://") || address.hasPrefix("https://")) && !HomeServer.isPrivate(address)
    }

    /// Headers that can be sent: a line break in one would start another.
    static func usable(_ headers: [String: String]) -> [String: String] {
        var out: [String: String] = [:]
        for (name, value) in headers where !name.isEmpty && !value.isEmpty {
            guard name.utf8.allSatisfy({ nameBytes.contains($0) }), value.utf8.allSatisfy({ (0x20...0x7E).contains($0) }) else { continue }
            out[name] = value
        }
        return out
    }

    private static let nameBytes = Set("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_.".utf8)

    func count(_ server: UUID) -> Int { saved(server).addresses.count }

    func get(_ server: UUID, _ channel: Int) -> URL? { saved(server).addresses[channel].flatMap { URL(string: $0) } }

    func headers(_ server: UUID, _ channel: Int) -> [String: String] { saved(server).headers[channel] ?? [:] }

    private func saved(_ server: UUID) -> Saved {
        lock.withLock {
            if let known = maps[server] { return known }
            let read = Self.read(server) ?? Saved()
            maps[server] = read
            return read
        }
    }

    private static func read(_ server: UUID) -> Saved? {
        guard let data = try? Data(contentsOf: file(server)), let key = savedKey(),
              let plain = try? open(data, key) else { return nil }
        return Saved.read(plain)
    }

    /// Some are saved for these servers, so there is something to watch without the sync server.
    func any(of servers: [DispatcharrServer]) -> Bool {
        servers.contains { FileManager.default.fileExists(atPath: Self.file($0.id).path) && count($0.id) > 0 }
    }

    private static func at(_ server: UUID) -> String { "addresses.at.\(server.uuidString)" }

    /// When this server's list was last loaded.
    func loadedAt(_ server: UUID) -> Date { UserDefaults.standard.object(forKey: Self.at(server)) as? Date ?? .distantPast }

    /// The addresses of a list that was just loaded, in place of the ones before.
    func replace(_ server: UUID, _ addresses: [Int: String], headers: [Int: [String: String]] = [:]) {
        let new = Saved(addresses: addresses, headers: headers)
        UserDefaults.standard.set(Date(), forKey: Self.at(server))
        let same = lock.withLock { () -> Bool in
            if maps[server] == new { return true }
            maps[server] = new
            return false
        }
        if same { return }
        writer.async {
            let file = Self.file(server)
            guard new != Saved() else { try? FileManager.default.removeItem(at: file); return }
            let key = Self.savedKey() ?? {
                let new = SymmetricKey(size: .bits256)
                Keychain.set(new.withUnsafeBytes { Data($0) }.base64EncodedString(), for: Self.key)
                return new
            }()
            guard let plain = try? JSONEncoder().encode(new), let sealed = try? Self.seal(plain, key) else { return }
            try? sealed.write(to: file, options: .atomic)
        }
    }

    func forget(_ server: UUID) {
        replace(server, [:])
        UserDefaults.standard.removeObject(forKey: Self.at(server))
    }

    private static func savedKey() -> SymmetricKey? {
        Keychain.get(key).flatMap { Data(base64Encoded: $0) }.map { SymmetricKey(data: $0) }
    }

    static func seal(_ plain: Data, _ key: SymmetricKey) throws -> Data {
        guard let sealed = try AES.GCM.seal(plain, using: key).combined else { throw CocoaError(.coderInvalidValue) }
        return sealed
    }

    static func open(_ sealed: Data, _ key: SymmetricKey) throws -> Data {
        try AES.GCM.open(AES.GCM.SealedBox(combined: sealed), using: key)
    }
}
