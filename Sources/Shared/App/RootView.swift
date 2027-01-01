import SwiftUI

struct RootView: View {
    @Environment(AppRouter.self) private var router
    @Environment(PlayerCoordinator.self) private var coordinator
    @Environment(AddonManager.self) private var addons
    @Environment(DispatcharrStore.self) private var dispatcharr
    @State private var installing = false

    private var profiles: ProfileStore { .shared }
    private var reminders: ReminderCenter { .shared }

    var body: some View {
        @Bindable var router = router

        TabView(selection: $router.tab) {
            ForEach(AppTab.visible, id: \.self) { tab in
                NavigationStack(path: router.path(tab)) {
                    tabRoot(tab)
                        .followedByTV(tab)
                        .navigationDestination(for: Route.self) { RouteView(route: $0).followedByTV(tab, $0) }
                }
                #if os(iOS)
                .safeAreaInset(edge: .bottom, spacing: 0) { RemoteBar() }
                #endif
                .tabItem { Label(tab.title.localizedUI, systemImage: tab.icon) }
                .tag(tab)
            }
        }
        .playerPresentation()
        .phoneRemote()
        .overlay(alignment: .top) {
            if let alert = reminders.activeAlert {
                ReminderBanner(reminder: alert)
                    .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        .animation(.spring(duration: 0.35), value: reminders.activeAlert)
        .overlay {
            if profiles.needsSelection {
                ProfilePickerView()
                    .transition(.opacity)
            }
        }
        .animation(.easeInOut(duration: 0.25), value: profiles.needsSelection)
        .alert("StreamForge", isPresented: Binding(get: { router.alert != nil }, set: { if !$0 { router.alert = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text(router.alert ?? "")
        }
        .confirmationDialog("Install addon?", isPresented: Binding(get: { router.pendingAddonInstall != nil },
                                                                  set: { if !$0 { router.pendingAddonInstall = nil } }),
                            titleVisibility: .visible) {
            Button("Install") {
                guard let url = router.pendingAddonInstall else { return }
                Task {
                    do {
                        let a = try await addons.install(from: url)
                        router.alert = "Installed “\(a.manifest.name)”."
                    } catch {
                        router.alert = error.localizedDescription
                    }
                }
            }
        } message: {
            Text(router.pendingAddonInstall ?? "")
        }
        .modifier(UpdateAlert())
        .modifier(TailscaleAlert())
        #if os(iOS)
        .background { TabShortcuts() }
        #endif
        .task {
            // Keeps the Activity badge current without waking the embedded engine.
            while !Task.isCancelled {
                await TorrentEngine.shared.refreshListIfRunning()
                try? await Task.sleep(nanoseconds: 15_000_000_000)
                // Cheap unless the bulk guide is older than its refresh interval (6 h). Runs after the
                // first sleep so it never races the launch-time cache load.
                if !Task.isCancelled { await GuideStore.shared.refreshIfStale() }
            }
        }
    }

    @ViewBuilder
    private func tabRoot(_ tab: AppTab) -> some View {
        switch tab {
        case .home: HomeView()
        case .live: LiveTVView()
        case .movies: VODBrowserView(kind: .movie, categoryID: nil, title: "Movies")
        case .series: VODBrowserView(kind: .series, categoryID: nil, title: "Series")
        case .search: SearchView()
        case .activity: ActivityView()
        case .library: LibraryView()
        case .settings: SettingsGate { SettingsView() }
        }
    }
}

#if os(iOS)
/// iPad keyboards: Command with 1 to 5 opens a tab, Command-F the search. Holding Command lists them.
private struct TabShortcuts: View {
    @Environment(AppRouter.self) private var router

    var body: some View {
        ZStack {
            ForEach(Array(AppTab.visible.enumerated()), id: \.element) { index, tab in
                Button(tab.title.localizedUI) { router.tab = tab }
                    .keyboardShortcut(KeyEquivalent(Character("\(index + 1)")), modifiers: .command)
            }
            Button("Find") { router.tab = .search }
                .keyboardShortcut("f", modifiers: .command)
        }
        .opacity(0)
        .accessibilityHidden(true)
    }
}
#endif

struct RouteView: View {
    var route: Route

    var body: some View {
        switch route {
        case .detail(let item): MediaDetailView(item: item)
        case .movies(let cat, let title): VODBrowserView(kind: .movie, categoryID: cat, title: title)
        case .series(let cat, let title): VODBrowserView(kind: .series, categoryID: cat, title: title)
        case .channels(let cat, let title): ChannelListScreen(categoryID: cat, title: title)
        // The time axis runs left to right in every language.
        case .guide: GuideView().environment(\.layoutDirection, .leftToRight)
        case .addonCatalog(let addonID, let type, let catalogID, let title):
            AddonCatalogView(addonID: addonID, type: type, catalogID: catalogID, title: title)
        case .tmdbList(let path, let type, let title): TMDBListView(path: path, type: type, title: title)
        case .library: LibraryView()
        case .settings: SettingsGate { SettingsView() }
        case .torrents: ActivityView()
        case .recordings: RecordingsView()
        case .watchTogether: WatchPartyView()
        case .mediaServer(let id): MediaServerView(accountID: id)
        case .person(let id, let name): PersonView(personID: id, name: name)
        case .collection(let id, let name): CollectionView(collectionID: id, name: name)
        case .upNext: UpNextListView()
        case .pick: PickView()
        case .calendar: CalendarView()
        case .youtube(let follow):
            #if os(iOS)
            YouTubeView(follow: follow)
            #else
            EmptyView()
            #endif
        }
    }
}

/// In-app reminder banner (tvOS, or iOS with notifications off).
struct ReminderBanner: View {
    var reminder: ProgrammeReminder
    private var center: ReminderCenter { .shared }

    var body: some View {
        HStack(spacing: 16) {
            Image(systemName: "bell.badge.fill").font(.title2).foregroundStyle(Theme.gold)
            VStack(alignment: .leading, spacing: 2) {
                Text(reminder.title).font(.headline).lineLimit(1)
                Text("Starting on \(reminder.channelName)").font(.subheadline).foregroundStyle(Theme.secondaryText).lineLimit(1)
            }
            Spacer(minLength: 12)
            Button { center.watch(reminder) } label: { Label("Watch", systemImage: "play.fill") }
                .buttonStyle(.borderedProminent)
                .tint(Theme.accent)
            Button { center.activeAlert = nil } label: { Image(systemName: "xmark") }
                .buttonStyle(.bordered)
        }
        .padding(16)
        .frame(maxWidth: 900)
        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
        .padding(.horizontal, Theme.gutter)
        .padding(.top, 12)
        .task(id: reminder.id) {
            try? await Task.sleep(nanoseconds: 45_000_000_000)
            if center.activeAlert?.id == reminder.id { center.activeAlert = nil }
        }
    }
}
