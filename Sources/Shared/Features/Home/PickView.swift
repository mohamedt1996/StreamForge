import SwiftUI

/// Kept outside the page, so coming back from a title shows the same suggestion.
@MainActor
@Observable
final class PickModel {
    static let shared = PickModel()

    var wish = PickWish()
    private(set) var pick: Pick?
    private(set) var isBusy = false
    private var profile: UUID?
    private var shown = Set<String>()
    private var running: Task<Void, Never>?

    func open() {
        let active = ProfileStore.shared.activeProfileID
        if profile != active { profile = active; pick = nil; shown = [] }
        if pick == nil { next() }
    }

    func change(_ wish: PickWish) {
        guard wish != self.wish else { return }
        self.wish = wish
        next()
    }

    func next() {
        running?.cancel()
        isBusy = true
        running = Task {
            var found = await find()
            if found == nil, !Task.isCancelled {
                // Everything that fits was shown once: start over.
                shown = []
                found = await find()
            }
            guard !Task.isCancelled else { return }
            pick = found
            isBusy = false
        }
    }

    private func find() async -> Pick? {
        let wish = wish
        let library = LibraryStore.shared
        let seen = library.progress.values.filter { $0.position > 0 }.sorted { $0.updatedAt > $1.updatedAt }.map(\.item)
        let pool = await pool(wish)
        let taste = Suggester.taste(seen + library.favorites)
        let done = seen.reduce(into: Set<String>()) { $0.formUnion(Suggester.keys($1)) }
        // Lengths are often unknown until the details are loaded, so a few titles may have to be looked at.
        for _ in 0..<6 {
            guard !Task.isCancelled, let found = Suggester.choose(pool, wish: wish, taste: taste, skip: done.union(shown)) else { return nil }
            shown.formUnion(Suggester.keys(found.item))
            // A finished film keeps only its mark, not its details.
            if library.isWatched(found.item) { continue }
            let details = await MetadataService.shared.details(for: found.item)
            var item = details.item
            if item.type == .series {
                let lengths = details.episodesBySeason.values.joined().compactMap(\.runtimeMinutes).filter { $0 > 0 }.sorted()
                if !lengths.isEmpty { item.runtimeMinutes = lengths[lengths.count / 2] }
            }
            if Suggester.fits(minutes: item.runtimeMinutes, wish.time) { return Pick(item: item, reason: found.reason) }
        }
        return nil
    }

    private func pool(_ wish: PickWish) async -> [PickFrom: [MediaItem]] {
        let tmdb = MetadataService.shared.tmdb
        var popular: [MediaItem] = []
        if tmdb.isConfigured {
            let page = Int.random(in: 1...5)
            await withTaskGroup(of: [MediaItem].self) { group in
                for type in wish.kind.types {
                    group.addTask {
                        let ids = wish.mood.genreIDs(type), limit = wish.time.minutes
                        if let list = try? await tmdb.discover(type, genres: ids, maxMinutes: limit, page: page), !list.isEmpty { return list }
                        // A narrow wish may not have that many pages.
                        return (try? await tmdb.discover(type, genres: ids, maxMinutes: limit, page: 1)) ?? []
                    }
                }
                for await list in group { popular += list }
            }
        }
        if popular.isEmpty {
            let manager = AddonManager.shared
            let targets = manager.catalogs.filter { ["movie", "series"].contains($0.catalog.type) }.prefix(4)
            await withTaskGroup(of: [MediaItem].self) { group in
                for t in targets {
                    group.addTask { ((try? await manager.catalog(t.addon, t.catalog)) ?? []).prefix(60).map { $0.mediaItem(addonID: t.addon.id) } }
                }
                for await list in group { popular += list }
            }
        }
        let store = DispatcharrStore.shared
        return [
            .list: KidsFilter.filter(LibraryStore.shared.favorites + TraktService.shared.watchlist),
            .server: KidsFilter.filter(store.topMovieItems + store.topSeriesItems + store.recentMovieItems + store.recentSeriesItems),
            .popular: KidsFilter.filter(popular),
        ]
    }
}

/// "Pick something for me": one suggestion at a time, by mood and by how much time there is.
struct PickView: View {
    @Environment(AppRouter.self) private var router
    @State private var model = PickModel.shared
    #if os(iOS)
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    private var wide: Bool { horizontalSizeClass == .regular }
    #else
    private let wide = true
    #endif

    private var art: URL? { model.pick?.item.backdrop ?? model.pick?.item.poster }

    var body: some View {
        GeometryReader { geo in
            Group {
                if wide {
                    VStack(alignment: .leading, spacing: 0) {
                        wishes
                        Spacer(minLength: 24)
                        suggestion(width: geo.size.width * 0.55).padding(.horizontal, Theme.gutter)
                    }
                    .padding(.vertical, 24)
                } else {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 26) {
                            suggestion(width: geo.size.width - Theme.gutter * 2)
                                .padding(.horizontal, Theme.gutter)
                                .padding(.top, 150)
                            wishes
                        }
                        .padding(.bottom, 30)
                    }
                }
            }
            .frame(width: geo.size.width, height: geo.size.height, alignment: .topLeading)
        }
        .background(alignment: .topTrailing) { artwork }
        .ambientBackground(art)
        .navigationTitle(wide ? "Pick something for me".localizedUI : "")
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(.hidden, for: .navigationBar)
        #endif
        .task { model.open() }
    }

    private var artwork: some View {
        GeometryReader { geo in
            if let art {
                RemoteImage(url: art, contentMode: .fill)
                    .frame(width: wide ? geo.size.width * 0.72 : geo.size.width, height: wide ? geo.size.height * 0.86 : 420)
                    .clipped()
                    // The choices stand on the upper part of a wide picture, the text on the lower part of a phone's.
                    .overlay(LinearGradient(colors: wide ? [.black.opacity(0.72), .black.opacity(0.5), .clear] : [.clear, .black.opacity(0.45)], startPoint: .top, endPoint: .bottom))
                    .fadeBottom(from: wide ? 0.45 : 0.35)
                    .mask(LinearGradient(stops: [.init(color: wide ? .clear : .black, location: 0), .init(color: .black, location: 0.6)], startPoint: .leading, endPoint: .trailing))
                    .frame(maxWidth: .infinity, alignment: .trailing)
                    .id(art)
                    .transition(.opacity)
            }
        }
        .animation(.easeInOut(duration: 0.35), value: art)
        .ignoresSafeArea()
        .accessibilityHidden(true)
    }

    private var wishes: some View {
        VStack(alignment: .leading, spacing: wide ? 14 : 10) {
            row(PickKind.allCases, model.wish.kind, title: \.rawValue) { model.change(PickWish(kind: $0, mood: model.wish.mood, time: model.wish.time)) }
            row(PickMood.allCases, model.wish.mood, title: \.rawValue) { model.change(PickWish(kind: model.wish.kind, mood: $0, time: model.wish.time)) }
            row(PickTime.allCases, model.wish.time, title: \.rawValue) { model.change(PickWish(kind: model.wish.kind, mood: model.wish.mood, time: $0)) }
        }
    }

    private func row<T: Hashable>(_ options: [T], _ chosen: T, title: KeyPath<T, String>, onPick: @escaping (T) -> Void) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: Theme.gutter > 40 ? 24 : 8) {
                ForEach(options, id: \.self) { option in
                    Button { onPick(option) } label: {
                        Text(option[keyPath: title].localizedUI)
                            .font(.subheadline.weight(.semibold))
                            .lineLimit(1)
                            .padding(.horizontal, 14).padding(.vertical, 10)
                            .background(option == chosen ? AnyShapeStyle(Theme.accentGradient) : AnyShapeStyle(Theme.surface), in: Capsule())
                            .foregroundStyle(.white)
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(option == chosen ? .isSelected : [])
                }
            }
            .padding(.horizontal, Theme.gutter)
            #if os(tvOS)
            .padding(.vertical, 12)
            #endif
        }
    }

    @ViewBuilder
    private func suggestion(width: CGFloat) -> some View {
        if let pick = model.pick {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 8) {
                    Image(systemName: "sparkles").foregroundStyle(Theme.accent)
                    Text(pick.reason).lineLimit(1)
                }
                .font(.footnote.weight(.semibold))
                if pick.item.logo != nil {
                    CinematicTitle(item: pick.item, width: min(width, wide ? 420 : 300), height: wide ? 120 : 84)
                } else {
                    Text(pick.item.title).font(.display(wide ? 44 : 32, relativeTo: .largeTitle)).lineLimit(3).minimumScaleFactor(0.7)
                }
                Text(meta(pick.item)).font(.subheadline).foregroundStyle(Theme.secondaryText).lineLimit(2)
                if let overview = pick.item.overview, !overview.isEmpty {
                    Text(overview).font(.subheadline).foregroundStyle(.white.opacity(0.86)).lineLimit(3)
                }
                buttons(pick.item).padding(.top, 8)
            }
            .frame(maxWidth: width, alignment: .leading)
        } else if model.isBusy {
            HStack(spacing: 14) {
                ProgressView().tint(.white)
                Text("Looking for something good…").foregroundStyle(Theme.secondaryText)
            }
            .frame(maxWidth: width, minHeight: 120, alignment: .leading)
        } else {
            VStack(alignment: .leading, spacing: 8) {
                Text("Nothing fits that").font(.title2.weight(.bold))
                Text("Try another mood or length.").foregroundStyle(Theme.secondaryText)
                Button("Try again") { model.next() }.buttonStyle(.bordered).padding(.top, 8)
            }
            .frame(maxWidth: width, alignment: .leading)
        }
    }

    @ViewBuilder
    private func buttons(_ item: MediaItem) -> some View {
        #if os(tvOS)
        HStack(spacing: 24) {
            Button { router.push(.detail(item)) } label: { Label("Watch this", systemImage: "play.fill") }
                .buttonStyle(.borderedProminent).tint(Theme.accent)
            Button { model.next() } label: { Label("Another one", systemImage: "arrow.clockwise") }
                .buttonStyle(.bordered)
        }
        #else
        HStack(spacing: 10) {
            Button { router.push(.detail(item)) } label: { Label("Watch this", systemImage: "play.fill") }
                .buttonStyle(ProminentButtonStyle())
            Button { model.next() } label: { Label("Another one", systemImage: "arrow.clockwise") }
                .buttonStyle(GlassButtonStyle())
                .disabled(model.isBusy)
        }
        .frame(maxWidth: 460)
        #endif
    }

    private func meta(_ item: MediaItem) -> String {
        var parts = [(item.type == .series ? "Series" : "Movie").localizedUI]
        if let year = item.yearText { parts.append(year) }
        if let rating = item.rating, rating > 0 { parts.append(String(format: "★ %.1f", rating)) }
        if let minutes = item.runtimeMinutes, minutes > 0 { parts.append(minutes >= 60 ? "\(minutes / 60)h \(minutes % 60)m" : "\(minutes)m") }
        if !item.genres.isEmpty { parts.append(item.genres.prefix(3).map(\.localizedUI).joined(separator: ", ")) }
        return parts.joined(separator: "  ·  ")
    }
}

/// The ways in from Home.
struct HomeDoors: View {
    var onPick: () -> Void
    var onCalendar: () -> Void

    var body: some View {
        HStack(spacing: Theme.gutter > 40 ? 32 : 10) {
            door("Pick for me", "sparkles", onPick)
            door("Release calendar", "calendar", onCalendar)
        }
        #if os(tvOS)
        .frame(maxWidth: 1000)
        #else
        .frame(maxWidth: 620)
        #endif
        .padding(.horizontal, Theme.gutter)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func door(_ title: String, _ icon: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 10) {
                Image(systemName: icon)
                    .font(.subheadline.weight(.semibold))
                    .frame(width: size, height: size)
                    .background(Theme.accentGradient, in: Circle())
                Text(title.localizedUI).font(.subheadline.weight(.semibold)).lineLimit(2).multilineTextAlignment(.leading)
                Spacer(minLength: 0)
            }
            .foregroundStyle(.white)
            .padding(12)
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.cardRadius, style: .continuous))
            .hairline()
        }
        .cardButtonStyle()
    }

    #if os(tvOS)
    private let size: CGFloat = 60
    #else
    private let size: CGFloat = 38
    #endif
}
