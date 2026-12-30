import CryptoKit
import Foundation

/// The channels' own addresses in the sync server's playlists, so they play while that server is out of
/// reach. An address can hold a provider's sign-in, so the files are encrypted with a key in the Keychain.
final class ChannelAddresses: @unchecked Sendable {
    static let shared = ChannelAddresses()

    private static let key = "addresses.key"
    private let lock = NSLock()
    private var maps: [UUID: [Int: String]] = [:]
    private let writer = DispatchQueue(label: "streamforge.channel-addresses", qos: .utility)

    private static func file(_ server: UUID) -> URL { FileStore.url("\(server.uuidString).addresses") }

    /// Only the sync server's playlists tell them.
    static func isPlaylist(_ server: DispatcharrServer) -> Bool { server.baseURL.contains("/playlists/") }

    /// An address on the home network is no help away from it: such a channel goes on asking the server, so the
    /// player can say that it can't be reached.
    static func isUseful(_ address: String) -> Bool {
        (address.hasPrefix("http://") || address.hasPrefix("https://")) && !HomeServer.isPrivate(address)
    }

    func count(_ server: UUID) -> Int {
        _ = get(server, 0) // Reads the file.
        return lock.withLock { maps[server]?.count ?? 0 }
    }

    func get(_ server: UUID, _ channel: Int) -> URL? {
        lock.withLock {
            if maps[server] == nil { maps[server] = Self.read(server) ?? [:] }
            return maps[server]?[channel].flatMap { URL(string: $0) }
        }
    }

    private static func read(_ server: UUID) -> [Int: String]? {
        guard let data = try? Data(contentsOf: file(server)), let key = savedKey(),
              let plain = try? open(data, key) else { return nil }
        return try? JSONDecoder().decode([Int: String].self, from: plain)
    }

    /// Some are saved for these servers, so there is something to watch without the sync server.
    func any(of servers: [DispatcharrServer]) -> Bool {
        servers.contains { FileManager.default.fileExists(atPath: Self.file($0.id).path) }
    }

    private static func at(_ server: UUID) -> String { "addresses.at.\(server.uuidString)" }

    /// When this server's list was last loaded.
    func loadedAt(_ server: UUID) -> Date { UserDefaults.standard.object(forKey: Self.at(server)) as? Date ?? .distantPast }

    /// The addresses of a list that was just loaded, in place of the ones before.
    func replace(_ server: UUID, _ addresses: [Int: String]) {
        UserDefaults.standard.set(Date(), forKey: Self.at(server))
        let same = lock.withLock { () -> Bool in
            if maps[server] == addresses { return true }
            maps[server] = addresses
            return false
        }
        if same { return }
        writer.async {
            let file = Self.file(server)
            guard !addresses.isEmpty else { try? FileManager.default.removeItem(at: file); return }
            let key = Self.savedKey() ?? {
                let new = SymmetricKey(size: .bits256)
                Keychain.set(new.withUnsafeBytes { Data($0) }.base64EncodedString(), for: Self.key)
                return new
            }()
            guard let plain = try? JSONEncoder().encode(addresses), let sealed = try? Self.seal(plain, key) else { return }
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
