import SwiftUI

@MainActor
@Observable
final class DetailModel {
    var details: MediaDetails
    var loading = true
    var season: Int?
    var episodes: [EpisodeRef] = []
    var loadingEpisodes = false
    var sources: SourcesModel?
    /// The streaming services that have it, in every country.
    var watchProviders: WatchProviders?

    init(item: MediaItem) { details = MediaDetails(item: item) }

    func load() async {
        guard loading else { return }
        let d = await MetadataService.shared.details(for: details.item)
        details = d
        loading = false
        // Faces for cast lists that came as plain names; runs alongside sources/episodes.
        Task { await resolveCastPhotos() }
        Task { await findWatchProviders() }
        if d.item.type == .series {
            let lib = LibraryStore.shared
            let resumeSeason = lib.latestEpisodeProgress(for: d.item)?.episode?.season
            let first = d.seasons.first { $0.number > 0 }?.number ?? d.seasons.first?.number
            await selectSeason(resumeSeason ?? first ?? 1)
        } else if d.item.type == .movie {
            let s = SourcesModel(item: d.item, episode: nil)
            sources = s
            await s.load()
        }
    }

    func resolveCastPhotos() async {
        let snapshot = details
        let resolved = await MetadataService.shared.castWithPhotos(for: snapshot)
        guard resolved != details.cast, details.item.id == snapshot.item.id else { return }
        details.cast = resolved
    }

    private func findWatchProviders() async {
        let item = details.item
        let tmdb = MetadataService.shared.tmdb
        // Other apps don't know this app's kids mode.
        guard tmdb.isConfigured, let id = item.tmdbID, item.type == .movie || item.type == .series, !ProfileStore.shared.isKidsMode else { return }
        watchProviders = try? await tmdb.watchProviders(id: id, type: item.type)
    }

    func selectSeason(_ number: Int) async {
        season = number
        loadingEpisodes = true
        let eps = await MetadataService.shared.episodes(for: details, season: number)
        if season == number { episodes = eps }
        loadingEpisodes = false
    }

    /// Episodes after `episode` in the loaded season, for autoplay.
    func upcoming(after episode: EpisodeRef) -> [EpisodeRef] {
        guard let i = episodes.firstIndex(where: { $0.id == episode.id }) else { return [] }
        return Array(episodes.dropFirst(i + 1))
    }

    /// The episode the big Play button should start.
    func nextEpisodeToWatch() -> EpisodeRef? {
        let lib = LibraryStore.shared
        if let p = lib.latestEpisodeProgress(for: details.item), let ep = p.episode {
            if !p.isFinished, let match = episodes.first(where: { $0.season == ep.season && $0.episode == ep.episode }) { return match }
            if p.isFinished, let index = episodes.firstIndex(where: { $0.id == ep.id }),
               let next = episodes.dropFirst(index + 1).first(where: { !lib.isWatched(details.item, episode: $0) }) { return next }
        }
        return episodes.first { !lib.isWatched(details.item, episode: $0) } ?? episodes.first
    }
}

struct MediaDetailView: View {
    @Environment(LibraryStore.self) private var library
    @Environment(PlayerCoordinator.self) private var player
    @Environment(AppRouter.self) private var router
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var scenePhase
    #if os(iOS)
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    #endif
    @State private var model: DetailModel
    @State private var sourceSheet: SourceSheetContext?
    @State private var downloadSheet: DownloadSheetContext?
    @State private var expandedOverview = false
    @State private var trailer = TrailerController()
    @State private var showTrailer = false
    @State private var showShare = false
    @State private var heroVisible = true
    @State private var pageVisible = false
    @State private var appearedAt = Date()

    init(item: MediaItem) {
        _model = State(initialValue: DetailModel(item: item))
    }

    private var item: MediaItem { model.details.item }

    var body: some View {
        // Every size on this page comes from the live container size (never cached in @State), so
        // rotation, iPad split view and the player's landscape lock/unlock simply lay it out again.
        GeometryReader { geo in
            let layout = detailLayout(for: geo)
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    header(layout)
                    actions
                    if let overview = item.overview, !overview.isEmpty { overviewView(overview) }
                    #if os(iOS)
                    whereToWatch
                    #endif
                    if item.type == .series { seasonsAndEpisodes(layout) }
                    if item.type == .movie, let sources = model.sources { inlineSources(sources) }
                    #if os(tvOS)
                    // Below the episodes: with a remote, every row in front of them is one more press.
                    whereToWatch
                    #endif
                    if item.type == .movie, let collection = model.details.collection {
                        CollectionRow(collection: collection, currentItem: item)
                    }
                    castRow
                    similarRow
                    infoSection
                    Color.clear.frame(height: 30)
                }
                // Exactly the visible width: a row that can't shrink any further is cut off on
                // its own instead of stretching the whole page past the screen edges.
                .frame(width: layout.width, alignment: .leading)
            }
            .ignoresSafeArea(edges: .top)
        }
        .ambientBackground(item.backdrop ?? item.poster)
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(.hidden, for: .navigationBar)
        #endif
        .task {
            NewEpisodeTracker.shared.markSeen(item)
            await model.load()
        }
        // Trailer: backdrop first, video ~2.5 s after the page appeared; paused whenever the hero
        // is scrolled away, the app is in the background, a player/sheet covers it or the page is left.
        .onAppear { pageVisible = true; appearedAt = Date() }
        .onDisappear { pageVisible = false }
        .onChange(of: trailerActive, initial: true) { _, active in trailer.setActive(active) }
        .onChange(of: model.details.trailerSources, initial: true) { _, sources in
            let remaining = TrailerPolicy.startDelay - Date().timeIntervalSince(appearedAt)
            trailer.setSources(sources, delay: max(0.4, remaining))
        }
        .sheet(isPresented: $showTrailer) {
            TrailerPreviewSheet(title: item.title, sources: model.details.trailerSources)
        }
        .sheet(isPresented: $showShare) { ShareTitleSheet(item: item) }
        .sheet(item: $sourceSheet) { ctx in
            SourcesSheet(context: ctx)
        }
        #if os(iOS)
        .sheet(item: $downloadSheet) { ctx in
            DownloadSourceSheet(context: ctx)
        }
        #endif
    }

    // MARK: Layout

    /// Sizes for one layout pass, computed from the device and the container (portrait,
    /// landscape, split view): see `HeroMetrics.detail`.
    private struct DetailLayout {
        /// Visible width (inside the horizontal safe area, so clear of the notch in landscape).
        var width: CGFloat
        var hero: HeroMetrics
        var episodeStillWidth: CGFloat
        var heroHeight: CGFloat { hero.height }
        var showsHeroPoster: Bool { hero.showsPoster }
    }

    private var isRegularWidth: Bool {
        #if os(iOS)
        return horizontalSizeClass == .regular
        #else
        return true
        #endif
    }

    private func detailLayout(for geo: GeometryProxy) -> DetailLayout {
        let width = max(geo.size.width, 1)
        #if os(tvOS)
        let hero = HeroMetrics.detail(device: DeviceProfile.current, container: geo.size, safeTop: 0, statusTop: 0, regularWidth: true)
        return DetailLayout(width: width, hero: hero, episodeStillWidth: 320)
        #else
        let landscape = geo.size.width > geo.size.height
        let safeTop = geo.safeAreaInsets.top
        // Status bar / Dynamic Island only (not the navigation bar); 0 in landscape.
        let statusTop = min(safeTop, DeviceProfile.windowSafeTop ?? safeTop)
        let device = landscape ? DeviceProfile.current : DeviceProfile.current.refined(withPortraitSafeTop: statusTop)
        let hero = HeroMetrics.detail(device: device, container: geo.size, safeTop: safeTop, statusTop: statusTop, regularWidth: isRegularWidth)
        // Narrow iPad split views get the phone-sized still; never more than ~40 % of the row.
        let stillBase: CGFloat = device.isPadLike && isRegularWidth ? 220 : device.isSmallPhone ? 120 : 140
        let still = min(stillBase, max(96, (width - 2 * Theme.gutter) * 0.42))
        return DetailLayout(width: width, hero: hero, episodeStillWidth: still)
        #endif
    }

    // MARK: Header

    private var trailerActive: Bool {
        pageVisible && heroVisible && scenePhase == .active
            && player.current == nil && player.multiview == nil && player.sourcePickerRequest == nil
            && sourceSheet == nil && downloadSheet == nil && !showTrailer
            && TrailerPolicy.allowsAutoplay
    }

    /// Stremio-style header: full-bleed artwork, a large left-aligned title logo, then one meta
    /// row (year · runtime · rating · ratings) and genre chips. Nothing in it waits on the
    /// trailer: it renders from the item straight away and only crossfades when details land.
    @ViewBuilder
    private func header(_ layout: DetailLayout) -> some View {
        let revealed = trailer.isRevealed
        ZStack(alignment: .bottomLeading) {
            RemoteImage(url: item.backdrop ?? item.poster)
                .frame(width: layout.width, height: layout.heroHeight)
                .overlay {
                    // Muted trailer over the artwork (setting: Player → Autoplay trailers). The
                    // picture starts below the status bar / Dynamic Island so nothing hides under it.
                    TrailerSurface(controller: trailer, insets: EdgeInsets(top: layout.hero.videoTop, leading: 0, bottom: 0, trailing: 0),
                                   pinsToTop: layout.hero.pinsVideoToTop)
                }
                .clipped()
                .overlay(heroGradient(layout.hero))
                .overlay(LinearGradient(colors: [.black.opacity(0.4), .clear],
                                        startPoint: .leading, endPoint: UnitPoint(x: 0.65, y: 0.5)))
                // Into the page's own light rather than to plain black.
                .fadeBottom(from: layout.hero.pinsVideoToTop ? max(0.4, min(0.85, layout.hero.videoBottomFraction - 0.1)) : 0.55)
                .background(HeroVisibilityReader(height: layout.heroHeight, isVisible: $heroVisible))
            HStack(alignment: .bottom, spacing: 18) {
                #if !os(tvOS)
                if layout.showsHeroPoster {
                    RemoteImage(url: item.poster, size: CGSize(width: 170, height: 255), placeholderText: item.title)
                        .frame(width: 170, height: 255)
                        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                        .hairline()
                        .shadow(radius: 20)
                }
                #endif
                VStack(alignment: .leading, spacing: 12) {
                    CinematicTitle(item: item, width: titleWidth(layout), height: layout.hero.title.height,
                                   fallbackSize: layout.hero.titleFont, fallbackLines: layout.hero.titleLines)
                        // A small, quick settle while the trailer plays (no slow shrink).
                        .scaleEffect(revealed ? 0.86 : 1, anchor: .bottomLeading)
                        .animation(TrailerPolicy.titleAnimation, value: revealed)
                    metaRow.metaShadow()
                    genreChips
                    if layout.hero.showsTagline, let tagline = model.details.tagline, !tagline.isEmpty {
                        Text(tagline).font(.subheadline.italic()).foregroundStyle(Theme.secondaryText)
                            .lineLimit(2)
                            .metaShadow()
                            .opacity(revealed ? 0 : 1)
                            .animation(TrailerPolicy.titleAnimation, value: revealed)
                    }
                }
                Spacer(minLength: 0)
                TrailerControlButton(controller: trailer)
            }
            .padding(.horizontal, Theme.gutter)
            .frame(width: layout.width, alignment: .leading)
        }
        .frame(width: layout.width, alignment: .bottomLeading)
    }

    /// Room for the logo: the device's title box, never wider than what's left beside the
    /// poster and the mute button.
    private func titleWidth(_ layout: DetailLayout) -> CGFloat {
        var room = layout.width - 2 * Theme.gutter
        #if os(iOS)
        room -= 36 + 18 // mute / replay button
        #endif
        if layout.showsHeroPoster { room -= 170 + 18 }
        return max(1, min(layout.hero.title.width, room))
    }

    /// Light at the top (status bar legibility), clear over the trailer picture, then fading
    /// into the page from just above where the picture ends, behind the title.
    private func heroGradient(_ hero: HeroMetrics) -> LinearGradient {
        guard hero.pinsVideoToTop else {
            return LinearGradient(colors: [.black.opacity(0.35), .clear, .black.opacity(0.35), .black.opacity(0.6)],
                                  startPoint: .top, endPoint: .bottom)
        }
        let end = max(0.3, min(0.95, hero.videoBottomFraction))
        return LinearGradient(stops: [
            .init(color: .black.opacity(0.35), location: 0),
            .init(color: .clear, location: min(0.18, end - 0.2)),
            .init(color: .clear, location: end - 0.18),
            .init(color: .black.opacity(0.5), location: min(0.97, end + 0.06)),
            .init(color: .black.opacity(0.6), location: 1),
        ], startPoint: .top, endPoint: .bottom)
    }

    /// "2010 · 2h 28m · PG-13 · IMDb 8.8": one line, dropping rating badges before it would wrap.
    private var metaRow: some View {
        let parts: [String] = [
            item.yearText,
            item.runtimeMinutes.map { $0.runtimeText },
            item.type == .series ? (model.details.seasons.isEmpty ? "Series" : seasonCountText) : nil,
        ].compactMap { $0 }
        let ratings = model.details.ratings
        return ViewThatFits(in: .horizontal) {
            metaLine(parts, ratings: ratings)
            metaLine(parts, ratings: Array(ratings.prefix(2)))
            metaLine(parts, ratings: Array(ratings.prefix(1)))
            VStack(alignment: .leading, spacing: 8) {
                metaLine(parts, ratings: [])
                if !ratings.isEmpty { metaLine([], ratings: Array(ratings.prefix(2)), showsCertification: false) }
            }
        }
    }

    private var seasonCountText: String {
        let n = model.details.seasons.filter { $0.number > 0 }.count
        return n == 1 ? "1 Season" : "\(n) Seasons"
    }

    private func metaLine(_ parts: [String], ratings: [RatingBadge], showsCertification: Bool = true) -> some View {
        HStack(spacing: 10) {
            if !parts.isEmpty {
                Text(parts.joined(separator: "  ·  ")).font(.subheadline.weight(.semibold))
            }
            if showsCertification, let cert = model.details.certification, !cert.isEmpty {
                Text(cert)
                    .font(.caption.weight(.bold))
                    .padding(.horizontal, 5).padding(.vertical, 1)
                    .overlay(RoundedRectangle(cornerRadius: 3).strokeBorder(.white.opacity(0.6), lineWidth: 1))
            }
            ForEach(ratings) { RatingBadgeView(badge: $0) }
        }
        .lineLimit(1)
        .fixedSize(horizontal: true, vertical: false)
    }

    /// Genre chips, like Stremio's genre links; shows fewer instead of wrapping.
    @ViewBuilder
    private var genreChips: some View {
        let genres = Array(item.genres.prefix(3))
        if !genres.isEmpty {
            ViewThatFits(in: .horizontal) {
                chips(genres)
                chips(Array(genres.prefix(2)))
                chips(Array(genres.prefix(1)))
            }
        }
    }

    private func chips(_ genres: [String]) -> some View {
        HStack(spacing: 6) {
            ForEach(genres, id: \.self) { genre in
                Text(genre)
                    .font(.caption.weight(.semibold))
                    .padding(.horizontal, 10).padding(.vertical, 4)
                    .background(.white.opacity(0.12), in: Capsule())
                    .overlay(Capsule().strokeBorder(.white.opacity(0.14), lineWidth: 1))
            }
        }
        .lineLimit(1)
        .fixedSize(horizontal: true, vertical: false)
    }

    // MARK: Actions

    @ViewBuilder private var actions: some View {
        #if os(iOS)
        VStack(spacing: 12) {
            Button { playPrimary() } label: {
                Label(primaryLabel, systemImage: "play.fill")
            }
            .buttonStyle(ProminentButtonStyle())
            .disabled(model.loading && item.type == .series)
            HStack(alignment: .top, spacing: 0) {
                Button { library.toggleFavorite(item) } label: {
                    ActionLabel(title: library.isFavorite(item) ? "In My List" : "My List", icon: library.isFavorite(item) ? "checkmark" : "plus")
                }
                if item.type == .series, DownloadManager.isSupported {
                    let on = AutoDownloads.shared.isOn(item)
                    Button { AutoDownloads.shared.set(item, !on) } label: {
                        ActionLabel(title: "Auto-download", icon: on ? "arrow.down.circle.fill" : "arrow.down.circle")
                            .foregroundStyle(on ? Theme.accent : .white)
                    }
                    .accessibilityAddTraits(on ? .isSelected : [])
                }
                if !model.details.trailerSources.isEmpty {
                    Button { showTrailer = true } label: { ActionLabel(title: "Trailer", icon: "film") }
                }
                if item.type == .movie {
                    Button { sourceSheet = SourceSheetContext(item: item, episode: nil, upcoming: []) } label: {
                        ActionLabel(title: "Sources", icon: "list.bullet")
                    }
                    if DownloadManager.isSupported {
                        DownloadButton(item: item, episode: nil, labelled: true) { downloadSheet = DownloadSheetContext(item: item, episode: nil) }
                    }
                    Button { library.setWatched(item, !library.isWatched(item)) } label: {
                        ActionLabel(title: library.isWatched(item) ? "Watched" : "Mark watched", icon: library.isWatched(item) ? "checkmark.circle.fill" : "checkmark.circle")
                    }
                }
                if canShare {
                    Button { showShare = true } label: { ActionLabel(title: "Lists", icon: "person.2") }
                }
            }
            .buttonStyle(CardButtonStyle())
            .frame(maxWidth: 560)
        }.padding(.horizontal, Theme.gutter)
        #else
        HStack(spacing: 12) {
            Button { playPrimary() } label: {
                Label(primaryLabel, systemImage: "play.fill")
                    .font(.headline)
                    .frame(maxWidth: actionMaxWidth)
                    .padding(.vertical, 6)
            }
            .buttonStyle(.borderedProminent)
            .tint(Theme.accent)
            .disabled(model.loading && item.type == .series)

            if item.type == .movie {
                Button { sourceSheet = SourceSheetContext(item: item, episode: nil, upcoming: []) } label: {
                    Label("Sources", systemImage: "list.bullet").font(.headline).padding(.vertical, 6)
                }
                .buttonStyle(.bordered)
            }
            #if os(iOS)
            // tvOS has no browser to open YouTube links in.
            if let key = model.details.trailerYouTubeKey, let url = URL(string: "https://www.youtube.com/watch?v=\(key)") {
                Button { openURL(url) } label: { Image(systemName: "film").font(.headline).padding(.vertical, 6) }
                    .buttonStyle(.bordered)
            }
            if item.type == .movie, DownloadManager.isSupported {
                DownloadButton(item: item, episode: nil) { downloadSheet = DownloadSheetContext(item: item, episode: nil) }
                    .buttonStyle(.bordered)
            }
            #endif
            Button { library.toggleFavorite(item) } label: {
                Label(library.isFavorite(item) ? "In My List" : "My List", systemImage: library.isFavorite(item) ? "checkmark" : "plus")
                    .font(.headline).padding(.vertical, 6)
            }
            .buttonStyle(.bordered)
            if item.type == .movie {
                Button { library.setWatched(item, !library.isWatched(item)) } label: {
                    Label(library.isWatched(item) ? "Watched" : "Mark watched", systemImage: library.isWatched(item) ? "eye.fill" : "eye")
                        .font(.headline).padding(.vertical, 6)
                }
                .buttonStyle(.bordered)
            }
            if canShare {
                Button { showShare = true } label: { Image(systemName: "person.2").font(.headline).padding(.vertical, 6) }
                    .buttonStyle(.bordered)
                    .accessibilityLabel("Shared lists and requests")
            }
        }
        .padding(.horizontal, Theme.gutter)
        #endif
    }

    private var canShare: Bool {
        ServerSync.shared.isSignedIn && !ProfileStore.shared.isKidsMode && (item.type == .movie || item.type == .series)
    }

    private var actionMaxWidth: CGFloat? {
        #if os(tvOS)
        return 360
        #else
        return .infinity
        #endif
    }

    private var primaryLabel: String {
        if item.type == .series {
            guard let ep = model.nextEpisodeToWatch() else { return "Play" }
            if let p = library.progress(for: item, episode: ep), p.fraction > 0.02 { return "Resume \(ep.code)" }
            return "Play \(ep.code)"
        }
        if let p = library.progress(for: item), p.fraction > 0.02 { return "Resume · \(p.remainingText)" }
        if model.sources?.isLoading == true && model.sources?.sources.isEmpty == true { return "Finding sources…" }
        return "Play"
    }

    private func playPrimary() {
        if item.type == .series {
            if let ep = model.nextEpisodeToWatch() { play(episode: ep) }
            return
        }
        if let best = model.sources?.sorted.first, model.sources?.sorted.count == 1 || best.isCached {
            player.play(PlaybackRequest(item: item, source: best))
        } else {
            sourceSheet = SourceSheetContext(item: item, episode: nil, upcoming: [])
        }
    }

    private func play(episode: EpisodeRef) {
        let upcoming = model.upcoming(after: episode)
        if let source = DownloadManager.shared.offlineSource(item, episode: episode) {
            player.play(PlaybackRequest(item: item, episode: episode, source: source, upcoming: upcoming))
            return
        }
        // Episodes hosted on the user's own server start instantly.
        if let eid = episode.dispatcharrEpisodeID, let url = DispatcharrStore.shared.playbackClient(for: item)?.episodeURL(eid, ext: episode.ext ?? "mp4") {
            let source = PlaybackSource(id: "xc-ep-\(eid)", kind: .direct(url, headers: [:]), title: "\(item.title) \(episode.code)",
                                        provider: DispatcharrStore.shared.playbackClient(for: item)?.server.name ?? "Server", isCached: true)
            player.play(PlaybackRequest(item: item, episode: episode, source: source, upcoming: upcoming))
        } else {
            sourceSheet = SourceSheetContext(item: item, episode: episode, upcoming: upcoming)
        }
    }

    // MARK: Overview

    private func overviewView(_ text: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(text)
                .font(.body)
                .foregroundStyle(.white.opacity(0.85))
                .lineLimit(expandedOverview ? nil : 4)
                .frame(maxWidth: 820, alignment: .leading)
            if text.count > 220 {
                Button(expandedOverview ? "Less" : "More") { withAnimation { expandedOverview.toggle() } }
                    .font(.footnote.weight(.semibold))
                    .buttonStyle(.plain)
                    .foregroundStyle(Theme.accent)
            }
        }
        .padding(.horizontal, Theme.gutter)
    }

    // MARK: Series

    @ViewBuilder
    private func seasonsAndEpisodes(_ layout: DetailLayout) -> some View {
        let seasons = model.details.seasons
        VStack(alignment: .leading, spacing: 12) {
            if seasons.count > 1 {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(seasons) { s in
                            Button { Task { await model.selectSeason(s.number) } } label: {
                                Text(s.number == 0 ? "Specials" : "Season \(s.number)")
                                    .font(.subheadline.weight(.semibold))
                                    .padding(.horizontal, 14).padding(.vertical, 8)
                                    .background(model.season == s.number ? AnyShapeStyle(Theme.accentGradient) : AnyShapeStyle(Theme.surface), in: Capsule())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.horizontal, Theme.gutter)
                    #if os(tvOS)
                    .padding(.vertical, 16)
                    #endif
                }
            } else if let s = seasons.first {
                SectionHeader(title: s.number == 0 ? "Specials" : "Season \(s.number)")
            }

            if model.loading || model.loadingEpisodes {
                ProgressView().frame(maxWidth: .infinity).padding()
            } else if model.episodes.isEmpty {
                Text("No episodes found.").foregroundStyle(Theme.secondaryText).padding(.horizontal, Theme.gutter)
            } else {
                LazyVStack(spacing: 10) {
                    ForEach(model.episodes) { ep in
                        EpisodeRow(item: item, episode: ep, onPlay: { play(episode: ep) },
                                   onDownload: { downloadSheet = DownloadSheetContext(item: item, episode: ep) },
                                   stillWidth: layout.episodeStillWidth)
                    }
                }
                .padding(.horizontal, Theme.gutter)
            }
        }
    }

    // MARK: Movie sources

    private func inlineSources(_ sources: SourcesModel) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            let hidden = SourceChoices.shared.hidden(item, nil)
            let found = SourceRules.group(sources.sorted).filter { !hidden.contains($0.source.signature) }
            SectionHeader(title: "Sources",
                          subtitle: found.isEmpty ? nil : String(format: "%lld found".localizedUI, found.count),
                          action: found.count > 5 ? { sourceSheet = SourceSheetContext(item: item, episode: nil, upcoming: []) } : nil)
            if found.isEmpty && !sources.isLoading {
                Text("No sources found. Add stream addons in Settings → Addons, or check your Dispatcharr library.")
                    .font(.footnote).foregroundStyle(Theme.secondaryText).padding(.horizontal, Theme.gutter)
            }
            VStack(spacing: 8) {
                if found.isEmpty && sources.isLoading { SourcePlaceholders(count: 3) }
                ForEach(found.prefix(5)) { g in
                    SourceRow(source: g.source, estimate: sources.estimate(g.source), best: g.id == found.first?.id, addons: g.addons) {
                        player.play(PlaybackRequest(item: item, source: g.source))
                    }
                }
            }
            .padding(.horizontal, Theme.gutter)
        }
    }

    @ViewBuilder private var whereToWatch: some View {
        if let found = model.watchProviders { WhereToWatchView(item: item, providers: found) }
    }

    // MARK: Cast / similar / info

    @ViewBuilder
    private var castRow: some View {
        if !model.details.cast.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                SectionHeader(title: "Cast")
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(alignment: .top, spacing: 14) {
                        ForEach(Array(model.details.cast.enumerated()), id: \.offset) { _, person in
                            Button {
                                CastPhotoMemory.remember(person)
                                router.push(.person(id: person.id, name: person.name))
                            } label: {
                                VStack(spacing: 6) {
                                    CastAvatar(url: person.photo, name: person.name, size: castSize)
                                        .animation(.easeInOut(duration: 0.25), value: person.photo)
                                    Text(person.name).font(.caption.weight(.semibold)).lineLimit(2).multilineTextAlignment(.center)
                                    if let role = person.role, !role.isEmpty {
                                        Text(role).font(.caption2).foregroundStyle(Theme.secondaryText).lineLimit(1)
                                    }
                                }
                                .frame(width: castSize + 14)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityHint("Shows \(person.name)'s films on your server and in your addons")
                        }
                    }
                    .padding(.horizontal, Theme.gutter)
                }
            }
        }
    }

    private var castSize: CGFloat {
        #if os(tvOS)
        return 150
        #else
        return 76
        #endif
    }

    private var similarRow: some View {
        Shelf(title: "More Like This", items: model.details.similar) { s in
            Button { router.push(.detail(s)) } label: { PosterCard(item: s) }
                .cardButtonStyle()
        }
    }

    @ViewBuilder
    private var infoSection: some View {
        let d = model.details
        let rows: [(String, String)] = [
            ("Director", d.directors.joined(separator: ", ")),
            ("Network", d.networks.joined(separator: ", ")),
            ("Status", d.status ?? ""),
            ("Source", originLabel),
        ].filter { !$0.1.isEmpty }
        if !rows.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                ForEach(rows, id: \.0) { row in
                    HStack(alignment: .top) {
                        Text(row.0).font(.footnote.weight(.semibold)).foregroundStyle(Theme.secondaryText).frame(width: 90, alignment: .leading)
                        Text(row.1).font(.footnote)
                    }
                }
            }
            .padding(.horizontal, Theme.gutter)
        }
    }

    private var originLabel: String {
        switch item.origin {
        case .dispatcharrMovie, .dispatcharrSeries, .dispatcharrChannel: return DispatcharrStore.shared.activeServer?.name ?? "Dispatcharr"
        case .stremio(let addonID, _): return AddonManager.shared.addons.first { $0.id == addonID }?.manifest.name ?? "Stremio addon"
        case .tmdb: return "TMDB"
        }
    }
}

struct RatingBadgeView: View {
    var badge: RatingBadge
    var body: some View {
        HStack(spacing: 4) {
            Text(label).font(.caption2.weight(.heavy)).padding(.horizontal, 4).padding(.vertical, 1)
                .background(color, in: RoundedRectangle(cornerRadius: 3))
                .foregroundStyle(.black)
            Text(badge.value).font(.caption.weight(.bold))
        }
    }
    private var label: String {
        switch badge.source {
        case "IMDb": return "IMDb"
        case "Rotten Tomatoes": return "RT"
        case "Metacritic": return "MC"
        default: return badge.source
        }
    }
    private var color: Color {
        switch badge.source {
        case "IMDb": return Theme.gold
        case "Rotten Tomatoes": return Color(red: 0.98, green: 0.36, blue: 0.24)
        case "Metacritic": return Color(red: 0.4, green: 0.8, blue: 0.3)
        default: return Color(red: 0.0, green: 0.82, blue: 0.75)
        }
    }
}

struct EpisodeRow: View {
    var item: MediaItem
    var episode: EpisodeRef
    var onPlay: () -> Void
    /// iOS: offers "Download Episode" in the context menu.
    var onDownload: (() -> Void)? = nil
    /// Width of the episode still; the detail page sizes it from the available width. nil = default.
    var stillWidth: CGFloat? = nil
    @Environment(LibraryStore.self) private var library

    var body: some View {
        let progress = library.progress(for: item, episode: episode)
        let watched = library.isWatched(item, episode: episode)
        Button(action: onPlay) {
            HStack(alignment: .center, spacing: 14) {
                ZStack(alignment: .bottomLeading) {
                    RemoteImage(url: episode.still ?? item.backdrop, size: CGSize(width: still, height: still * 9 / 16), placeholderSymbol: "play.rectangle")
                        .frame(width: still, height: still * 9 / 16)
                    LinearGradient(colors: [.clear, .black.opacity(0.7)], startPoint: .center, endPoint: .bottom)
                    if !watched { PlayGlyph(size: still > 200 ? 34 : 24).padding(8) }
                    if let progress { ProgressLine(fraction: progress.fraction) }
                }
                .frame(width: still, height: still * 9 / 16)
                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                .hairline(12)
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text("\(episode.episode). \(episode.title)").font(.subheadline.weight(.semibold)).lineLimit(2)
                        Spacer(minLength: 0)
                        if watched { Image(systemName: "checkmark.circle.fill").foregroundStyle(Theme.accent) }
                    }
                    HStack(spacing: 8) {
                        if let d = episode.airDate { Text(d) }
                        if let r = episode.runtimeMinutes, r > 0 { Text(r.runtimeText) }
                        if episode.dispatcharrEpisodeID != nil { Image(systemName: "server.rack") }
                    }
                    .font(.caption).foregroundStyle(Theme.secondaryText)
                    .lineLimit(1)
                    if let o = episode.overview {
                        Text(o).font(.caption).foregroundStyle(Theme.secondaryText).lineLimit(3)
                    }
                }
                // Takes exactly the room left beside the still (long titles wrap/truncate here).
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            #if os(tvOS)
            .padding(12)
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            #else
            .padding(.vertical, 4)
            #endif
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .contextMenu {
            Button { library.setWatched(item, episode: episode, !watched) } label: {
                Label(watched ? "Mark as Unwatched" : "Mark as Watched", systemImage: watched ? "eye.slash" : "eye")
            }
            if DownloadManager.isSupported, let onDownload {
                let record = DownloadManager.shared.record(for: item, episode: episode)
                if let record, record.state == .completed {
                    Button { DownloadManager.shared.play(record) } label: { Label("Play Download", systemImage: "arrow.down.circle.fill") }
                } else if record == nil || record?.state == .failed {
                    Button(action: onDownload) { Label("Download Episode", systemImage: "arrow.down.circle") }
                }
            }
        }
    }

    private var still: CGFloat { stillWidth ?? defaultStillWidth }

    private var defaultStillWidth: CGFloat {
        #if os(tvOS)
        return 320
        #else
        return UIDevice.current.userInterfaceIdiom == .pad ? 220 : 140
        #endif
    }
}
