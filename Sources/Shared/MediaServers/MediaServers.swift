import Foundation
import Observation

/// Jellyfin and Plex servers on this device: accounts, their libraries, and playable files.
@MainActor
@Observable
final class MediaServers {
    static let shared = MediaServers()

    private(set) var accounts: [MediaServerAccount]
    /// What went wrong at the last refresh, by account.
    private(set) var errors: [String: String] = [:]
    private var titles: [String: [LibraryTitle]] = [:]
    private var browsable: [String: [MediaItem]] = [:]
    @ObservationIgnored private var refreshedAt: [String: Date] = [:]
    @ObservationIgnored private var running: [String: (id: UUID, task: Task<Void, Never>)] = [:]
    @ObservationIgnored private var started = false

    private static let file = "mediaservers.json"

    private init() { accounts = FileStore.load([MediaServerAccount].self, Self.file) ?? [] }

    private var clientID: String {
        if let id = UserDefaults.standard.string(forKey: "mediaserver.device") { return id }
        let id = UUID().uuidString
        UserDefaults.standard.set(id, forKey: "mediaserver.device")
        return id
    }

    func start() {
        guard !started else { return }
        started = true
        for account in accounts {
            Task {
                // The library from last time, until the server answers.
                let name = Self.cacheName(account.id)
                let cached = await Task.detached { FileStore.load([LibraryTitle].self, name) }.value
                if let cached, titles[account.id] == nil { await show(account, cached) }
                await refresh(account)
            }
        }
    }

    /// Newest first; titles without an IMDb or TMDB id can't be matched to details, so they're left out.
    func items(_ account: MediaServerAccount) -> [MediaItem] { KidsFilter.filter(browsable[account.id] ?? []) }
    func unmatchedCount(_ account: MediaServerAccount) -> Int { titles[account.id]?.filter { $0.imdbID == nil && $0.tmdbID == nil }.count ?? 0 }
    func isLoaded(_ account: MediaServerAccount) -> Bool { titles[account.id] != nil }

    // MARK: Accounts

    func addJellyfin(address: String, username: String, password: String) async throws {
        guard let base = URL.normalizedBase(address) else { throw HTTPError.transport("Enter the server's address.") }
        let login = try await Jellyfin.signIn(base: base, username: username.trimmed, password: password, deviceID: clientID)
        let old = accounts.first { $0.kind == .jellyfin && $0.base == base.absoluteString && $0.userID == login.userID }
        save(MediaServerAccount(id: old?.id ?? UUID().uuidString, kind: .jellyfin, name: login.serverName, base: base.absoluteString, userID: login.userID),
             token: login.token)
    }

    func requestPlexPin() async throws -> Plex.Pin { try await Plex.requestPin(clientID: clientID) }

    /// Waits for the code to be entered at plex.tv/link, then adds every server on that account.
    func finishPlex(_ pin: Plex.Pin) async throws {
        let end = Date().addingTimeInterval(pin.expiresIn)
        var token: String?
        while token == nil {
            guard Date() < end else { throw HTTPError.transport("The code expired. Try again.") }
            try await Task.sleep(nanoseconds: 3_000_000_000)
            do {
                token = try await Plex.checkPin(pin, clientID: clientID)
            } catch HTTPError.status(404, _) {
                throw HTTPError.transport("The code expired. Try again.")
            } catch {
                // Offline for a moment: keep waiting.
            }
        }
        guard let token else { return }
        let servers = try await Plex.servers(accountToken: token, clientID: clientID)
        if servers.isEmpty { throw HTTPError.transport("There's no Plex server on that account.") }
        for s in servers {
            let id = accounts.first { $0.kind == .plex && $0.serverID == s.id }?.id ?? UUID().uuidString
            Keychain.set(token, for: Self.accountTokenKey(id))
            save(MediaServerAccount(id: id, kind: .plex, name: s.name, base: "", serverID: s.id), token: s.token)
        }
    }

    private func save(_ account: MediaServerAccount, token: String) {
        Keychain.set(token, for: Self.tokenKey(account.id))
        accounts.removeAll { $0.id == account.id }
        accounts.append(account)
        persist()
        Task { await refresh(account, force: true) }
    }

    func remove(_ account: MediaServerAccount) {
        let token = token(account)
        accounts.removeAll { $0.id == account.id }
        persist()
        Keychain.set(nil, for: Self.tokenKey(account.id))
        Keychain.set(nil, for: Self.accountTokenKey(account.id))
        running.removeValue(forKey: account.id)?.task.cancel()
        titles[account.id] = nil
        browsable[account.id] = nil
        errors[account.id] = nil
        refreshedAt[account.id] = nil
        FileStore.remove(Self.cacheName(account.id))
        if account.kind == .jellyfin, let base = URL(string: account.base) {
            Task { await Jellyfin.signOut(base: base, token: token) }
        }
    }

    private func persist() { FileStore.save(accounts, Self.file, mirrorToDefaults: true) }
    private func token(_ account: MediaServerAccount) -> String { Keychain.get(Self.tokenKey(account.id)) ?? "" }
    private static func tokenKey(_ id: String) -> String { "mediaserver.\(id)" }
    private static func accountTokenKey(_ id: String) -> String { "mediaserver.\(id).account" }
    private nonisolated static func cacheName(_ id: String) -> String { "mediaserver-\(id).json" }

    // MARK: Library

    func refresh(_ account: MediaServerAccount, force: Bool = false) async {
        if !force, let last = refreshedAt[account.id], Date().timeIntervalSince(last) < 600 { return }
        if force { running.removeValue(forKey: account.id)?.task.cancel() }
        if let current = running[account.id] { return await current.task.value }
        let run = UUID()
        let task = Task {
            await load(account.id)
            if running[account.id]?.id == run { running[account.id] = nil }
        }
        running[account.id] = (run, task)
        await task.value
    }

    private func load(_ id: String) async {
        guard let account = accounts.first(where: { $0.id == id }) else { return }
        do {
            let list = try await onServer(account) { a, base, token in
                a.kind == .jellyfin ? try await Jellyfin.library(base: base, token: token, userID: a.userID)
                    : try await Plex.library(base: base, token: token)
            }.sorted { $0.added > $1.added }
            guard !Task.isCancelled, accounts.contains(where: { $0.id == id }) else { return }
            await show(account, list)
            guard !Task.isCancelled, accounts.contains(where: { $0.id == id }) else { return }
            errors[id] = nil
            refreshedAt[id] = Date()
            let name = Self.cacheName(id)
            await Task.detached { FileStore.save(list, name) }.value
            if !accounts.contains(where: { $0.id == id }) { FileStore.remove(name) }
        } catch {
            guard !Task.isCancelled, accounts.contains(where: { $0.id == id }) else { return }
            errors[id] = message(account, error)
        }
    }

    private func show(_ account: MediaServerAccount, _ list: [LibraryTitle]) async {
        let items = await Task.detached { () -> [MediaItem] in
            var seen = Set<String>()
            return list.compactMap(\.mediaItem).filter { seen.insert($0.id).inserted }
        }.value
        guard accounts.contains(where: { $0.id == account.id }) else { return }
        titles[account.id] = list
        browsable[account.id] = items
    }

    private func message(_ account: MediaServerAccount, _ error: Error) -> String {
        switch error {
        case HTTPError.unauthorized: return "\(account.name) signed this device out. Remove it and sign in again."
        case HTTPError.transport: return "Couldn't reach \(account.name)."
        default: return error.localizedDescription
        }
    }

    /// Runs a request; a Plex server that stopped answering is looked up again (home network, remote, relay).
    private func onServer<T>(_ account: MediaServerAccount, _ request: (MediaServerAccount, URL, String) async throws -> T) async throws -> T {
        var current = accounts.first { $0.id == account.id } ?? account
        if let base = URL(string: current.base), !current.base.isEmpty {
            do {
                return try await request(current, base, token(current))
            } catch HTTPError.unauthorized where current.kind == .plex {
                // The server's token may have been renewed.
            } catch HTTPError.transport where current.kind == .plex {
                // Another network than last time.
            }
        }
        try Task.checkCancellation()
        guard current.kind == .plex else { throw HTTPError.transport("Enter the server's address.") }
        let known = try await Plex.servers(accountToken: Keychain.get(Self.accountTokenKey(current.id)) ?? "", clientID: clientID)
        guard let server = known.first(where: { $0.id == current.serverID }), let base = await Plex.reachable(server) else {
            throw HTTPError.transport("Couldn't reach \(current.name).")
        }
        current.base = base.absoluteString
        current.name = server.name
        if let i = accounts.firstIndex(where: { $0.id == current.id }) {
            Keychain.set(server.token, for: Self.tokenKey(current.id))
            accounts[i] = current
            persist()
        }
        return try await request(current, base, server.token)
    }

    // MARK: Playback

    /// The files one of the user's servers has for a movie or an episode.
    func sources(_ account: MediaServerAccount, item: MediaItem, episode: EpisodeRef?) async -> [PlaybackSource] {
        // The first library load can take a while; after that the cached list is used and refreshed aside.
        if isLoaded(account) { Task { await refresh(account) } } else { await refresh(account) }
        let keys = (titles[account.id] ?? []).filter { $0.matches(item) }.map(\.key)
        guard !keys.isEmpty else { return [] }
        let found = try? await onServer(account) { a, base, token -> [PlaybackSource] in
            var out: [PlaybackSource] = []
            for key in keys {
                let files = a.kind == .jellyfin
                    ? try await Jellyfin.files(base: base, token: token, userID: a.userID, key: key, episode: episode)
                    : try await Plex.files(base: base, token: token, key: key, episode: episode)
                out += files.map { f in
                    var s = PlaybackSource(id: "mediaserver:\(a.id):\(f.id)",
                                           kind: .direct(f.url, headers: a.kind == .jellyfin ? Jellyfin.headers(token) : Plex.headers(token)),
                                           title: f.name ?? item.title, detail: "From your \(a.kind.label)", provider: a.name)
                    s.isCached = true
                    s.resolution = f.resolution
                    s.sizeBytes = f.size
                    s.tags = f.tags + (f.container?.split(separator: ",").first.map { [$0.uppercased()] } ?? [])
                    return s
                }
            }
            return out
        }
        return found ?? []
    }
}
