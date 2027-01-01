import SwiftUI

private enum LiveFilter: Hashable {
    /// youtube: not channels of a server, but what the profile follows there.
    case favorites, recents, sports, all, youtube, category(String)
}

struct LiveTVView: View {
    @Environment(DispatcharrStore.self) private var store
    @Environment(LibraryStore.self) private var library
    @Environment(AppRouter.self) private var router
    @State private var filter: LiveFilter = .all
    @State private var openedBefore = false
    @State private var narrow = ChannelFilter()
    @State private var narrowing = false
    @State private var programmeChannel: XCChannel?

    var body: some View {
        Group {
            if !store.isConfigured, showsYouTube, filter == .youtube || !library.youtube.isEmpty {
                youtubeChannels
            } else if !store.isConfigured {
                EmptyStateView(icon: "dot.radiowaves.left.and.right", title: "No channels yet",
                               message: "Add your Dispatcharr server here, or a playlist on your StreamForge Sync server, to watch live channels with the full TV guide.",
                               actionTitle: "Add Server") { router.push(.settings) }
                    .overlay(alignment: .bottom) {
                        if showsYouTube { Button("YouTube channels") { filter = .youtube }.font(.headline).padding(.bottom, 32) }
                    }
            } else if case .failed(let msg) = store.liveState, store.channels.isEmpty {
                VStack {
                    #if os(tvOS)
                    sourceMenu
                    #endif
                    EmptyStateView(icon: "wifi.exclamationmark", title: "Couldn't load channels", message: msg, actionTitle: "Retry") {
                        Task { await store.refreshAll(force: true) }
                    }
                }
            } else if store.channels.isEmpty {
                LoadingView(text: "Loading channels…")
            } else {
                content
            }
        }
        .screenBackground()
        .navigationTitle("Live TV")
        .refreshable {
            await store.refreshAll(force: true)
            await GuideStore.shared.refresh(force: true)
        }
        #if os(iOS)
        .toolbar {
            ToolbarItem(placement: .topBarLeading) { sourceMenu }
            ToolbarItem(placement: .primaryAction) {
                Button { router.push(.guide) } label: { Label("Guide", systemImage: "calendar.day.timeline.left") }
            }
            ToolbarItem(placement: .primaryAction) {
                Button { openMultiview() } label: { Label("Multiview", systemImage: "rectangle.split.2x2") }
                    .disabled(store.channels.isEmpty)
            }
        }
        #endif
        .sheet(item: $programmeChannel) { ChannelProgrammeSheet(channel: $0) }
        .sheet(isPresented: $narrowing) { ChannelFilterSheet(filter: $narrow, channels: inGroup) }
        // Categories belong to one server or playlist, and so do the countries and languages in it.
        .onChange(of: store.activeServer?.id) {
            if case .category = filter { filter = .all }
            narrow.picks = [:]
        }
        .onAppear {
            // Only the first time: this also runs on coming back from the guide or the player, which
            // must not take someone from All Channels to Favorites.
            if !openedBefore, filter == .all, !library.favoriteChannelIDs.isEmpty { filter = .favorites }
            openedBefore = true
        }
    }

    /// Apple TV has no web view, and so no YouTube player. YouTube leads anywhere: not for kids profiles.
    private var showsYouTube: Bool {
        #if os(iOS)
        return !ProfileStore.shared.isKidsMode
        #else
        return false
        #endif
    }

    @ViewBuilder
    private var youtubeChannels: some View {
        #if os(iOS)
        YouTubeChannels()
        #endif
    }

    @ViewBuilder
    private var content: some View {
        #if os(tvOS)
        HStack(alignment: .top, spacing: 40) {
            ScrollView {
                VStack(alignment: .leading, spacing: 6) {
                    // tvOS shows no navigation-bar toolbar inside the tab view, so these live here.
                    HStack(spacing: 12) {
                        Button { router.push(.guide) } label: { Label("Guide", systemImage: "calendar.day.timeline.left") }
                        Button { openMultiview() } label: { Label("Multiview", systemImage: "rectangle.split.2x2") }
                    }
                    .font(.callout.weight(.semibold))
                    .padding(.bottom, 10)
                    sourceMenu
                    narrowRow
                    filterButtons(vertical: true)
                }
                .tint(nil) // tvOS 26 fills a button with its tint, and writes on it in the same color
                .padding(.vertical, 20)
            }
            .frame(width: 420)
            channelList
        }
        .padding(.horizontal, 60)
        #else
        if UIDevice.current.userInterfaceIdiom == .pad {
            HStack(spacing: 0) {
                List {
                    narrowRow.listRowBackground(Color.clear)
                    filterButtons(vertical: true)
                }
                .listStyle(.sidebar)
                .hiddenListBackground()
                .frame(width: 290)
                Divider()
                channelList
            }
            .searchable(text: $narrow.query, prompt: "Filter channels")
        } else {
            VStack(spacing: 0) {
                HStack(spacing: 8) {
                    // Beside the groups, not among them: they scroll.
                    Button { narrowing = true } label: {
                        Image(systemName: "line.3.horizontal.decrease")
                            .font(.subheadline.weight(.bold))
                            .frame(width: 44, height: 38)
                            .background(narrow.summary == nil ? AnyShapeStyle(Theme.surface) : AnyShapeStyle(Theme.accentGradient), in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Filter")
                    .accessibilityValue(narrow.summary ?? "")
                    .padding(.leading, Theme.gutter)
                    ScrollViewReader { proxy in
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 8) { filterButtons(vertical: false) }
                                .padding(.trailing, Theme.gutter)
                                .padding(.vertical, 8)
                        }
                        // The chosen group can be off screen behind Favorites, Recent and Sports.
                        .onAppear { proxy.scrollTo(filter, anchor: .center) }
                        .onChange(of: filter) { withAnimation { proxy.scrollTo(filter, anchor: .center) } }
                    }
                }
                .padding(.top, 1) // Touching the bar above, the row would stretch under it and scroll up out of sight.
                if let summary = narrow.summary {
                    HStack(spacing: 10) {
                        Text(summary).fontWeight(.semibold).lineLimit(1)
                        Text(ChannelFilter.counted(filtered.count)).foregroundStyle(Theme.secondaryText).lineLimit(1).layoutPriority(1)
                        Spacer(minLength: 0)
                        Button("Clear") { narrow.picks = [:] }.fontWeight(.semibold).frame(minHeight: 36)
                    }
                    .font(.footnote)
                    .padding(.horizontal, Theme.gutter)
                }
                channelList
            }
            .searchable(text: $narrow.query, prompt: "Filter channels")
        }
        #endif
    }

    /// Opens the filter, and says what is chosen (TV and iPad).
    private var narrowRow: some View {
        // The TV types the name in the filter itself.
        let words = narrow.query.trimmed
        let label = [narrow.summary, words.isEmpty ? nil : "“\(words)”"].compactMap { $0 }.joined(separator: " · ")
        return HStack(spacing: 10) {
            Button { narrowing = true } label: {
                Label(label.nilIfEmpty ?? "Filter".localizedUI, systemImage: "line.3.horizontal.decrease").labelStyle(.titleAndIcon).lineLimit(1)
            }
            if narrow.isActive {
                Button { narrow = ChannelFilter() } label: { Image(systemName: "xmark") }.accessibilityLabel("Clear filters")
            }
        }
        #if os(iOS)
        .buttonStyle(.bordered) // or a tap anywhere in the row presses both
        #endif
    }

    /// Which server or playlist (by its label) the channels come from. Only shown when there is a choice.
    @ViewBuilder
    private var sourceMenu: some View {
        if store.servers.count > 1, let active = store.activeServer {
            Menu {
                let all = LiveMix.shared.on
                Button { LiveMix.shared.choose(true) } label: {
                    if all { Label("All sources together", systemImage: "checkmark") } else { Text("All sources together") }
                }
                ForEach(store.servers) { server in
                    Button {
                        LiveMix.shared.choose(false)
                        if server.id != active.id { store.activate(server.id) }
                    } label: {
                        if !all, server.id == active.id { Label(server.name, systemImage: "checkmark") } else { Text(server.name) }
                    }
                }
            } label: {
                Label(LiveMix.shared.on ? "All sources" : active.name, systemImage: "antenna.radiowaves.left.and.right").labelStyle(.titleAndIcon).lineLimit(1)
            }
        }
    }

    @ViewBuilder
    private func filterButtons(vertical: Bool) -> some View {
        filterButton(.favorites, title: "Favorites", icon: "star.fill", count: library.favoriteChannelIDs.count, vertical: vertical)
        filterButton(.recents, title: "Recent", icon: "clock", count: library.recentChannelIDs.count, vertical: vertical)
        filterButton(.sports, title: "Sports", icon: "sportscourt", count: vertical ? sportsChannels.count : 0, vertical: vertical)
        filterButton(.all, title: "All Channels", icon: "square.grid.2x2", count: store.channels.count, vertical: vertical)
        if showsYouTube {
            filterButton(.youtube, title: "YouTube", icon: "play.rectangle", count: library.youtube.count, vertical: vertical)
        }
        ForEach(store.liveCategories.filter { !library.isHidden(category: "live:\($0.id)") }) { cat in
            filterButton(.category(cat.id), title: cat.name, icon: nil, count: store.channelsByCategory[cat.id]?.count ?? 0, vertical: vertical)
        }
    }

    private func filterButton(_ f: LiveFilter, title: String, icon: String?, count: Int, vertical: Bool) -> some View {
        let selected = filter == f
        return Button { filter = f } label: {
            HStack(spacing: 8) {
                if let icon { Image(systemName: icon).frame(width: 20) }
                Text(title).lineLimit(1)
                if vertical {
                    Spacer()
                    Text("\(count)").font(.caption).foregroundStyle(Theme.secondaryText)
                }
            }
            .font(.subheadline.weight(selected ? .bold : .medium))
            .padding(.horizontal, vertical ? 12 : 14)
            .padding(.vertical, 10)
            .frame(maxWidth: vertical ? .infinity : nil, alignment: .leading)
            .background {
                RoundedRectangle(cornerRadius: vertical ? 10 : 20, style: .continuous)
                    .fill(selected
                          ? (vertical ? AnyShapeStyle(Theme.surfaceHigh) : AnyShapeStyle(Theme.accentGradient))
                          : (vertical ? AnyShapeStyle(Color.clear) : AnyShapeStyle(Theme.surface)))
            }
            .clipShape(RoundedRectangle(cornerRadius: vertical ? 10 : 20, style: .continuous))
        }
        .buttonStyle(.plain)
        .id(f)
        .accessibilityAddTraits(selected ? .isSelected : [])
        #if os(iOS)
        .listRowBackground(Color.clear)
        .listRowInsets(EdgeInsets(top: 2, leading: 8, bottom: 2, trailing: 8))
        #endif
        .contextMenu {
            if case .category(let id) = f {
                Button { library.toggleHidden(category: "live:\(id)") } label: { Label("Hide Category", systemImage: "eye.slash") }
            }
        }
    }

    private var inGroup: [XCChannel] {
        switch filter {
        case .favorites: library.favoriteChannelIDs.compactMap { store.channel($0) }
        case .recents: library.recentChannelIDs.compactMap { store.channel($0) }
        case .sports: sportsChannels
        case .youtube: []
        case .all: store.channels.filter { !library.isHidden(category: "live:\($0.categoryID)") }
        case .category(let id): store.channelsByCategory[id] ?? []
        }
    }

    private var filtered: [XCChannel] { narrow.apply(inGroup) }

    /// Channels airing sport right now (bulk guide), then channels in sports groups.
    private var sportsChannels: [XCChannel] {
        let live = GuideStore.shared.liveSportsNow(channels: store.channels, limit: 200).map(\.channel)
        let liveIDs = Set(live.map(\.id))
        let sportsCats = Set(store.liveCategories.filter { SportsDetector.isSportsCategory($0.name) }.map(\.id))
        let byCategory = store.channels.filter { sportsCats.contains($0.categoryID) && !liveIDs.contains($0.id) }
        return live + byCategory
    }

    /// Up to 4 favorites, else the first channels of the current filter.
    private func openMultiview() {
        let favorites = library.favoriteChannelIDs.compactMap { store.channel($0) }
        let pick = favorites.count >= 2 ? favorites : filtered
        PlayerCoordinator.shared.openMultiview(Array(pick.prefix(4)))
    }

    private var channelList: some View {
        let list = filtered
        return Group {
            if filter == .youtube, showsYouTube {
                youtubeChannels
            } else if list.isEmpty, narrow.isActive {
                EmptyStateView(icon: "tv", title: "Nothing here", message: "No channels match.", actionTitle: "Clear filters") { narrow = ChannelFilter() }
            } else if list.isEmpty {
                EmptyStateView(icon: filter == .favorites ? "star" : (filter == .sports ? "sportscourt" : "tv"),
                               title: filter == .favorites ? "No favorites yet" : (filter == .sports ? "No sports on right now" : "Nothing here"),
                               message: filter == .favorites ? "Long-press a channel and choose Add to Favorites."
                                   : (filter == .sports ? "Sports are detected from the TV guide. Download it in Settings → Dispatcharr." : "No channels match."))
            } else {
                ScrollView {
                    LazyVStack(spacing: rowSpacing) {
                        ForEach(list) { channel in
                            ChannelRow(channel: channel, list: list) { programmeChannel = channel }
                        }
                    }
                    .padding(.horizontal, rowPadding)
                    .padding(.vertical, 10)
                }
            }
        }
    }

    private var rowSpacing: CGFloat {
        #if os(tvOS)
        return 16
        #else
        return 8
        #endif
    }
    private var rowPadding: CGFloat {
        #if os(tvOS)
        return 20
        #else
        return Theme.gutter
        #endif
    }
}

struct ChannelRow: View {
    var channel: XCChannel
    var list: [XCChannel]
    var onShowGuide: () -> Void
    @Environment(DispatcharrStore.self) private var store
    @Environment(LibraryStore.self) private var library
    @Environment(PlayerCoordinator.self) private var player
    @Environment(AppSettings.self) private var settings

    var body: some View {
        Button { player.playChannel(channel, in: list) } label: {
            // Every minute, so the bar moves and the next programme takes over by itself.
            TimelineView(.everyMinute) { _ in row(now: store.nowPlaying(channel.id), next: store.nextUp(channel.id)) }
        }
        .buttonStyle(.plain)
        .contextMenu {
            Button { library.toggleFavoriteChannel(channel.id) } label: {
                Label(library.isFavoriteChannel(channel.id) ? "Remove from Favorites" : "Add to Favorites",
                      systemImage: library.isFavoriteChannel(channel.id) ? "star.slash" : "star")
            }
            Button(action: onShowGuide) { Label("Programme Guide", systemImage: "list.bullet.rectangle") }
        }
        .task(id: channel.id) { await store.loadEPG(channel.id) }
    }

    private func row(now: XCEPGListing?, next: XCEPGListing?) -> some View {
        VStack(spacing: 0) {
            HStack(spacing: 14) {
                ChannelLogo(url: channel.icon, name: channel.name, size: logoSize)
                VStack(alignment: .leading, spacing: 3) {
                    HStack(spacing: 6) {
                        Text(label).font(.footnote.weight(.medium)).foregroundStyle(Theme.secondaryText).lineLimit(1)
                        if library.isFavoriteChannel(channel.id) {
                            Image(systemName: "star.fill").font(.caption2).foregroundStyle(Theme.gold)
                        }
                        if channel.hasArchive {
                            Image(systemName: "clock.arrow.circlepath").font(.caption2).foregroundStyle(Theme.secondaryText)
                        }
                        if now?.isSports == true { SportBadge() }
                    }
                    Text(now?.title ?? "No programme information".localizedUI)
                        .font(.callout.weight(.semibold)).lineLimit(1)
                        .foregroundStyle(now == nil ? Theme.secondaryText : .white)
                    let more = [now?.end.timeLeftText, next.map { String(format: "Next: %@".localizedUI, $0.title) }].compactMap { $0 }
                    if !more.isEmpty {
                        Text(more.joined(separator: "  ·  ")).font(.footnote).foregroundStyle(Theme.secondaryText).lineLimit(1)
                    }
                }
                Spacer(minLength: 0)
                #if os(iOS)
                Button(action: onShowGuide) {
                    Image(systemName: "list.bullet.rectangle").font(.title3).foregroundStyle(Theme.secondaryText)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Programme Guide")
                #endif
            }
            .padding(.vertical, 12)
            .padding(.leading, 14)
            .padding(.trailing, 6)
            AiringLine(fraction: now?.progress)
        }
        .background(Theme.surface)
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .hairline(16)
        .contentShape(Rectangle())
    }

    /// "101  North News"
    private var label: String {
        if settings.values.showChannelNumbers, let n = channel.number { return "\(n)  \(channel.name)" }
        return channel.name
    }

    private var logoSize: CGFloat {
        #if os(tvOS)
        return 80
        #else
        return 54
        #endif
    }
}

/// Channels of one category (used from search / routes).
struct ChannelListScreen: View {
    var categoryID: String
    var title: String
    @Environment(DispatcharrStore.self) private var store
    @State private var programmeChannel: XCChannel?

    var body: some View {
        let list = store.channelsByCategory[categoryID] ?? []
        ScrollView {
            LazyVStack(spacing: 8) {
                ForEach(list) { ch in ChannelRow(channel: ch, list: list) { programmeChannel = ch } }
            }
            .padding(Theme.gutter)
        }
        .screenBackground()
        .navigationTitle(title)
        .sheet(item: $programmeChannel) { ChannelProgrammeSheet(channel: $0) }
    }
}

/// Full schedule for one channel with catch-up and recording.
struct ChannelProgrammeSheet: View {
    var channel: XCChannel
    @Environment(DispatcharrStore.self) private var store
    @Environment(PlayerCoordinator.self) private var player
    @Environment(LibraryStore.self) private var library
    @Environment(\.dismiss) private var dismiss
    @State private var programmes: [XCEPGListing] = []
    @State private var loading = true
    @State private var message: String?

    var body: some View {
        NavigationStack {
            ScrollViewReader { proxy in
                List {
                    ForEach(programmes) { p in
                        programmeRow(p).id(p.id)
                    }
                }
                .overlay { if loading { ProgressView() } else if programmes.isEmpty { Text("No guide data").foregroundStyle(Theme.secondaryText) } }
                .onChange(of: programmes.count) {
                    if let live = programmes.first(where: \.isLive) { proxy.scrollTo(live.id, anchor: .top) }
                }
            }
            .navigationTitle(channel.name)
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } }
                ToolbarItem(placement: .primaryAction) {
                    Button { library.toggleFavoriteChannel(channel.id) } label: {
                        Image(systemName: library.isFavoriteChannel(channel.id) ? "star.fill" : "star")
                    }
                }
            }
            .alert("Recording", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
                Button("OK", role: .cancel) {}
            } message: { Text(message ?? "") }
        }
        .task {
            programmes = await store.loadEPG(channel.id, full: true)
            loading = false
        }
    }

    @ViewBuilder
    private func programmeRow(_ p: XCEPGListing) -> some View {
        let past = p.end < Date()
        HStack(alignment: .top, spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(p.start, style: .time).font(.subheadline.monospacedDigit().weight(.semibold))
                Text(p.start, format: .dateTime.weekday(.abbreviated)).font(.caption2).foregroundStyle(Theme.secondaryText)
            }
            .frame(width: 64, alignment: .leading)
            VStack(alignment: .leading, spacing: 4) {
                HStack {
                    Text(p.title).font(.headline).foregroundStyle(past && !p.hasArchive ? Theme.secondaryText : .white)
                    if p.isLive { LiveBadge() }
                    if p.isSports { SportBadge() }
                    if p.isNew { Pill(text: "NEW", color: Theme.accent.opacity(0.5)) }
                }
                if let sub = p.subtitle ?? p.episodeNumber {
                    Text([p.episodeNumber, p.subtitle].compactMap { $0 }.joined(separator: " · ").nilIfEmpty ?? sub)
                        .font(.caption.weight(.semibold)).foregroundStyle(Theme.secondaryText)
                }
                if !p.description.isEmpty {
                    Text(p.description).font(.caption).foregroundStyle(Theme.secondaryText).lineLimit(3)
                }
                if p.isLive { ProgressLine(fraction: p.progress).frame(maxWidth: 200) }
                HStack(spacing: 10) {
                    if p.isLive {
                        Button { dismiss(); player.playChannel(channel, in: []) } label: { Label("Watch", systemImage: "play.fill") }
                    }
                    if past && (p.hasArchive || channel.hasArchive) {
                        Button { dismiss(); player.playCatchup(channel, programme: p) } label: { Label("Catch-up", systemImage: "gobackward") }
                    }
                    if p.start > Date() {
                        let on = ReminderCenter.shared.has(channelID: channel.id, programme: p)
                        Button { ReminderCenter.shared.toggle(channel: channel, programme: p) } label: {
                            Label(on ? "Reminder Set" : "Remind Me", systemImage: on ? "bell.fill" : "bell")
                        }
                    }
                    if !past, store.canRecord {
                        Button { record(p) } label: { Label("Record", systemImage: "record.circle") }
                            .tint(Theme.live)
                    }
                    if !past, store.canRecordSeries {
                        Button { recordSeries(p) } label: { Label("Record Series", systemImage: "record.circle.fill") }
                    }
                }
                .buttonStyle(.bordered)
                .font(.caption.weight(.semibold))
            }
        }
        .padding(.vertical, 4)
    }

    private func recordSeries(_ p: XCEPGListing) {
        Task {
            do { message = try await store.recordSeries(channel: channel, programme: p) } catch { message = error.localizedDescription }
        }
    }

    private func record(_ p: XCEPGListing) {
        Task {
            do {
                try await store.scheduleRecording(channel: channel, programme: p)
                message = "“\(p.title)” is scheduled to record on your server."
            } catch {
                message = error.localizedDescription
            }
        }
    }
}
