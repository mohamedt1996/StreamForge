#if os(tvOS)
import SwiftUI

/// The admin's dashboard on Apple TV, which can't show the server's web page: what is handy from the couch.
/// Everything else (addresses, passwords of servers, restoring) is in the dashboard on a phone or tablet.
struct ServerDashboardView: View {
    @State private var health: AdminHealth?
    @State private var update: String?
    @State private var signup: SignupMode?
    @State private var users: [AdminUser] = []
    @State private var requests: [AdminRequest] = []
    @State private var backups: AdminBackups?
    @State private var loaded = false
    @State private var busy = false
    @State private var error: String?
    @State private var note: String?

    var body: some View {
        List {
            if let error {
                Section { Label(error, systemImage: "exclamationmark.triangle.fill").foregroundStyle(Theme.live) }
            }
            if !loaded { Section { ProgressView() } }
            if let health { healthSection(health) }
            if !requests.filter(\.isOpen).isEmpty { requestSection }
            Section {
                ForEach(users) { user in
                    NavigationLink { AdminUserView(user: user) } label: { AdminUserRow(user: user) }
                }
                NavigationLink { AdminAddUserView() } label: { Label("Add a User", systemImage: "person.badge.plus") }
            } header: {
                Text("Users")
            }
            if let signup {
                Section {
                    Picker("Who can create an account", selection: Binding(get: { signup }, set: { mode in run { try await ServerAdmin.setSignup(mode) } })) {
                        ForEach(SignupMode.allCases) { Text($0.title.localizedUI).tag($0) }
                    }
                } header: {
                    Text("New accounts")
                } footer: {
                    Text("Who can create an account in the app by themselves. They always become members, never admins.")
                }
            }
            if let backups { backupSection(backups) }
            Section {
                NavigationLink { AdminActivityView() } label: { Label("Activity", systemImage: "list.bullet.rectangle") }
                Button { Task { await load() } } label: { Label("Refresh", systemImage: "arrow.clockwise") }
            } footer: {
                Text("The dashboard on a phone or tablet has everything the server's web page has, such as playlists, Dispatcharr servers and default settings.")
            }
        }
        .disabled(busy)
        .screenBackground()
        .navigationTitle("Dashboard")
        .task { await load() }
    }

    private func healthSection(_ h: AdminHealth) -> some View {
        Section {
            if let update { Label(String(localized: "Version \(update) is out"), systemImage: "arrow.down.circle") }
            LabeledContent("Version", value: h.version ?? "—")
            LabeledContent("Devices seen in the last 15 minutes", value: String(h.recentDevices ?? 0))
            LabeledContent("Storage", value: ByteCountFormatter.string(fromByteCount: h.databaseBytes ?? 0, countStyle: .file))
        } header: {
            Text("Server health")
        }
    }

    private var requestSection: some View {
        Section {
            ForEach(requests.filter(\.isOpen)) { request in
                Menu {
                    Button("Approve") { answer(request, "approved") }
                    Button("Ready to watch") { answer(request, "added") }
                    Button("Decline", role: .destructive) { answer(request, "declined") }
                } label: {
                    LabeledContent(request.item.label, value: request.user)
                }
            }
        } header: {
            Text("Requests")
        }
    }

    private func backupSection(_ b: AdminBackups) -> some View {
        Section {
            LabeledContent("Last backup", value: b.backups.first.map { Date.server($0.createdAt).formatted(date: .abbreviated, time: .shortened) } ?? "None".localizedUI)
            Toggle("Daily backups", isOn: Binding(get: { b.daily }, set: { on in run { try await ServerAdmin.setDailyBackups(on) } }))
            Button { run("Backup ready.") { try await ServerAdmin.backUp() } } label: { Label("Back Up Now", systemImage: "externaldrive.badge.plus") }
            if let note { Text(note.localizedUI).foregroundStyle(.green) }
        } header: {
            Text("Backups")
        }
    }

    private func answer(_ request: AdminRequest, _ status: String) { run { try await ServerAdmin.answer(request, status) } }

    private func run(_ done: String? = nil, _ work: @escaping () async throws -> Void) {
        busy = true
        note = nil
        Task {
            var failure: String?
            do { try await work() } catch { failure = error.localizedDescription }
            await load()
            if let failure { error = failure } else { note = done }
            busy = false
        }
    }

    private func load() async {
        do {
            health = try await ServerAdmin.health()
            users = try await ServerAdmin.users()
            error = nil
        } catch {
            self.error = error.localizedDescription
        }
        // An older server, or a device without access to secrets, lacks some of these.
        update = (try? await ServerAdmin.update()) ?? nil
        signup = (try? await ServerAdmin.signup()) ?? nil
        requests = (try? await ServerAdmin.requests()) ?? []
        backups = try? await ServerAdmin.backups()
        loaded = true
    }
}

private extension Date {
    static func server(_ ms: Int64) -> Date { Date(timeIntervalSince1970: Double(ms) / 1000) }
}

private struct AdminUserRow: View {
    let user: AdminUser

    var body: some View {
        HStack {
            Label(user.username, systemImage: user.isAdmin ? "person.badge.shield.checkmark" : "person")
            Spacer()
            Text((user.disabled ? "Disabled" : user.isAdmin ? "Admin" : "Member").localizedUI).foregroundStyle(user.disabled ? Theme.live : Theme.secondaryText)
        }
    }
}

private struct AdminUserView: View {
    @State var user: AdminUser
    @State private var devices: [SyncDevice] = []
    @State private var addons: [AdminAddon] = []
    @State private var password = ""
    @State private var busy = false
    @State private var error: String?
    @State private var note: String?
    @State private var removing: SyncDevice?
    @State private var confirmDisable = false
    @State private var confirmDelete = false
    @Environment(\.dismiss) private var dismiss

    init(user: AdminUser) { _user = State(initialValue: user) }

    private var isMe: Bool { user.username.lowercased() == ServerSync.shared.username?.lowercased() }

    var body: some View {
        List {
            if let error { Section { Label(error, systemImage: "exclamationmark.triangle.fill").foregroundStyle(Theme.live) } }
            if let note { Section { Label(note.localizedUI, systemImage: "checkmark.circle.fill").foregroundStyle(.green) } }
            Section {
                ForEach(devices) { device in
                    Button { removing = device } label: { ServerDeviceRow(device: device) }
                }
                if devices.isEmpty { Text("No devices.").foregroundStyle(Theme.secondaryText) }
            } header: {
                Text("Devices")
            }
            if !addons.isEmpty {
                Section {
                    ForEach(addons) { addon in
                        Toggle(addon.name, isOn: Binding(get: { addon.allUsers || addon.users.contains { $0.id == user.id } },
                                                         set: { on in run { try await ServerAdmin.give(addon, to: user, on) } }))
                            .disabled(addon.allUsers)
                    }
                } header: {
                    Text("Addons")
                }
            }
            Section {
                SecureField("New password", text: $password)
                Button("Reset Password") {
                    run("Password changed.") {
                        try await ServerAdmin.change(user, ["password": password])
                        password = ""
                    }
                }
                .disabled(password.count < 8)
            } footer: {
                Text("At least 8 characters.")
            }
            if !isMe {
                Section {
                    Toggle("Admin", isOn: Binding(get: { user.isAdmin }, set: { on in run { try await ServerAdmin.change(user, ["role": on ? "admin" : "member"]) } }))
                    Button(user.disabled ? "Enable" : "Disable") {
                        if user.disabled { run { try await ServerAdmin.change(user, ["disabled": false]) } } else { confirmDisable = true }
                    }
                    Button("Delete", role: .destructive) { confirmDelete = true }
                }
            }
        }
        .disabled(busy)
        .screenBackground()
        .navigationTitle(user.username)
        .task { await load() }
        .confirmationDialog("Remove this device?", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), titleVisibility: .visible, presenting: removing) { device in
            Button("Remove", role: .destructive) { run { try await ServerAdmin.remove(device) } }
            Button("Cancel", role: .cancel) {}
        } message: { device in
            Text("“\(device.name)” will be signed out right away.")
        }
        .confirmationDialog("Disable this account?", isPresented: $confirmDisable, titleVisibility: .visible) {
            Button("Disable", role: .destructive) { run { try await ServerAdmin.change(user, ["disabled": true]) } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("They're signed out on every device and can't sign in until you enable the account again. Their data is kept.")
        }
        .confirmationDialog("Delete this account?", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("Delete", role: .destructive) {
                run {
                    try await ServerAdmin.delete(user)
                    dismiss()
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This permanently deletes the account, all its devices and all its synced data.")
        }
    }

    private func run(_ done: String? = nil, _ work: @escaping () async throws -> Void) {
        busy = true
        note = nil
        Task {
            var failure: String?
            do { try await work() } catch { failure = error.localizedDescription }
            await load()
            error = failure
            if failure == nil { note = done }
            busy = false
        }
    }

    private func load() async {
        if let fresh = try? await ServerAdmin.users().first(where: { $0.id == user.id }) { user = fresh }
        devices = (try? await ServerAdmin.devices(of: user)) ?? devices
        addons = (try? await ServerAdmin.addons()) ?? addons
    }
}

private struct AdminAddUserView: View {
    @State private var name = ""
    @State private var password = ""
    @State private var admin = false
    @State private var busy = false
    @State private var error: String?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        List {
            Section {
                TextField("Username", text: $name)
                SecureField("Password", text: $password)
                Toggle("Admin", isOn: $admin)
            } footer: {
                Text("At least 8 characters.")
            }
            Section {
                Button("Create Account") {
                    busy = true
                    Task {
                        do {
                            try await ServerAdmin.addUser(name, password: password, admin: admin)
                            dismiss()
                        } catch {
                            self.error = error.localizedDescription
                        }
                        busy = false
                    }
                }
                .disabled(busy || name.trimmed.isEmpty || password.count < 8)
                if let error { Text(error).foregroundStyle(Theme.live) }
            }
        }
        .screenBackground()
        .navigationTitle("Add a User")
    }
}

private struct AdminActivityView: View {
    @State private var events: [AdminEvent] = []
    @State private var error: String?

    var body: some View {
        List {
            if let error { Text(error).foregroundStyle(Theme.live) }
            ForEach(events) { event in
                // Rows need focus to scroll on Apple TV.
                Button {} label: {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(event.detail.isEmpty ? event.event : event.detail)
                        Text("\(event.username) · \(Date.server(event.ts).formatted(.relative(presentation: .named)))")
                            .font(.caption).foregroundStyle(Theme.secondaryText)
                    }
                }
            }
        }
        .screenBackground()
        .navigationTitle("Activity")
        .task {
            do { events = try await ServerAdmin.activity() } catch { self.error = error.localizedDescription }
        }
    }
}
#endif
