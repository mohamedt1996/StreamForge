import AppIntents
import Foundation

/// A live channel Siri / Shortcuts can tune ("Play BBC One in StreamForge").
struct ChannelEntity: AppEntity {
    static var typeDisplayRepresentation: TypeDisplayRepresentation = "Channel"
    static var defaultQuery = ChannelQuery()

    var id: Int
    var name: String
    var number: Int?

    var displayRepresentation: DisplayRepresentation {
        if let number {
            return DisplayRepresentation(title: "\(name)", subtitle: "Channel \(number)")
        }
        return DisplayRepresentation(title: "\(name)")
    }

    init(id: Int, name: String, number: Int?) {
        self.id = id
        self.name = name
        self.number = number
    }
}

struct ChannelQuery: EntityStringQuery {
    func entities(for identifiers: [Int]) async throws -> [ChannelEntity] {
        await MainActor.run {
            identifiers.compactMap { id in
                DispatcharrStore.shared.channel(id).map { ChannelEntity(id: $0.id, name: $0.name, number: $0.number) }
            }
        }
    }

    func entities(matching string: String) async throws -> [ChannelEntity] {
        await MainActor.run {
            let q = string.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            guard !q.isEmpty else { return [] }
            let channels = DispatcharrStore.shared.channels
            if let n = Int(q) {
                return channels.filter { $0.number == n }.map { ChannelEntity(id: $0.id, name: $0.name, number: $0.number) }
            }
            let exact = channels.filter { $0.name.lowercased() == q }
            let prefix = channels.filter { $0.name.lowercased().hasPrefix(q) && $0.name.lowercased() != q }
            let contains = channels.filter { !$0.name.lowercased().hasPrefix(q) && $0.name.lowercased().contains(q) }
            return Array((exact + prefix + contains).prefix(25)).map { ChannelEntity(id: $0.id, name: $0.name, number: $0.number) }
        }
    }

    func suggestedEntities() async throws -> [ChannelEntity] {
        await MainActor.run {
            let store = DispatcharrStore.shared
            let library = LibraryStore.shared
            var ids = library.favoriteChannelIDs
            for id in library.recentChannelIDs where !ids.contains(id) { ids.append(id) }
            // Siri only matches spoken channel names ("Play BBC One") against these suggestions, so
            // favorites and recents come first, then the rest of the lineup.
            var list = ids.compactMap { store.channel($0) }
            let chosen = Set(list.map(\.id))
            list += store.channels.filter { !chosen.contains($0.id) }
            return list.prefix(150).map { ChannelEntity(id: $0.id, name: $0.name, number: $0.number) }
        }
    }
}

struct PlayChannelIntent: AppIntent {
    static var title: LocalizedStringResource = "Play Channel"
    static var description = IntentDescription("Opens StreamForge and tunes a live TV channel.")
    static var openAppWhenRun: Bool = true

    @Parameter(title: "Channel")
    var channel: ChannelEntity

    static var parameterSummary: some ParameterSummary {
        Summary("Play \(\.$channel)")
    }

    init() {}

    init(channel: ChannelEntity) {
        self.channel = channel
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        AppRouter.shared.tuneChannel(id: channel.id)
        return .result()
    }
}

/// A radio station ("Play Nogoum FM in StreamForge").
struct StationEntity: AppEntity {
    static var typeDisplayRepresentation: TypeDisplayRepresentation = "Radio Station"
    static var defaultQuery = StationQuery()

    var id: String
    var name: String

    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(name)") }

    init(_ station: RadioStation) {
        id = station.id
        name = station.name
    }
}

struct StationQuery: EntityStringQuery {
    /// The person's own stations, favorites first.
    @MainActor static var own: [RadioStation] {
        var seen = Set<String>()
        let library = LibraryStore.shared
        return (library.favoriteRadio + library.recentStations + DispatcharrStore.shared.channels.filter(\.isRadio).map(RadioStation.init)).filter { seen.insert($0.id).inserted }
    }

    static func find(_ id: String) async -> RadioStation? {
        if let known = await MainActor.run(body: { own.first { $0.id == id } }) { return known }
        return await RadioDirectory.shared.station(id)
    }

    func entities(for identifiers: [String]) async throws -> [StationEntity] {
        var found: [StationEntity] = []
        for id in identifiers { if let station = await Self.find(id) { found.append(StationEntity(station)) } }
        return found
    }

    func entities(matching string: String) async throws -> [StationEntity] {
        let words = string.trimmed
        guard !words.isEmpty else { return [] }
        let own = await MainActor.run { Self.own.filter { $0.name.localizedCaseInsensitiveContains(words) } }
        if own.count >= 5 { return own.prefix(25).map(StationEntity.init) }
        let more = (try? await RadioDirectory.shared.search(RadioQuery(name: words))) ?? []
        return (own + more.filter { s in !own.contains { $0.id == s.id } }).prefix(25).map(StationEntity.init)
    }

    /// Siri knows only these by name. All phrases of an app together have a limit, which the channels share.
    func suggestedEntities() async throws -> [StationEntity] {
        await MainActor.run { Self.own.prefix(50).map(StationEntity.init) }
    }
}

enum RadioIntentError: Error, CustomLocalizedStringResourceConvertible {
    case silent, none

    var localizedStringResource: LocalizedStringResource {
        switch self {
        case .silent: "This station isn't answering."
        case .none: "Choose a station in StreamForge first."
        }
    }
}

/// Plays without opening the app, so it also works with the phone locked and in a car, where Siri opens no apps.
struct PlayStationIntent: AudioPlaybackIntent {
    static var title: LocalizedStringResource = "Play Radio Station"
    static var description = IntentDescription("Plays a radio station in StreamForge.")
    static var openAppWhenRun: Bool = false
    static var authenticationPolicy: IntentAuthenticationPolicy = .alwaysAllowed

    @Parameter(title: "Station")
    var station: StationEntity

    static var parameterSummary: some ParameterSummary {
        Summary("Play \(\.$station)")
    }

    init() {}

    @MainActor
    func perform() async throws -> some IntentResult {
        guard let found = await StationQuery.find(station.id) else { throw RadioIntentError.silent }
        RadioPlayer.shared.play(found, here: true)
        guard await RadioPlayer.shared.started() else { throw RadioIntentError.silent }
        return .result()
    }
}

/// The station that played last, or the first favorite.
struct PlayRadioIntent: AudioPlaybackIntent {
    static var title: LocalizedStringResource = "Play Radio"
    static var description = IntentDescription("Plays the station you listened to last.")
    static var openAppWhenRun: Bool = false
    static var authenticationPolicy: IntentAuthenticationPolicy = .alwaysAllowed

    init() {}

    @MainActor
    func perform() async throws -> some IntentResult {
        let library = LibraryStore.shared
        guard let station = library.recentStations.first ?? library.favoriteRadio.first else { throw RadioIntentError.none }
        RadioPlayer.shared.play(station, here: true)
        guard await RadioPlayer.shared.started() else { throw RadioIntentError.silent }
        return .result()
    }
}

struct ResumeWatchingIntent: AppIntent {
    static var title: LocalizedStringResource = "Resume Watching"
    static var description = IntentDescription("Opens StreamForge and resumes what you watched last.")
    static var openAppWhenRun: Bool = true

    init() {}

    @MainActor
    func perform() async throws -> some IntentResult {
        AppRouter.shared.resumeLatest()
        return .result()
    }
}

struct SearchIntent: AppIntent {
    static var title: LocalizedStringResource = "Search StreamForge"
    static var description = IntentDescription("Opens StreamForge's search with your query.")
    static var openAppWhenRun: Bool = true

    @Parameter(title: "Search for")
    var query: String

    static var parameterSummary: some ParameterSummary {
        Summary("Search for \(\.$query)")
    }

    init() {}

    @MainActor
    func perform() async throws -> some IntentResult {
        AppRouter.shared.openSearch(query)
        return .result()
    }
}

struct StreamForgeShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: PlayChannelIntent(),
            phrases: [
                "Play \(\.$channel) in \(.applicationName)",
                "Watch \(\.$channel) on \(.applicationName)",
                "Tune \(.applicationName) to \(\.$channel)",
            ],
            shortTitle: "Play Channel",
            systemImageName: "dot.radiowaves.left.and.right")
        AppShortcut(
            intent: PlayStationIntent(),
            phrases: [
                "Play \(\.$station) in \(.applicationName)",
                "Play \(\.$station) on \(.applicationName)",
                "Play \(\.$station) radio in \(.applicationName)",
            ],
            shortTitle: "Play Radio Station",
            systemImageName: "radio")
        AppShortcut(
            intent: PlayRadioIntent(),
            phrases: [
                "Play radio in \(.applicationName)",
                "Play the radio in \(.applicationName)",
                "Play \(.applicationName) radio",
            ],
            shortTitle: "Play Radio",
            systemImageName: "radio")
        AppShortcut(
            intent: ResumeWatchingIntent(),
            phrases: [
                "Resume watching in \(.applicationName)",
                "Continue watching in \(.applicationName)",
            ],
            shortTitle: "Resume Watching",
            systemImageName: "play.fill")
        AppShortcut(
            intent: SearchIntent(),
            phrases: [
                "Search \(.applicationName)",
                "Search in \(.applicationName)",
            ],
            shortTitle: "Search",
            systemImageName: "magnifyingglass")
    }
}
