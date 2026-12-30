import SwiftUI

@MainActor
@Observable
final class SearchModel {
    struct ResultGroup: Identifiable {
        var id: String
        var title: String
        var items: [MediaItem]
    }

    var query = ""
    private(set) var channels: [XCChannel] = []
    private(set) var airings: [LiveProgrammeEntry] = []
    private(set) var groups: [ResultGroup] = []
    private(set) var searching = false
    private(set) var recent: [String] = []
    private var task: Task<Void, Never>?

    func run() {
        task?.cancel()
        let q = query.trimmed
        guard q.count >= 2 else {
            channels = []; airings = []; groups = []; searching = false
            return
        }
        searching = true
        task = Task {
            try? await Task.sleep(nanoseconds: 350_000_000)
            guard !Task.isCancelled else { return }
            await search(q)
        }
    }

    // Past searches, per profile. A search counts as one once something it found was opened.
    private var recentKey: String { "search.recent.\(ProfileStore.shared.activeProfileID.uuidString)" }

    func loadRecent() { recent = UserDefaults.standard.stringArray(forKey: recentKey) ?? [] }

    func remember() {
        let q = query.trimmed
        guard q.count >= 2 else { return }
        recent = Array(([q] + recent.filter { $0.caseInsensitiveCompare(q) != .orderedSame }).prefix(8))
        UserDefaults.standard.set(recent, forKey: recentKey)
    }

    func forgetRecent() {
        recent = []
        UserDefaults.standard.removeObject(forKey: recentKey)
    }

    private func search(_ q: String) async {
        let store = DispatcharrStore.shared
        let index = VODIndex.shared

        // Local results: matched off the main thread (the library can hold tens of thousands of
        // titles), stopping at the first 30 / 40 hits, and dropped if a newer query started.
        let local = await Self.localMatches(q, channels: store.channels, movies: index.movies, series: index.series)
        guard !Task.isCancelled, q == query.trimmed else { return }
        channels = local.channels
        var newGroups: [ResultGroup] = []
        let movies = local.movies
        let series = local.series
        if !movies.isEmpty { newGroups.append(ResultGroup(id: "server-movies", title: "Movies on \(store.activeServer?.name ?? "your server")", items: Array(movies.prefix(40)))) }
        if !series.isEmpty { newGroups.append(ResultGroup(id: "server-series", title: "Series on \(store.activeServer?.name ?? "your server")", items: Array(series.prefix(40)))) }
        groups = newGroups
        let found = await GuideStore.shared.search(q, in: store.channels)
        guard !Task.isCancelled, q == query.trimmed else { return }
        airings = found

        // Remote results stream in.
        let tmdb = MetadataService.shared.tmdb
        async let tmdbResults: [MediaItem] = tmdb.isConfigured ? ((try? await tmdb.search(q)) ?? []) : []
        async let addonResults = AddonManager.shared.search(q)
        let t = await tmdbResults
        guard !Task.isCancelled, q == query.trimmed else { return }
        if !t.isEmpty { groups.append(ResultGroup(id: "tmdb", title: "TMDB", items: t)) }
        for r in await addonResults {
            guard !Task.isCancelled, q == query.trimmed else { return }
            let typeName = r.catalog.type == "movie" ? "Movies" : r.catalog.type == "series" ? "Series" : r.catalog.type.capitalized
            groups.append(ResultGroup(id: "\(r.addon.id)/\(r.catalog.identity)", title: "\(typeName) · \(r.addon.manifest.name)",
                                items: r.metas.prefix(40).map { $0.mediaItem(addonID: r.addon.id) }))
        }
        searching = false
    }

    private struct LocalMatches: Sendable {
        var channels: [XCChannel]
        var movies: [MediaItem]
        var series: [MediaItem]
    }

    nonisolated private static func localMatches(_ q: String, channels: [XCChannel], movies: [MediaItem], series: [MediaItem]) async -> LocalMatches {
        await detachedCancellable { () -> LocalMatches in
            let fold: String.CompareOptions = [.caseInsensitive, .diacriticInsensitive]
            func first<T>(_ list: [T], _ limit: Int, _ text: (T) -> String) -> [T] {
                var out: [T] = []
                for (n, x) in list.enumerated() {
                    if n % 4096 == 0, Task.isCancelled { break }
                    if text(x).range(of: q, options: fold) != nil {
                        out.append(x)
                        if out.count == limit { break }
                    }
                }
                return out
            }
            return LocalMatches(channels: first(channels, 30) { $0.name },
                                movies: first(movies, 40) { $0.title },
                                series: first(series, 40) { $0.title })
        }
    }
}

struct SearchView: View {
    @Environment(AppRouter.self) private var router
    @Environment(PlayerCoordinator.self) private var player
    @Environment(AddonManager.self) private var addons
    @State private var model = SearchModel()
    @State private var scheduleFor: XCChannel?

    var body: some View {
        @Bindable var model = model
        ScrollView {
            LazyVStack(alignment: .leading, spacing: Theme.rowSpacing) {
                #if os(tvOS)
                TextField("Search movies, series, channels, programmes", text: $model.query)
                    .padding(.horizontal, Theme.gutter)
                #endif
                if model.query.trimmed.count < 2 {
                    if !model.recent.isEmpty { recentSearches }
                    browse
                } else {
                    if !model.channels.isEmpty {
                        Shelf(title: "Live Channels", items: model.channels) { ch in
                            Button { model.remember(); player.playChannel(ch, in: model.channels) } label: { ChannelTile(channel: ch) }
                                .cardButtonStyle()
                        }
                    }
                    if !model.airings.isEmpty { airings }
                    ForEach(model.groups) { g in
                        Shelf(title: g.title, items: g.items) { item in
                            Button { model.remember(); router.push(.detail(item)) } label: { PosterCard(item: item) }
                                .cardButtonStyle()
                                .contextMenu { MediaContextMenu(item: item) }
                        }
                    }
                    if model.searching {
                        ProgressView().frame(maxWidth: .infinity).padding()
                    } else if model.groups.isEmpty && model.channels.isEmpty && model.airings.isEmpty {
                        EmptyStateView(icon: "magnifyingglass", title: "No results", message: "Try another title, or add more addons with search catalogs.")
                    }
                }
            }
            .padding(.vertical, 12)
        }
        .screenBackground()
        .navigationTitle("Search")
        #if os(iOS)
        .searchable(text: $model.query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Movies, series, channels, programmes")
        #endif
        .onChange(of: model.query) {
            model.run()
            #if os(iOS)
            RemotePhone.shared.shows(.search, nil, query: model.query)
            #endif
        }
        .onChange(of: router.pendingSearch, initial: true) { _, text in
            guard let text else { return }
            model.query = text
            router.pendingSearch = nil
        }
        .task(id: ProfileStore.shared.activeProfileID) { model.loadRecent() }
        .sheet(item: $scheduleFor) { ChannelProgrammeSheet(channel: $0) }
    }

    private var recentSearches: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "Recent searches", action: { model.forgetRecent() }, actionLabel: "Clear".localizedUI)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(model.recent, id: \.self) { text in
                        Button { model.query = text } label: {
                            Label(text, systemImage: "clock.arrow.circlepath")
                                .font(.subheadline.weight(.semibold)).lineLimit(1)
                                .padding(.horizontal, 14).padding(.vertical, 10)
                                .background(Theme.surface, in: Capsule())
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, Theme.gutter)
                #if os(tvOS)
                .padding(.vertical, 16)
                #endif
            }
        }
    }

    /// Programmes on now play, later ones open the channel's schedule.
    private var airings: some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: "In the TV Guide")
            ForEach(Array(model.airings.enumerated()), id: \.offset) { _, a in
                Button {
                    model.remember()
                    if a.programme.isLive { player.playChannel(a.channel, in: []) } else { scheduleFor = a.channel }
                } label: { airingRow(a) }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, Theme.gutter)
        }
    }

    private func airingRow(_ a: LiveProgrammeEntry) -> some View {
        let time = a.programme.isLive ? "On now" : a.programme.start.formatted(.dateTime.weekday(.abbreviated).day().month(.abbreviated).hour().minute())
        return HStack(spacing: 10) {
            RemoteImage(url: a.channel.icon, contentMode: .fit, placeholderSymbol: "tv").frame(width: 40, height: 40)
            VStack(alignment: .leading, spacing: 2) {
                Text(a.programme.title).font(.subheadline.weight(.semibold)).lineLimit(1)
                Text("\(a.channel.name) · \(time)").font(.caption).foregroundStyle(Theme.secondaryText).lineLimit(1)
            }
            Spacer(minLength: 0)
            if a.programme.isLive { LiveBadge() }
        }
        .padding(10)
        .background(Theme.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    /// Shown before typing: addon catalogs to explore.
    private var browse: some View {
        VStack(alignment: .leading, spacing: 12) {
            SectionHeader(title: "Explore Addon Catalogs")
            LazyVGrid(columns: [GridItem(.adaptive(minimum: tileWidth), spacing: 10)], spacing: 10) {
                ForEach(Array(addons.catalogs.enumerated()), id: \.element.id) { index, entry in
                    let typeName = entry.catalog.type == "movie" ? "Movies" : entry.catalog.type == "series" ? "Series" : entry.catalog.type.capitalized
                    let title = "\(entry.catalog.name ?? entry.catalog.id) \(typeName)"
                    Button {
                        router.push(.addonCatalog(addonID: entry.addon.id, type: entry.catalog.type, catalogID: entry.catalog.id, title: title))
                    } label: {
                        CatalogTile(title: title, addon: entry.addon.manifest.name, symbol: entry.catalog.type == "series" ? "tv" : "film", index: index)
                    }
                    .cardButtonStyle()
                }
            }
            .padding(.horizontal, Theme.gutter)
        }
    }

    private var tileWidth: CGFloat {
        #if os(tvOS)
        return 380
        #else
        return 150
        #endif
    }
}

/// A catalog as a coloured tile, its kind drawn large in the corner.
private struct CatalogTile: View {
    var title: String
    var addon: String
    var symbol: String
    var index: Int

    private static let colors: [Color] = [
        Color(red: 0.42, green: 0.25, blue: 0.82), Color(red: 0.71, green: 0.22, blue: 0.29), Color(red: 0.11, green: 0.44, blue: 0.66),
        Color(red: 0.11, green: 0.50, blue: 0.37), Color(red: 0.69, green: 0.39, blue: 0.11), Color(red: 0.64, green: 0.23, blue: 0.49),
    ]

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(title).font(.subheadline.weight(.semibold)).lineLimit(2).multilineTextAlignment(.leading)
            Text(addon).font(.caption).foregroundStyle(.white.opacity(0.78)).lineLimit(1)
        }
        .foregroundStyle(.white)
        .padding(14)
        .frame(maxWidth: .infinity, minHeight: height, maxHeight: height, alignment: .topLeading)
        .background(alignment: .bottomTrailing) {
            Image(systemName: symbol).font(.system(size: height * 0.72, weight: .bold)).foregroundStyle(.white.opacity(0.16))
                .offset(x: height * 0.14, y: height * 0.16)
                .accessibilityHidden(true)
        }
        .background {
            let color = Self.colors[index % Self.colors.count]
            color.overlay(LinearGradient(colors: [.clear, .black.opacity(0.45)], startPoint: .topLeading, endPoint: .bottomTrailing))
        }
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .hairline(16)
    }

    private var height: CGFloat {
        #if os(tvOS)
        return 170
        #else
        return 96
        #endif
    }
}

/// Paginated grid for one Stremio addon catalog, with genre filter when the addon supports it.
struct AddonCatalogView: View {
    var addonID: String
    var type: String
    var catalogID: String
    var title: String
    @Environment(AddonManager.self) private var addons
    @Environment(AppRouter.self) private var router
    @State private var items: [MediaItem] = []
    // True from the start, so the page doesn't open on "Nothing here".
    @State private var loading = true
    @State private var exhausted = false
    @State private var failed = false
    @State private var genre: String?
    @State private var loadedGenre: String?

    private var entry: (addon: InstalledAddon, catalog: StremioManifest.Catalog)? {
        guard let addon = addons.addons.first(where: { $0.id == addonID }),
              let cat = addon.manifest.catalogs?.first(where: { $0.id == catalogID && $0.type == type }) else { return nil }
        return (addon, cat)
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                if let genres = entry?.catalog.genreOptions, !genres.isEmpty {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            genreChip(nil, label: "All")
                            ForEach(genres, id: \.self) { genreChip($0, label: $0) }
                        }
                        .padding(.horizontal, Theme.gutter)
                    }
                }
                PosterGrid(items: items, onSelect: { router.push(.detail($0)) }) {
                    Task { await loadMore() }
                }
                if loading {
                    ProgressView().frame(maxWidth: .infinity).padding()
                } else if items.isEmpty {
                    ListProblem(failed: failed) { Task { await loadMore() } }
                }
            }
            .padding(.vertical, 12)
        }
        .screenBackground()
        .navigationTitle(title)
        .task(id: genre) {
            // Coming back from a title keeps the list and the place in it.
            guard items.isEmpty || loadedGenre != genre else { return }
            loadedGenre = genre
            items = []
            exhausted = false
            failed = false
            loading = false
            await loadMore()
        }
    }

    private func genreChip(_ value: String?, label: String) -> some View {
        Button { genre = value } label: {
            Text(label).font(.subheadline.weight(.semibold))
                .padding(.horizontal, 12).padding(.vertical, 7)
                .background(genre == value ? AnyShapeStyle(Theme.accentGradient) : AnyShapeStyle(Theme.surface), in: Capsule())
        }
        .buttonStyle(.plain)
    }

    private func loadMore() async {
        guard let entry, !loading, !exhausted else { return }
        loading = true
        var extra: [String: String] = [:]
        if let genre { extra["genre"] = genre }
        if !items.isEmpty {
            guard entry.catalog.supportsSkip || entry.addon.manifest.id == "com.linvo.cinemeta" else { exhausted = true; loading = false; return }
            extra["skip"] = String(items.count)
        }
        let asked = genre
        let answer = try? await addons.catalog(entry.addon, entry.catalog, extra: extra)
        // Another genre was chosen meanwhile: its own request fills the page.
        guard asked == genre else { return }
        guard let metas = answer else {
            // Not "the end of the list": scrolling or Retry asks again.
            loading = false
            failed = !Task.isCancelled
            return
        }
        failed = false
        let new = metas.map { $0.mediaItem(addonID: entry.addon.id) }.filter { n in !items.contains { $0.id == n.id } }
        if new.isEmpty { exhausted = true }
        items.append(contentsOf: new)
        loading = false
    }
}

/// In place of an empty grid: says whether the list is empty or couldn't be loaded.
private struct ListProblem: View {
    var failed: Bool
    var retry: () -> Void

    var body: some View {
        if failed {
            EmptyStateView(icon: "wifi.exclamationmark", title: "Couldn't load this list", message: "Check your connection and try again.",
                           actionTitle: "Retry", action: retry)
        } else {
            EmptyStateView(icon: "tray", title: "Nothing here", message: "This list is empty.")
        }
    }
}

struct TMDBListView: View {
    var path: String
    var type: MediaType
    var title: String
    @Environment(AppRouter.self) private var router
    @State private var items: [MediaItem] = []
    @State private var page = 1
    // True from the start, so the page doesn't open on "Nothing here".
    @State private var loading = true
    @State private var failed = false

    var body: some View {
        ScrollView {
            PosterGrid(items: items, onSelect: { router.push(.detail($0)) }) { Task { await load() } }
                .padding(.vertical, 12)
            if loading {
                ProgressView().padding()
            } else if items.isEmpty {
                ListProblem(failed: failed) { Task { await load() } }
            }
        }
        .screenBackground()
        .navigationTitle(title)
        .task {
            guard items.isEmpty else { return }
            loading = false
            await load()
        }
    }

    private func load() async {
        guard !loading, page <= 20 else { return }
        loading = true
        guard let new = try? await MetadataService.shared.tmdb.list(path, type: type, page: page) else {
            loading = false
            failed = !Task.isCancelled
            return
        }
        failed = false
        items.append(contentsOf: new.filter { n in !items.contains { $0.id == n.id } })
        page += 1
        loading = false
    }
}
