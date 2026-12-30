import Foundation
import Observation

/// What a room is watching: public ids only, everyone plays their own source.
struct PartyItem: Codable, Equatable {
    var type: String
    var title: String
    var year: Int?
    var imdbId: String?
    var tmdbId: Int?
    var season: Int?
    var episode: Int?
    var episodeTitle: String?

    var label: String {
        guard let season, let episode else { return title }
        return "\(title) S\(season)E\(episode)"
    }

    func matches(_ o: PartyItem) -> Bool {
        type == o.type && season == o.season && episode == o.episode
            && ((imdbId != nil && imdbId == o.imdbId) || (tmdbId != nil && tmdbId == o.tmdbId))
    }

    var mediaItem: MediaItem {
        MediaItem(id: imdbId ?? "tmdb:\(type):\(tmdbId ?? 0)", type: type == "series" ? .series : .movie, title: title, year: year,
                  poster: imdbId.flatMap { URL(string: "https://images.metahub.space/poster/medium/\($0)/img") },
                  imdbID: imdbId, tmdbID: tmdbId,
                  origin: imdbId.map { .stremio(addonID: "com.linvo.cinemeta", metaID: $0) } ?? .tmdb(id: tmdbId ?? 0))
    }
}

struct PartyRoom: Codable, Equatable {
    struct Member: Codable, Equatable { var name: String; var you: Bool? }
    var code: String
    var rev: Int64
    var stateRev: Int64
    var item: PartyItem
    var positionMs: Int64
    var paused: Bool
    var by: String
    var byYou: Bool?
    var members: [Member]

    var people: String { members.map { $0.you == true ? "you" : $0.name }.joined(separator: ", ") }
}

/// The player, as far as a room needs it.
@MainActor
protocol PartyPlayer: AnyObject {
    var partyItem: MediaItem { get }
    var partyEpisode: EpisodeRef? { get }
    var partyNextEpisode: EpisodeRef? { get }
    var partyPosition: Double { get }
    var partyDuration: Double { get }
    var partyPaused: Bool { get }
    /// Showing the title: not loading, buffering or handed over to another player.
    var partyReady: Bool { get }
    func partyFollow(position: Double?, paused: Bool)
    func partyPlayNext()
    func partyMessage(_ text: String)
}

/// Watch together through the sync server (server/PROTOCOL.md §6): play, pause and seeking are shared,
/// and a player that drifts away is brought back.
@MainActor
@Observable
final class WatchParty {
    static let shared = WatchParty()

    private(set) var room: PartyRoom?
    /// Why the room ended, or that the server can't be reached.
    private(set) var notice: String?

    @ObservationIgnored private var receivedAt = ContinuousClock.now
    @ObservationIgnored private var pollTask: Task<Void, Never>?
    @ObservationIgnored private var sendTask: Task<Void, Never>?
    @ObservationIgnored private var sending = false
    @ObservationIgnored private var correctedAt = ContinuousClock.now
    @ObservationIgnored private weak var player: PartyPlayer?
    /// What the player shows, with its ids looked up; nil until known.
    @ObservationIgnored private var playing: PartyItem?
    @ObservationIgnored private var identifyTask: Task<Void, Never>?
    /// This device moved the room to a new title and starts it once its player is ready.
    @ObservationIgnored private var startsRoom = false

    private struct Update: Encodable {
        var item: PartyItem?
        var positionMs: Int64
        var paused: Bool
    }

    private init() {}

    // MARK: Room

    /// Opens a room for what the player shows.
    func create(_ p: PartyPlayer) async throws {
        guard let item = await identify(p) else {
            throw SyncServerError.transport("This title has no IMDb or TMDB match, so others couldn't find it")
        }
        let update = Update(item: item, positionMs: ms(p.partyPosition), paused: p.partyPaused)
        enter(try await ServerSync.shared.watchRequest("POST", "api/watch", body: JSONEncoder().encode(update)))
        playing = item
    }

    @discardableResult
    func join(_ code: String) async throws -> PartyRoom {
        let plain = code.uppercased().filter { $0.isASCII && ($0.isLetter || $0.isNumber) }
        guard !plain.isEmpty else { throw SyncServerError.transport("Enter the code") }
        let r = try await ServerSync.shared.watchRequest("GET", "api/watch/\(plain)")
        enter(r)
        return r
    }

    private func enter(_ r: PartyRoom) {
        reset()
        notice = nil
        accept(r)
        pollTask = Task { await poll(r.code) }
        if let player { changed(player) }
    }

    func leave() {
        guard let code = room?.code else { return }
        reset()
        notice = nil
        Task { await ServerSync.shared.leaveWatch(code) }
    }

    /// Also when signed out of the sync server.
    func reset() {
        pollTask?.cancel(); pollTask = nil
        sendTask?.cancel(); sendTask = nil
        sending = false
        room = nil
        startsRoom = false
    }

    private func poll(_ code: String) async {
        while !Task.isCancelled {
            do {
                let r = try await ServerSync.shared.watchRequest("GET", "api/watch/\(code)", rev: room?.rev ?? 0, wait: 25)
                guard !Task.isCancelled else { return }
                notice = nil
                receive(r)
            } catch {
                guard !Task.isCancelled else { return }
                var ended = false
                switch error {
                case SyncServerError.unauthorized: ended = true
                case SyncServerError.status(let status, _): ended = status == 404 || status == 409
                default: break
                }
                if ended {
                    player?.partyMessage("Watching together has ended")
                    notice = error.localizedDescription
                    room = nil
                    return
                }
                notice = "Can't reach the sync server. Trying again…"
                try? await Task.sleep(nanoseconds: 3_000_000_000)
            }
        }
    }

    private func accept(_ r: PartyRoom) {
        room = r
        receivedAt = .now
    }

    private func receive(_ r: PartyRoom) {
        // An answer that was overtaken by our own update is dropped.
        guard let old = room, r.rev >= old.rev else { return }
        // A change of ours is on its way: it wins, and its answer brings the new state.
        if sending, r.stateRev != old.stateRev { return }
        accept(r)
        guard let p = player else { return }
        if r.members.count > old.members.count, let new = r.members.last { p.partyMessage("\(new.name) joined") }
        guard r.stateRev != old.stateRev, r.byYou != true else { return }
        if r.item.matches(old.item) {
            guard isFollowing else { return }
            if r.paused != old.paused {
                p.partyMessage(r.paused ? "\(r.by) paused" : "\(r.by) pressed play")
            } else {
                p.partyMessage("\(r.by) moved to \((Double(r.positionMs) / 1000).clockText)")
            }
            sync(p)
        } else if isFollowing {
            sync(p)
        } else if let playing, playing.matches(old.item), let season = r.item.season, let next = p.partyNextEpisode,
                  next.season == season, next.episode == r.item.episode {
            p.partyPlayNext()
        } else {
            p.partyMessage("\(r.by) moved on to \(r.item.label)")
        }
    }

    /// Where the room is now, in seconds.
    private var target: Double {
        guard let room else { return 0 }
        return Double(room.positionMs) / 1000 + (room.paused ? 0 : seconds(since: receivedAt))
    }

    private func seconds(since start: ContinuousClock.Instant) -> Double {
        let d = start.duration(to: .now).components
        return Double(d.seconds) + Double(d.attoseconds) / 1e18
    }

    private func ms(_ seconds: Double) -> Int64 { seconds.isFinite ? Int64(max(0, seconds) * 1000) : 0 }

    private var isFollowing: Bool {
        guard player != nil, let playing, let room else { return false }
        return room.item.matches(playing)
    }

    /// Speed can't be shared, so it stays normal while following.
    func locksSpeed(_ p: PartyPlayer) -> Bool { player === p && isFollowing }

    /// Brings the player to the room's position and pause state.
    private func sync(_ p: PartyPlayer) {
        guard let room, p.partyReady else { return }
        let to = target
        let inFile = p.partyDuration <= 0 || to < p.partyDuration - 1
        correctedAt = .now
        let far = abs(to - p.partyPosition) > (room.paused ? 0.5 : 1.5)
        p.partyFollow(position: inFile && far ? to : nil, paused: room.paused)
    }

    // MARK: From the player

    func attach(_ p: PartyPlayer) {
        player = p
        playing = nil
        if room != nil { changed(p) }
    }

    func detach(_ p: PartyPlayer) {
        guard player === p else { return }
        identifyTask?.cancel()
        player = nil
        playing = nil
        startsRoom = false
    }

    /// The player is about to load another title or episode.
    func moving(_ p: PartyPlayer) {
        guard player === p, room != nil else { return }
        startsRoom = isFollowing
        playing = nil
    }

    /// The player has a new title. The room moves with it if it was following along.
    func changed(_ p: PartyPlayer) {
        guard player === p, room != nil else { return }
        identifyTask?.cancel()
        identifyTask = Task {
            guard let item = await identify(p), !Task.isCancelled, player === p, let room else { return }
            playing = item
            if room.item.matches(item) {
                startsRoom = startsRoom && room.paused
                if p.partyReady { started(p) }
            } else if startsRoom {
                // Waits at the start until this device shows the first picture.
                await send(p, Update(item: item, positionMs: 0, paused: true))
                if !Task.isCancelled, p.partyReady { started(p) }
            }
        }
    }

    /// The first picture of a title.
    func started(_ p: PartyPlayer) {
        guard player === p, isFollowing else { return }
        let starts = startsRoom && room?.paused == true
        startsRoom = false
        if starts { userChanged(p) } else { sync(p) }
    }

    /// The user pressed play or pause.
    func userPaused(_ p: PartyPlayer, _ paused: Bool) {
        guard player === p, isFollowing else { return }
        // Back after pausing alone (a call, another app): catch up instead of pulling everyone back.
        if !paused, room?.paused == false { sync(p) } else { userChanged(p, paused: paused) }
    }

    /// The user moved to another position, or pressed play or pause: everyone follows.
    func userChanged(_ p: PartyPlayer, paused: Bool? = nil) {
        guard player === p, isFollowing else { return }
        sendTask?.cancel()
        sending = true
        sendTask = Task {
            // Repeated presses become one change.
            try? await Task.sleep(nanoseconds: 300_000_000)
            guard !Task.isCancelled else { return }
            await send(p, Update(item: nil, positionMs: ms(p.partyPosition), paused: paused ?? p.partyPaused))
            if !Task.isCancelled { sending = false }
        }
    }

    private func send(_ p: PartyPlayer, _ update: Update) async {
        guard let code = room?.code else { return }
        do {
            let r = try await ServerSync.shared.watchRequest("POST", "api/watch/\(code)", body: JSONEncoder().encode(update))
            if let room, room.code == code, r.rev >= room.rev { accept(r) }
        } catch {
            guard !Task.isCancelled else { return }
            p.partyMessage("The others didn't get that: no connection to the sync server")
        }
    }

    /// Called every second while playing: brings a player that stalled or drifted back in step.
    func tick(_ p: PartyPlayer) {
        guard let room, player === p, isFollowing, p.partyReady, !p.partyPaused, !room.paused, !startsRoom, !sending,
              seconds(since: correctedAt) >= 10 else { return }
        let to = target
        if p.partyDuration > 0, to > p.partyDuration - 3 { return }
        if abs(to - p.partyPosition) > 3 { sync(p) }
    }

    private func identify(_ p: PartyPlayer) async -> PartyItem? {
        let episode = p.partyEpisode
        let item = p.partyItem
        guard item.type == .movie || (item.type == .series && episode != nil) else { return nil }
        var imdb = item.imdbID.flatMap { $0.hasPrefix("tt") ? $0 : nil }
        var tmdb = item.tmdbID.flatMap { $0 > 0 ? $0 : nil }
        // Both ids where possible, so a device that only knows one of them still recognises the title.
        if imdb == nil || tmdb == nil {
            let found = await MetadataService.shared.details(for: item).item
            imdb = imdb ?? found.imdbID.flatMap { $0.hasPrefix("tt") ? $0 : nil }
            tmdb = tmdb ?? found.tmdbID.flatMap { $0 > 0 ? $0 : nil }
        }
        guard imdb != nil || tmdb != nil else { return nil }
        return PartyItem(type: item.type == .series ? "series" : "movie", title: item.title.isEmpty ? "Untitled" : item.title, year: item.year,
                         imdbId: imdb, tmdbId: tmdb, season: item.type == .series ? episode?.season : nil,
                         episode: item.type == .series ? episode?.episode : nil, episodeTitle: item.type == .series ? episode?.title : nil)
    }
}
