import SwiftUI

struct SettingsView: View {
    @Environment(DispatcharrStore.self) private var store
    @Environment(AddonManager.self) private var addons
    @Environment(TorrentEngine.self) private var torrents
    @Environment(TraktService.self) private var trakt
    @Environment(AppSettings.self) private var settings

    var body: some View {
        List {
            Section("Sources") {
                NavigationLink { DispatcharrSettingsView() } label: {
                    row("Dispatcharr", icon: "server.rack", tint: Color(red: 0.88, green: 0.28, blue: 0.30), value: store.activeServer?.name ?? "Not connected")
                }
                NavigationLink { MediaServersSettingsView() } label: {
                    row("Jellyfin and Plex", icon: "play.square.stack", tint: Color(red: 0.55, green: 0.33, blue: 0.75), value: MediaServers.shared.accounts.isEmpty ? "Off" : "\(MediaServers.shared.accounts.count)")
                }
                NavigationLink { AddonsSettingsView() } label: {
                    row("Stremio Addons", icon: "puzzlepiece.extension", tint: Color(red: 0.55, green: 0.36, blue: 0.96), value: "\(addons.enabled.count) enabled")
                }
                NavigationLink { TorrentSettingsView() } label: {
                    row("Torrent Streaming", icon: "arrow.down.circle", tint: Color(red: 0.86, green: 0.54, blue: 0.12), value: torrents.mode.label)
                }
            }
            Section("Network") {
                NavigationLink { ControlDSettingsView() } label: { row("Control D DNS", icon: "network", tint: Color(red: 0.12, green: 0.62, blue: 0.71), value: nil) }
            }
            Section("Metadata") {
                NavigationLink { MetadataSettingsView() } label: {
                    row("Metadata Sources", icon: "photo.on.rectangle.angled", tint: Color(red: 0.12, green: 0.62, blue: 0.45),
                        value: settings.values.metadataPriority.map(\.label).joined(separator: " → "))
                }
                NavigationLink { StreamingCountrySettingsView() } label: {
                    row("Where to watch", icon: "play.tv", tint: Color(red: 0.18, green: 0.49, blue: 0.96), value: WatchCountry.name(settings.values.streamingCountry))
                }
                NavigationLink { TraktSettingsView() } label: {
                    row("Trakt", icon: "checkmark.seal", tint: Color(red: 0.80, green: 0.22, blue: 0.26), value: trakt.username ?? (trakt.isSignedIn ? "Signed in" : "Off"))
                }
                NavigationLink { ImportListsView() } label: {
                    row("Import lists", icon: "text.badge.plus", tint: Color(red: 0.88, green: 0.48, blue: 0.25), value: nil)
                }
            }
            Section("Playback") {
                NavigationLink { PlayerSettingsView() } label: { row("Player", icon: "play.rectangle", tint: Color(red: 0.18, green: 0.49, blue: 0.96), value: "mpv") }
                NavigationLink { PlayerAdvancedSettingsView() } label: {
                    row("Player Appearance & Audio", icon: "slider.horizontal.3", tint: Color(red: 0.36, green: 0.40, blue: 0.85), value: nil)
                }
                NavigationLink { LiveSettingsView() } label: { row("Live TV & Library", icon: "dot.radiowaves.left.and.right", tint: Color(red: 0.83, green: 0.27, blue: 0.56), value: nil) }
            }
            #if os(iOS)
            Section("Downloads") {
                NavigationLink { AutoDownloadsView() } label: {
                    row("Automatic episode downloads", icon: "arrow.down.circle", tint: Color(red: 0.12, green: 0.62, blue: 0.45), value: String(AutoDownloads.shared.series.count))
                }
            }
            #endif
            #if os(tvOS)
            Section("Appearance") {
                Picker("Text size", selection: Binding(get: { TVTextSize.shared.value }, set: { TVTextSize.shared.value = $0 })) {
                    ForEach(TVTextSize.choices, id: \.scale) { Text($0.name.localizedUI).tag($0.scale) }
                }
            }
            #endif
            Section("Sync Server") {
                NavigationLink { ServerSyncView() } label: {
                    row("StreamForge Server", icon: "arrow.triangle.2.circlepath.circle", tint: Color(red: 0.12, green: 0.62, blue: 0.71),
                        value: ServerSync.shared.isSignedIn ? (ServerSync.shared.username ?? "Signed in") : "Off")
                }
                if ServerSync.shared.isAdmin {
                    NavigationLink { ServerDashboardView() } label: {
                        row("Dashboard", icon: "gauge.with.dots.needle.bottom.50percent", tint: Color(red: 0.55, green: 0.36, blue: 0.96), value: nil)
                    }
                }
            }
            Section("Household") {
                NavigationLink { ProfilesSettingsView() } label: {
                    row("Profiles", icon: "person.2", tint: Color(red: 0.83, green: 0.27, blue: 0.56), value: ProfileStore.shared.activeProfile.name)
                }
                NavigationLink { RemoteSettingsView() } label: {
                    row("Phone as TV remote", icon: "appletvremote.gen4", tint: Color(red: 0.31, green: 0.42, blue: 0.93), value: nil)
                }
                NavigationLink { SyncSettingsView() } label: {
                    row("Sync & Backup", icon: "arrow.triangle.2.circlepath", tint: Color(red: 0.42, green: 0.44, blue: 0.50), value: nil)
                }
                if ProfileStore.shared.isKidsMode && ProfileStore.shared.settingsUnlocked {
                    Button { ProfileStore.shared.lockSettings() } label: { Label("Lock Settings", systemImage: "lock") }
                }
            }
            Section {
                NavigationLink { SelfCheckView() } label: {
                    row("Is everything working?", icon: "stethoscope", tint: Color(red: 0.18, green: 0.64, blue: 0.42), value: nil)
                }
            }
            Section {
                LabeledContent("Version", value: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "1.0")
                UpdateRow()
                Toggle("Tell me about new versions", isOn: Binding(get: { UpdateChecker.shared.enabled }, set: { UpdateChecker.shared.enabled = $0 }))
                LabeledContent("Player engine", value: "libmpv (MPVKit) · FFmpeg")
                LabeledContent("Torrent engine", value: TorrentEngine.embeddedAvailable ? "TorrServer (embedded + remote)" : "TorrServer (remote)")
            } header: {
                Text("About")
            } footer: {
                Text("StreamForge plays content from servers and addons you configure. It doesn't host or provide any content.")
            }
        }
        .hiddenListBackground()
        .screenBackground()
        .navigationTitle("Settings")
    }

    private func row(_ title: String, icon: String, tint: Color, value: String?) -> some View {
        HStack(spacing: 14) {
            Image(systemName: icon)
                .font(.system(size: tile * 0.46, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: tile, height: tile)
                .background(tint.gradient, in: RoundedRectangle(cornerRadius: tile * 0.28, style: .continuous))
                .accessibilityHidden(true)
            Text(title.localizedUI)
            Spacer(minLength: 8)
            if let value { Text(value).foregroundStyle(Theme.secondaryText).lineLimit(1) }
        }
        .padding(.vertical, 3)
    }

    private var tile: CGFloat {
        #if os(tvOS)
        return 52
        #else
        return 34
        #endif
    }
}

// MARK: - Dispatcharr

struct DispatcharrSettingsView: View {
    @Environment(DispatcharrStore.self) private var store
    @State private var editing: DispatcharrServer?
    @State private var adding = false
    @State private var managedRemoval: ManagedRemoval?

    var body: some View {
        List {
            Section {
                ForEach(store.servers) { server in
                    Button { store.activate(server.id) } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(server.name).font(.headline)
                                Text("\(server.username.isEmpty ? "API key" : server.username) @ \(server.baseURL) · \(server.authMode.shortLabel)")
                                    .font(.caption).foregroundStyle(Theme.secondaryText)
                            }
                            Spacer()
                            if server.id == store.activeServer?.id { Image(systemName: "checkmark.circle.fill").foregroundStyle(Theme.accent) }
                        }
                    }
                    .contextMenu {
                        Button { editing = server } label: { Label("Edit", systemImage: "pencil") }
                        Button(role: .destructive) { remove(server) } label: { Label("Remove", systemImage: "trash") }
                    }
                    #if os(iOS)
                    .swipeActions {
                        Button(role: .destructive) { remove(server) } label: { Label("Remove", systemImage: "trash") }
                        Button { editing = server } label: { Label("Edit", systemImage: "pencil") }
                    }
                    #endif
                }
                Button { adding = true } label: { Label("Add Server", systemImage: "plus.circle.fill") }
            } footer: {
                Text("Sign in with your Dispatcharr account (or an API key). When your user has an XC password, live TV, the guide, catch-up, movies and series come through Dispatcharr's Xtream Codes API; without one, StreamForge streams through Dispatcharr's own API instead (no catch-up). Recordings and channel profiles always use the REST API.")
            }
            if let note = store.streamingModeNote {
                Section {
                    Label(note, systemImage: "info.circle").font(.footnote).foregroundStyle(Theme.secondaryText)
                }
            }
            if let warning = store.credentialWarning {
                Section {
                    Label(warning, systemImage: "exclamationmark.triangle.fill").foregroundStyle(Theme.gold).font(.footnote)
                }
            }
            if store.isConfigured {
                GuideSettingsSection()
                if !store.channelProfiles.isEmpty {
                    Section {
                        Picker("Channel profile", selection: Binding(get: { store.activeServer?.channelProfileID ?? -1 },
                                                                     set: { store.setChannelProfile($0 < 0 ? nil : $0) })) {
                            Text("All channels").tag(-1)
                            ForEach(store.channelProfiles) { p in Text(p.name).tag(p.id) }
                        }
                    } header: {
                        Text("Channel profile")
                    } footer: {
                        Text(store.channelProfileNote ?? "Show only the channels in one of your Dispatcharr channel profiles.")
                    }
                }
                Section("Library") {
                    LabeledContent("Channels", value: "\(store.channels.count)")
                    LabeledContent("Movies", value: "\(store.movies.count)")
                    LabeledContent("Series", value: "\(store.series.count)")
                    if let d = store.lastRefresh { LabeledContent("Updated", value: d.formatted(date: .omitted, time: .shortened)) }
                    Button {
                        Task {
                            await store.refreshAll(force: true)
                            await store.loadChannelProfiles()
                        }
                    } label: { Label("Refresh Now", systemImage: "arrow.clockwise") }
                }
            }
        }
        .hiddenListBackground()
        .screenBackground()
        .navigationTitle("Dispatcharr")
        .sheet(isPresented: $adding) { DispatcharrServerForm(server: nil) }
        .sheet(item: $editing) { DispatcharrServerForm(server: $0) }
        .managedRemovalAlert($managedRemoval)
    }

    /// Servers the sync-server admin set up ask first ("Set up by your server").
    private func remove(_ server: DispatcharrServer) {
        let store = store
        if let r = ServerSync.shared.managedRemoval("servers", server.id.uuidString.lowercased(), name: server.name,
                                                    perform: { store.remove(server) }) {
            managedRemoval = r
        } else {
            store.remove(server)
        }
    }
}

struct DispatcharrServerForm: View {
    var server: DispatcharrServer?
    @Environment(DispatcharrStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var mode: DispatcharrAuthMode = .account
    @State private var name = ""
    @State private var url = ""
    @State private var username = ""
    @State private var password = ""
    @State private var apiKey = ""
    @State private var xcPassword = ""
    @State private var webPassword = ""
    @State private var testing = false
    @State private var result: String?
    @State private var ok = false
    @State private var verified = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("Sign in with", selection: $mode) {
                        ForEach(DispatcharrAuthMode.allCases) { Text($0.label).tag($0) }
                    }
                } footer: {
                    Text(modeFooter)
                }
                Section("Server") {
                    TextField("Name (optional)", text: $name)
                    TextField("Address", text: $url, prompt: Text(verbatim: "Address, e.g. http://192.168.1.10:9191".localizedUI))
                        #if os(iOS)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        #endif
                }
                credentialsSection
                if mode == .xc {
                    Section {
                        SecureField("XC password", text: $xcPassword)
                    } header: {
                        Text("Streaming (required)")
                    } footer: {
                        Text("The XC password is set per user in Dispatcharr (Users → edit → XC Password). It is not your web login password. If your user has no XC password, sign in with your account or an API key instead.")
                    }
                }
                if mode == .xc {
                    Section {
                        SecureField("Web password (optional)", text: $webPassword)
                    } header: { Text("DVR (optional)") } footer: {
                        Text("Your Dispatcharr login password unlocks recordings and channel profiles.")
                    }
                }
                Section {
                    Button { Task { await test() } } label: {
                        HStack {
                            Text(mode == .xc ? "Test Connection" : "Sign In")
                            Spacer()
                            if testing { ProgressView() }
                        }
                    }
                    .disabled(!canTest || testing)
                    if let result {
                        Label(result, systemImage: ok ? "checkmark.circle.fill" : "xmark.octagon.fill")
                            .foregroundStyle(ok ? .green : Theme.live)
                            .font(.footnote)
                    }
                }
            }
            .navigationTitle(server == nil ? "Add Dispatcharr" : "Edit Server")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { Task { await saveTapped() } }.disabled(!canSave || testing)
                }
            }
            .onChange(of: mode) { result = nil; verified = false }
        }
        .onAppear {
            if let server {
                mode = server.authMode
                name = server.name; url = server.baseURL; username = server.username
                xcPassword = server.xcPassword
                webPassword = server.webPassword
                password = server.authMode == .account ? server.webPassword : ""
                apiKey = server.apiKey
                verified = true
            }
        }
    }

    @ViewBuilder
    private var credentialsSection: some View {
        switch mode {
        case .account:
            Section {
                TextField("Username", text: $username)
                    #if os(iOS)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    #endif
                SecureField("Password", text: $password)
            } header: { Text("Dispatcharr account") } footer: {
                Text("The same username and password you use for Dispatcharr's web interface.")
            }
        case .apiKey:
            Section {
                SecureField("API key", text: $apiKey)
            } header: { Text("API key") } footer: {
                Text("Create a key in Dispatcharr (your user menu → API keys). The username and XC password (if your user has one) are read from your account.")
            }
        case .xc:
            Section {
                TextField("Username", text: $username)
                    #if os(iOS)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    #endif
            } header: { Text("XC username") }
        }
    }

    private var modeFooter: String {
        switch mode {
        case .account: return "Recommended: one login gives live TV, guide, VOD, DVR and channel profiles. No XC password needed."
        case .apiKey: return "For accounts that use API keys instead of a password."
        case .xc: return "Only the Xtream Codes credentials. Add a web password for DVR."
        }
    }

    private var canTest: Bool {
        guard !url.trimmed.isEmpty else { return false }
        switch mode {
        case .account: return !username.trimmed.isEmpty && !password.isEmpty
        case .apiKey: return !apiKey.trimmed.isEmpty
        case .xc: return !username.trimmed.isEmpty && !xcPassword.isEmpty
        }
    }

    private var canSave: Bool { canTest }

    private func draft() -> DispatcharrServer {
        var s = server ?? DispatcharrServer(name: "", baseURL: "", username: "")
        s.name = name.trimmed.isEmpty ? (URL.normalizedBase(url)?.host ?? "Dispatcharr") : name.trimmed
        s.baseURL = url.trimmed
        s.username = username.trimmed
        s.authMode = mode
        return s
    }

    /// A copy under a throwaway id so testing never touches saved credentials.
    private func probe() -> DispatcharrServer {
        var p = draft()
        p.id = UUID()
        p.webPassword = mode == .account ? password : webPassword
        p.apiKey = mode == .apiKey ? apiKey : ""
        p.xcPassword = xcPassword
        return p
    }

    private func test() async {
        testing = true
        defer { testing = false }
        let p = probe()
        defer { p.clearSecrets() }
        do {
            var text = ""
            var probeServer = p
            if mode != .xc {
                let rest = DispatcharrREST(server: p)
                let me = try await rest.me()
                if !me.username.isEmpty {
                    username = me.username
                    probeServer.username = me.username
                }
                text = "Signed in as \(me.username.isEmpty ? "API key" : me.username)"
                if let xc = me.xcPassword, !xc.isEmpty {
                    xcPassword = xc
                    p.xcPassword = xc
                } else if let created = await rest.createXCPasswordIfAllowed(for: me) {
                    // Admins may set their own XC password: create one so catch-up works too.
                    xcPassword = created
                    p.xcPassword = created
                    text += " · created an XC password for streaming"
                } else {
                    // No XC password (and not allowed to set one): stream through the REST API.
                    xcPassword = ""
                    p.xcPassword = ""
                    do {
                        _ = try await rest.get("api/channels/groups/")
                    } catch {
                        // Signed in, but the REST API refused the channel list: a streamer-level
                        // user (an API key that worked for /me is reported as "rejected" too).
                        var denied = false
                        if case HTTPError.unauthorized = error { denied = true }
                        if mode == .apiKey, case HTTPError.transport(_) = error { denied = true }
                        guard denied else { throw error }
                        throw HTTPError.transport("Signed in, but Dispatcharr doesn't let this user browse channels through its API. Streamer-level users need an XC password: ask the admin to set one (Users → edit → XC Password).")
                    }
                    verified = true
                    result = text + " · streaming through Dispatcharr's API (no XC password needed; catch-up unavailable)"
                    ok = true
                    return
                }
            }
            let auth = try await XtreamClient(server: probeServer).authenticate()
            text += text.isEmpty ? "Connected" : " · streaming OK"
            if let max = auth.userInfo?.maxConnections { text += " · \(max) streams allowed" }
            if mode == .xc, !webPassword.isEmpty {
                do {
                    try await DispatcharrREST(server: probeServer).login()
                    text += " · DVR enabled"
                } catch {
                    text += " · DVR login failed"
                }
            }
            verified = true
            result = text
            ok = true
        } catch {
            result = error.localizedDescription
            ok = false
        }
    }

    private func saveTapped() async {
        if mode != .xc, !verified {
            await test()
            guard ok else { return }
        }
        switch mode {
        case .account:
            store.upsert(draft(), xcPassword: xcPassword, webPassword: password, apiKey: "")
        case .apiKey:
            store.upsert(draft(), xcPassword: xcPassword, webPassword: "", apiKey: apiKey.trimmed)
        case .xc:
            store.upsert(draft(), xcPassword: xcPassword, webPassword: webPassword, apiKey: "")
        }
        dismiss()
    }
}

/// Settings → Dispatcharr → Guide: bulk XMLTV status and options.
struct GuideSettingsSection: View {
    @Environment(AppSettings.self) private var settings
    private var guide: GuideStore { .shared }

    var body: some View {
        @Bindable var settings = settings
        Section {
            VStack(alignment: .leading, spacing: 6) {
                Text(guide.statusText).font(.subheadline)
                if case .downloading(_, let fraction) = guide.phase {
                    if let fraction { ProgressView(value: fraction) } else { ProgressView() }
                } else if case .parsing = guide.phase {
                    ProgressView()
                }
                if guide.channelCount > 0 {
                    Text("\(guide.channelCount) channels covered").font(.caption).foregroundStyle(Theme.secondaryText)
                }
            }
            Picker("Days to download", selection: $settings.values.guideDays) {
                ForEach([1, 2, 3, 5, 7, 10, 14], id: \.self) { Text("\($0) day\($0 == 1 ? "" : "s")").tag($0) }
            }
            Toggle("Refresh every 6 hours", isOn: $settings.values.refreshGuideAutomatically)
            Button { Task { await guide.refresh(force: true) } } label: {
                Label("Refresh Guide Now", systemImage: "arrow.clockwise")
            }
            .disabled(guide.phase.isBusy)
        } header: {
            Text("TV guide")
        } footer: {
            Text("Downloads Dispatcharr's full XMLTV guide once instead of asking per channel. Channels with catch-up also get yesterday's programmes.")
        }
    }
}

// MARK: - Addons

struct AddonsSettingsView: View {
    @Environment(AddonManager.self) private var addons
    @State private var managedRemoval: ManagedRemoval?
    @State private var url = ""
    @State private var installing = false
    @State private var message: String?

    var body: some View {
        List {
            Section {
                TextField("Addon URL (…/manifest.json or stremio://…)", text: $url)
                    #if os(iOS)
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    #endif
                Button {
                    Task {
                        installing = true
                        do {
                            let a = try await addons.install(from: url)
                            message = "Installed \(a.manifest.name)"
                            url = ""
                        } catch {
                            message = error.localizedDescription
                        }
                        installing = false
                    }
                } label: {
                    HStack { Text("Install"); Spacer(); if installing { ProgressView() } }
                }
                .disabled(url.trimmed.isEmpty || installing)
                if let message { Text(message).font(.footnote).foregroundStyle(Theme.secondaryText) }
            } header: {
                Text("Install Addon")
            } footer: {
                Text("Paste any Stremio addon manifest link. Addons that need configuration must be configured on their website first; paste the configured link. Order matters: addons higher in the list are asked first.")
            }

            Section("Installed") {
                ForEach(addons.addons) { addon in
                    HStack(spacing: 12) {
                        RemoteImage(url: addon.logoURL, contentMode: .fit, placeholderSymbol: "puzzlepiece.extension")
                            .frame(width: 40, height: 40)
                            .clipShape(RoundedRectangle(cornerRadius: 9))
                        VStack(alignment: .leading, spacing: 3) {
                            Text(addon.manifest.name).font(.headline)
                            Text(capabilities(addon)).font(.caption).foregroundStyle(Theme.secondaryText)
                        }
                        Spacer()
                        Toggle("", isOn: Binding(get: { addon.enabled }, set: { addons.setEnabled(addon, $0) }))
                            .labelsHidden()
                    }
                    .contextMenu {
                        Button(role: .destructive) { remove(addon) } label: { Label("Remove", systemImage: "trash") }
                    }
                }
                #if os(iOS)
                .onDelete { idx in idx.map { addons.addons[$0] }.forEach { remove($0) } }
                .onMove { addons.move(from: $0, to: $1) }
                #endif
            }
            Section {
                Button { Task { await addons.refreshManifests() } } label: { Label("Update All Manifests", systemImage: "arrow.clockwise") }
            }
        }
        .hiddenListBackground()
        .screenBackground()
        .navigationTitle("Addons")
        #if os(iOS)
        .toolbar { EditButton() }
        #endif
        .managedRemovalAlert($managedRemoval)
    }

    /// Addons the sync-server admin set up ask first ("Set up by your server").
    private func remove(_ addon: InstalledAddon) {
        let addons = addons
        if let r = ServerSync.shared.managedRemoval("addons", addon.manifestURL.absoluteString, name: addon.manifest.name,
                                                    perform: { addons.remove(addon) }) {
            managedRemoval = r
        } else {
            addons.remove(addon)
        }
    }

    private func capabilities(_ a: InstalledAddon) -> String {
        var c: [String] = []
        if !(a.manifest.catalogs ?? []).isEmpty { c.append("Catalogs") }
        if a.manifest.hasMeta { c.append("Metadata") }
        if a.manifest.hasStreams { c.append("Streams") }
        if a.manifest.hasSubtitles { c.append("Subtitles") }
        return c.joined(separator: " · ") + (a.manifest.version.map { "  v\($0)" } ?? "")
    }
}

// MARK: - Torrents

struct TorrentSettingsView: View {
    @Environment(AppSettings.self) private var settings
    @Environment(TorrentEngine.self) private var engine
    @State private var password = AppSettings.shared.torrServerPassword
    @State private var status: String?

    var body: some View {
        @Bindable var settings = settings
        Form {
            if TorrentEngine.embeddedAvailable {
                Section {
                    Picker("Engine", selection: $settings.values.torrentMode) {
                        ForEach(TorrentMode.allCases) { Text($0.label).tag($0) }
                    }
                } footer: {
                    Text("“On this device” runs TorrServer inside the app: no extra hardware needed, streams use your phone's connection and a small RAM cache. “Remote” uses a TorrServer on your network or seedbox.")
                }
            } else {
                Section {
                    Text("Apple TV streams torrents through a TorrServer on your network (Docker, NAS, or a computer).")
                        .font(.footnote).foregroundStyle(Theme.secondaryText)
                }
            }

            if engine.mode == .remote {
                Section("Remote TorrServer") {
                    TextField("Address", text: $settings.values.remoteTorrServerURL, prompt: Text(verbatim: "Address, e.g. http://192.168.1.10:8090".localizedUI))
                        #if os(iOS)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        #endif
                    TextField("Username (if auth enabled)", text: $settings.values.torrServerUser)
                        #if os(iOS)
                        .textInputAutocapitalization(.never)
                        #endif
                    SecureField("Password", text: $password)
                        .onChange(of: password) { settings.torrServerPassword = password }
                }
            } else {
                Section("On-device cache") {
                    #if os(tvOS)
                    Picker("RAM cache", selection: $settings.values.embeddedCacheMB) {
                        ForEach(Array(stride(from: 64, through: 1024, by: 64)), id: \.self) { Text("\($0) MB").tag($0) }
                    }
                    Picker("Preload before play", selection: $settings.values.preloadPercent) {
                        ForEach(Array(stride(from: 0, through: 50, by: 5)), id: \.self) { Text("\($0)%").tag($0) }
                    }
                    #else
                    Stepper("RAM cache: \(settings.values.embeddedCacheMB) MB", value: $settings.values.embeddedCacheMB, in: 64...1024, step: 64)
                    Stepper("Preload before play: \(settings.values.preloadPercent)%", value: $settings.values.preloadPercent, in: 0...50, step: 5)
                    #endif
                }
            }

            Section {
                Button {
                    Task {
                        status = "Checking…"
                        if engine.mode == .embedded { await engine.startEmbeddedIfNeeded() }
                        if let v = await engine.serverVersion() {
                            status = "Connected · \(v)"
                        } else {
                            status = engine.lastError ?? "Not reachable"
                        }
                    }
                } label: { Label("Test Engine", systemImage: "bolt.horizontal.circle") }
                if let status { Text(status).font(.footnote).foregroundStyle(Theme.secondaryText) }
            }
        }
        .hiddenListBackground()
        .screenBackground()
        .navigationTitle("Torrents")
    }
}

// MARK: - Metadata

struct MetadataSettingsView: View {
    @Environment(AppSettings.self) private var settings
    @State private var tmdb = AppSettings.shared.tmdbKey
    @State private var omdb = AppSettings.shared.omdbKey
    @State private var fanart = AppSettings.shared.fanartKey

    var body: some View {
        @Bindable var settings = settings
        Form {
            Section {
                ForEach(settings.values.metadataPriority) { source in
                    Label(source.label, systemImage: icon(source))
                }
                #if os(iOS)
                .onMove { settings.values.metadataPriority.move(fromOffsets: $0, toOffset: $1) }
                #endif
                #if os(tvOS)
                Picker("First choice", selection: Binding(get: { settings.values.metadataPriority.first ?? .tmdb }, set: { first in
                    settings.values.metadataPriority = [first] + MetadataSource.allCases.filter { $0 != first }
                })) {
                    ForEach(MetadataSource.allCases) { Text($0.label).tag($0) }
                }
                #endif
            } header: {
                Text("Priority")
            } footer: {
                Text("Earlier sources win for titles, artwork and descriptions. Your IPTV provider's episodes are always used for playback.")
            }

            Section {
                SecureField("TMDB API key or read token", text: $tmdb).onChange(of: tmdb) { settings.tmdbKey = tmdb }
                SecureField("OMDb API key", text: $omdb).onChange(of: omdb) { settings.omdbKey = omdb }
                SecureField("Fanart.tv API key", text: $fanart).onChange(of: fanart) { settings.fanartKey = fanart }
            } header: {
                Text("API keys")
            } footer: {
                Text("TMDB (themoviedb.org) powers artwork, cast, trailers, trending and episode stills. OMDb adds IMDb, Rotten Tomatoes and Metacritic scores. Fanart.tv adds title logos. All are free for personal use."
                     + (BuiltInKeys.tmdb.isEmpty && BuiltInKeys.omdb.isEmpty ? "" : " This build has its own TMDB / OMDb keys: leave a field empty to use them, or enter yours to override."))
            }

            Section("Options") {
                TextField("Language (ISO code)", text: $settings.values.metadataLanguage)
                Toggle("Fill missing posters from TMDB", isOn: $settings.values.enrichPosters)
                Toggle("Hide adult content", isOn: $settings.values.hideAdult)
            }
        }
        .hiddenListBackground()
        .screenBackground()
        .navigationTitle("Metadata")
        #if os(iOS)
        .environment(\.editMode, .constant(.active))
        #endif
    }

    private func icon(_ s: MetadataSource) -> String {
        switch s {
        case .provider: return "server.rack"
        case .tmdb: return "film"
        case .cinemeta: return "puzzlepiece.extension"
        }
    }
}

private struct StreamingCountrySettingsView: View {
    @Environment(\.dismiss) private var dismiss
    var body: some View { StreamingCountryList { dismiss() } }
}

// MARK: - Trakt

struct TraktSettingsView: View {
    @Environment(TraktService.self) private var trakt
    @Environment(AppSettings.self) private var settings
    @State private var clientID = AppSettings.shared.traktClientID
    @State private var secret = AppSettings.shared.traktClientSecret
    @State private var code: TraktService.DeviceCode?
    @State private var error: String?
    @State private var task: Task<Void, Never>?
    @State private var syncMessage: String?

    var body: some View {
        Form {
            if trakt.isSignedIn {
                Section {
                    LabeledContent("Account", value: trakt.username ?? "Signed in")
                    Button("Sync Watchlist & Up Next") {
                        Task {
                            await trakt.refreshWatchlist()
                            await trakt.refreshUpNext(force: true)
                        }
                    }
                    Button("Import Playback Progress") {
                        Task {
                            let n = await trakt.syncPlayback()
                            syncMessage = n == 0 ? "No in-progress items on Trakt." : "Merged \(n) in-progress item\(n == 1 ? "" : "s") into \(ProfileStore.shared.activeProfile.name)."
                        }
                    }
                    if let syncMessage { Text(syncMessage).font(.footnote).foregroundStyle(Theme.secondaryText) }
                    Button("Sign Out", role: .destructive) { trakt.signOut() }
                } footer: {
                    Text("What you watch is scrobbled to Trakt automatically. Progress from other apps is imported at launch.")
                }
            } else {
                Section {
                    TextField("Client ID", text: $clientID).onChange(of: clientID) { settings.traktClientID = clientID }
                    SecureField("Client secret", text: $secret).onChange(of: secret) { settings.traktClientSecret = secret }
                } header: {
                    Text("Trakt app")
                } footer: {
                    Text("Create an app at trakt.tv/oauth/applications (redirect URI: urn:ietf:wg:oauth:2.0:oob) and paste its keys.")
                }
                Section {
                    if let code {
                        VStack(alignment: .leading, spacing: 10) {
                            Text("Go to \(code.verification_url) and enter:")
                            Text(code.user_code).font(.system(size: 34, weight: .heavy, design: .monospaced)).foregroundStyle(Theme.accent)
                            HStack { ProgressView(); Text("Waiting for approval…").font(.footnote) }
                        }
                    } else {
                        Button("Sign In with Trakt") { start() }.disabled(clientID.isEmpty || secret.isEmpty)
                    }
                    if let error { Text(error).foregroundStyle(Theme.live).font(.footnote) }
                }
            }
        }
        .hiddenListBackground()
        .screenBackground()
        .navigationTitle("Trakt")
        .onDisappear { task?.cancel() }
    }

    private func start() {
        error = nil
        task = Task {
            do {
                let c = try await trakt.startDeviceAuth()
                code = c
                try await trakt.pollDeviceAuth(c)
                code = nil
            } catch is CancellationError {
            } catch {
                self.error = error.localizedDescription
                code = nil
            }
        }
    }
}

// MARK: - Player

struct PlayerSettingsView: View {
    @Environment(AppSettings.self) private var settings

    var body: some View {
        @Bindable var settings = settings
        Form {
            Section {
                Picker("Decoding", selection: $settings.values.hwdec) {
                    ForEach(HardwareDecoding.allCases) { Text($0.label).tag($0) }
                }
                Toggle("HDR / Dolby Vision output", isOn: $settings.values.hdrPassthrough)
                #if os(tvOS)
                Picker("Cache", selection: $settings.values.demuxerCacheMB) {
                    ForEach(Array(stride(from: 50, through: 800, by: 50)), id: \.self) { Text("\($0) MB").tag($0) }
                }
                #else
                Stepper("Cache: \(settings.values.demuxerCacheMB) MB", value: $settings.values.demuxerCacheMB, in: 50...800, step: 50)
                #endif
            } header: { Text("Video") } footer: {
                Text("mpv renders through Metal with VideoToolbox hardware decoding, libplacebo tone-mapping and full HDR10/HLG/Dolby Vision support. Try “compatible” decoding if a file shows artifacts.")
            }
            Section("Audio & Subtitles") {
                TextField("Preferred audio language", text: $settings.values.preferredAudioLanguage)
                TextField("Preferred subtitle language", text: $settings.values.preferredSubtitleLanguage)
                Toggle("Turn on subtitles automatically", isOn: $settings.values.autoSubtitles)
                #if os(tvOS)
                Picker("Subtitle size", selection: $settings.values.subtitleScale) {
                    ForEach(Array(stride(from: 5, through: 25, by: 1)), id: \.self) { (tenths: Int) in
                        Text(String(format: "%.1f×", Double(tenths) / 10)).tag(Double(tenths) / 10)
                    }
                }
                #else
                Stepper(String(format: "Subtitle size: %.1f×", settings.values.subtitleScale), value: $settings.values.subtitleScale, in: 0.5...2.5, step: 0.1)
                #endif
            }
            Section("Controls") {
                Picker("Skip interval", selection: $settings.values.seekStep) {
                    ForEach([5, 10, 15, 30], id: \.self) { Text("\($0) seconds").tag($0) }
                }
                Toggle("Resume where I left off", isOn: $settings.values.resumePlayback)
                Toggle("Autoplay next episode", isOn: $settings.values.autoplayNext)
            }
            Section("Sources") {
                Picker("Sort streams by", selection: $settings.values.streamSort) {
                    ForEach(StreamSort.allCases) { Text($0.label).tag($0) }
                }
                Picker("Maximum quality", selection: $settings.values.maxStreamResolution) {
                    Text("4K").tag(2160); Text("1080p").tag(1080); Text("720p").tag(720)
                }
                Toggle("Hide CAM / telesync releases", isOn: $settings.values.excludeCam)
                SourcePreferencePickers()
                Toggle("Switch source when one fails", isOn: $settings.values.autoSwitchSource)
            }
            ConnectionSpeedSection()
            #if os(iOS)
            Section {
                Toggle("Autoplay trailers", isOn: $settings.values.trailerAutoplay)
                TextField("Invidious instance (optional)", text: $settings.values.invidiousInstance)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .keyboardType(.URL)
            } header: { Text("Trailers") } footer: {
                Text("Plays a muted trailer on detail pages and the home billboard, like Netflix. Never on cellular or in Low Data Mode. An Invidious instance gives cleaner trailers without YouTube's player.")
            }
            #else
            Section {
                Toggle("Autoplay trailers on detail pages", isOn: $settings.values.trailerAutoplay)
                TextField("Invidious instance", text: $settings.values.invidiousInstance, prompt: Text(verbatim: "Invidious instance, e.g. https://yewtu.be".localizedUI))
            } header: { Text("Detail pages") } footer: {
                Text("Apple TV can't embed YouTube, so trailers stream through an Invidious instance you choose. Leave it empty to keep trailers off.")
            }
            #endif
            Section {
                TextField("Custom User-Agent", text: $settings.values.customUserAgent)
            } header: { Text("Network") } footer: {
                Text("Some providers require a specific player User-Agent. Leave empty for the default.")
            }
        }
        .hiddenListBackground()
        .screenBackground()
        .navigationTitle("Player")
    }
}

struct LiveSettingsView: View {
    @Environment(AppSettings.self) private var settings
    @Environment(DispatcharrStore.self) private var store
    @Environment(LibraryStore.self) private var library

    var body: some View {
        @Bindable var settings = settings
        Form {
            Section("Live TV") {
                Toggle("Show channel numbers", isOn: $settings.values.showChannelNumbers)
                Picker("Live quality", selection: $settings.values.bestLiveQuality) {
                    Text("Automatic").tag(false)
                    Text("Highest").tag(true)
                }
                #if os(tvOS)
                Picker("Live buffer", selection: $settings.values.liveBufferSeconds) {
                    ForEach(1...20, id: \.self) { Text("\($0)s").tag($0) }
                }
                #else
                Stepper("Live buffer: \(settings.values.liveBufferSeconds)s", value: $settings.values.liveBufferSeconds, in: 1...20)
                #endif
            }
            Section {
                ForEach(store.liveCategories) { cat in
                    categoryToggle(cat.name, key: "live:\(cat.id)")
                }
            } header: { Text("Visible channel groups") }
            Section {
                ForEach(store.movieCategories) { cat in categoryToggle(cat.name, key: "movie:\(cat.id)") }
            } header: { Text("Visible movie categories") }
            Section {
                ForEach(store.seriesCategories) { cat in categoryToggle(cat.name, key: "series:\(cat.id)") }
            } header: { Text("Visible series categories") }
        }
        .hiddenListBackground()
        .screenBackground()
        .navigationTitle("Live TV & Library")
    }

    private func categoryToggle(_ name: String, key: String) -> some View {
        Toggle(name, isOn: Binding(get: { !library.isHidden(category: key) }, set: { _ in library.toggleHidden(category: key) }))
    }
}


/// Control D DNS for live TV only.
struct ControlDSettingsView: View {
    @State private var saved = ControlD.current
    @State private var paused = ControlD.paused
    @State private var text = ControlD.current?.url.absoluteString ?? ""
    @State private var checking = false
    @State private var message: String?

    var body: some View {
        Form {
            Section {
                TextField("Resolver ID or link, e.g. abcd1234", text: $text)
                    #if os(iOS)
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    #endif
                Button {
                    checking = true
                    message = nil
                    Task {
                        do {
                            try await ControlD.enable(text)
                            message = "Control D is on"
                        } catch {
                            message = error.localizedDescription
                        }
                        saved = ControlD.current
                        paused = ControlD.paused
                        checking = false
                    }
                } label: {
                    HStack {
                        Text(checking ? "Checking…" : saved == nil ? "Check and Turn On" : "Check and Update")
                        if checking { Spacer(); ProgressView() }
                    }
                }
                .disabled(checking || text.trimmed.isEmpty)
                if saved != nil, paused {
                    Button("Turn Back On") {
                        ControlD.resume()
                        paused = false
                        message = "Control D is on"
                    }
                    .disabled(checking)
                }
                if saved != nil {
                    Button("Turn Off", role: .destructive) {
                        ControlD.disable()
                        saved = nil
                        paused = false
                        message = "Control D is off"
                    }
                    .disabled(checking)
                }
                if let note = message ?? saved.map({ paused ? "Off until StreamForge starts again" : "On: \($0.url.absoluteString)" }) {
                    Text(note).font(.footnote).foregroundStyle(Theme.secondaryText)
                }
            } footer: {
                Text("For live TV only, on this device: channels, catch-up and recording a channel. Torrents, films, series and downloads keep the device's own DNS. If Control D can't be reached, channels don't fall back to another DNS. If a channel plays only without Control D, your profile blocks or redirects its address: the player names it, and a Bypass rule in the Control D dashboard fixes it.")
            }
        }
        .hiddenListBackground()
        .screenBackground()
        .navigationTitle("Control D DNS")
    }
}

/// Shows what the start-time estimates are based on, with a manual speed test.
struct ConnectionSpeedSection: View {
    @State private var estimator = StartEstimator.shared
    @State private var testing = false
    @State private var failed = false

    var body: some View {
        let key = estimator.profileKey(torrent: false)
        let profile = estimator.profiles[key]
        let torrentProfile = estimator.profiles[estimator.profileKey(torrent: true)]
        Section {
            LabeledContent("Network", value: key.capitalized)
            LabeledContent("Connection speed", value: profile?.capacity.map { speedText($0) } ?? "Not measured yet")
            if let t = torrentProfile, t.sessions > 0 {
                LabeledContent("Torrent sessions learned", value: "\(t.sessions)")
            }
            Button {
                testing = true; failed = false
                Task {
                    failed = await estimator.runSpeedTest() == nil
                    testing = false
                }
            } label: {
                HStack {
                    Text(testing ? "Testing…" : "Test connection speed")
                    if testing { Spacer(); ProgressView() }
                }
            }
            .disabled(testing)
            if failed { Text("Speed test failed. Check your connection.").font(.footnote).foregroundStyle(.red) }
            Button("Reset learned speeds", role: .destructive) { estimator.reset() }
        } header: { Text("Start-time estimates") } footer: {
            Text("Sources show how fast they should start and warn when they may buffer. Estimates use the seeders and file size, your connection speed and speeds learned from what you play on each network. The test downloads about 27 MB.")
        }
    }

    private func speedText(_ bytesPerSecond: Double) -> String {
        "\(Int((bytesPerSecond * 8 / 1e6).rounded())) Mbps (\(Int64(bytesPerSecond).byteText)/s)"
    }
}
