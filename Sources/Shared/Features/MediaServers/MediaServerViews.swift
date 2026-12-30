import SwiftUI

/// Sign-in to the user's own Jellyfin and Plex servers.
struct MediaServersSettingsView: View {
    @State private var address = ""
    @State private var username = ""
    @State private var password = ""
    @State private var busy = false
    @State private var pin: Plex.Pin?
    @State private var message: String?
    @State private var plexTask: Task<Void, Never>?
    private var servers: MediaServers { .shared }

    var body: some View {
        Form {
            ForEach(servers.accounts) { server in
                Section(server.name) {
                    LabeledContent(server.kind.label, value: status(server))
                    if let error = servers.errors[server.id] {
                        Text(error).font(.footnote).foregroundStyle(Theme.live)
                    }
                    Button("Refresh") { Task { await servers.refresh(server, force: true) } }
                    Button("Remove", role: .destructive) { servers.remove(server) }
                }
            }
            Section {
                // Verbatim, or the example turns into a blue link.
                TextField("Address", text: $address, prompt: Text(verbatim: "Address, e.g. http://192.168.1.10:8096".localizedUI))
                    #if os(iOS)
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    #endif
                TextField("Username", text: $username)
                    #if os(iOS)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    #endif
                SecureField("Password", text: $password)
                Button(busy && pin == nil ? "Signing In…" : "Add Jellyfin") { addJellyfin() }
                    .disabled(busy || address.trimmed.isEmpty || username.trimmed.isEmpty)
            } header: { Text("Jellyfin") }
            Section {
                if let pin {
                    VStack(alignment: .leading, spacing: 10) {
                        Text("Open plex.tv/link on any device and enter:")
                        Text(pin.code).font(.system(size: 34, weight: .heavy, design: .monospaced)).foregroundStyle(Theme.accent)
                        HStack { ProgressView(); Text("Waiting for the code…").font(.footnote) }
                    }
                    Button("Cancel") { cancelPlex() }
                } else {
                    Button("Add Plex") { addPlex() }.disabled(busy)
                }
                if let message { Text(message).font(.footnote).foregroundStyle(Theme.secondaryText) }
            } header: { Text("Plex") } footer: {
                Text("Your own servers. Their movies and series show on Home, and their files are offered as sources on every details page. Titles need an IMDb or TMDB match on the server. Watching here doesn't update what the server shows as watched.")
            }
        }
        .hiddenListBackground()
        .screenBackground()
        .navigationTitle("Jellyfin and Plex")
        .onDisappear { if pin != nil { cancelPlex() } }
    }

    private func status(_ server: MediaServerAccount) -> String {
        guard servers.isLoaded(server) else { return servers.errors[server.id] == nil ? "Loading…" : "Not available" }
        let hidden = servers.unmatchedCount(server)
        return "\(servers.items(server).count) titles" + (hidden > 0 ? ", \(hidden) without a match not shown" : "")
    }

    private func addJellyfin() {
        busy = true
        message = nil
        Task {
            do {
                try await servers.addJellyfin(address: address, username: username, password: password)
                password = ""
                message = "Signed in"
            } catch {
                message = error.localizedDescription
            }
            busy = false
        }
    }

    private func addPlex() {
        busy = true
        message = nil
        plexTask = Task {
            do {
                let new = try await servers.requestPlexPin()
                try Task.checkCancellation()
                pin = new
                try await servers.finishPlex(new)
                message = "Signed in"
            } catch {
                guard !Task.isCancelled else { return }
                message = error.localizedDescription
            }
            pin = nil
            busy = false
        }
    }

    private func cancelPlex() {
        plexTask?.cancel()
        pin = nil
        busy = false
    }
}

/// Everything on one Jellyfin or Plex server, newest first.
struct MediaServerView: View {
    var accountID: String
    @Environment(AppRouter.self) private var router
    @State private var kind = MediaType.movie
    private var servers: MediaServers { .shared }

    var body: some View {
        ScrollView {
            if let server = servers.accounts.first(where: { $0.id == accountID }) {
                let items = servers.items(server).filter { $0.type == kind }
                VStack(alignment: .leading, spacing: 12) {
                    Picker("Type", selection: $kind) {
                        Text("Movies").tag(MediaType.movie)
                        Text("Series").tag(MediaType.series)
                    }
                    .pickerStyle(.segmented)
                    .padding(.horizontal, Theme.gutter)
                    if let error = servers.errors[accountID] {
                        Text(error).font(.footnote).foregroundStyle(Theme.live).padding(.horizontal, Theme.gutter)
                    }
                    if items.isEmpty {
                        if !servers.isLoaded(server), servers.errors[accountID] == nil {
                            ProgressView().frame(maxWidth: .infinity).padding()
                        } else {
                            EmptyStateView(icon: "server.rack", title: "Nothing here yet", message: "Titles with an IMDb or TMDB match on \(server.name) appear here.")
                        }
                    }
                    PosterGrid(items: items, onSelect: { router.push(.detail($0)) }, onAppearLast: nil)
                }
                .padding(.vertical, 12)
                .task { await servers.refresh(server) }
                .navigationTitle(server.name)
            }
        }
        .screenBackground()
    }
}
