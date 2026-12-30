import Foundation

// What the dashboard on a TV shows and changes on the sync server (server/PROTOCOL.md). Phones and tablets
// show the server's own web page instead.

struct AdminHealth: Decodable {
    var version: String?
    var users: Int?
    var recentDevices: Int?
    var databaseBytes: Int64?
    var lastBackupAt: Int64?
}

struct AdminUser: Decodable, Identifiable, Hashable {
    var id: String
    var username: String
    var role: String
    var disabled: Bool
    var expiresAt: Int64?
    var isAdmin: Bool { role == "admin" }
}

struct AdminBackup: Decodable, Identifiable {
    var name: String
    var size: Int64
    var createdAt: Int64
    var id: String { name }
}

struct AdminBackups: Decodable {
    var backups: [AdminBackup]
    var daily: Bool
}

struct AdminEvent: Decodable, Identifiable {
    var id: Int64
    var ts: Int64
    var username: String
    var event: String
    var detail: String
}

struct AdminRequest: Decodable, Identifiable {
    var id: String
    var user: String
    var item: PartyItem
    var status: String
    var isOpen: Bool { status == "open" }
}

struct AdminAddon: Decodable, Identifiable {
    struct User: Decodable { var id: String }
    var id: String
    var name: String
    var allUsers: Bool
    var users: [User]
}

enum SignupMode: String, CaseIterable, Identifiable {
    case home, anyone, off
    var id: String { rawValue }
    var title: String {
        switch self {
        case .home: return "People on your home network or VPN"
        case .anyone: return "Anyone who can reach this server"
        case .off: return "Nobody, only admins add users"
        }
    }
}

@MainActor
enum ServerAdmin {
    private struct Update: Decodable { var available: Bool; var version: String? }
    private struct Users: Decodable { var users: [AdminUser] }
    private struct Devices: Decodable { var devices: [SyncDevice] }
    private struct Events: Decodable { var events: [AdminEvent] }
    private struct Requests: Decodable { var requests: [AdminRequest] }
    private struct Addons: Decodable { var addons: [AdminAddon] }
    private struct Mode: Decodable { var mode: String }

    private static func get<T: Decodable>(_ type: T.Type, _ path: String, query: [URLQueryItem] = []) async throws -> T {
        let data = try await ServerSync.shared.extraRequest("GET", path, query: query)
        do { return try JSONDecoder().decode(type, from: data) } catch { throw SyncServerError.decoding }
    }

    private static func send(_ method: String, _ path: String, _ body: [String: Any] = [:]) async throws {
        _ = try await ServerSync.shared.extraRequest(method, path, body: JSONSerialization.data(withJSONObject: body))
    }

    static func health() async throws -> AdminHealth { try await get(AdminHealth.self, "api/admin/operations") }

    /// A newer server version, if there is one.
    static func update() async throws -> String? {
        let u = try await get(Update.self, "api/admin/update")
        return u.available ? u.version : nil
    }

    static func signup() async throws -> SignupMode? { SignupMode(rawValue: try await get(Mode.self, "api/admin/signup").mode) }
    static func setSignup(_ mode: SignupMode) async throws { try await send("PUT", "api/admin/signup", ["mode": mode.rawValue]) }

    static func users() async throws -> [AdminUser] { try await get(Users.self, "api/users").users }
    static func addUser(_ name: String, password: String, admin: Bool) async throws {
        try await send("POST", "api/users", ["username": name.trimmed, "password": password, "role": admin ? "admin" : "member"])
    }
    static func change(_ user: AdminUser, _ values: [String: Any]) async throws { try await send("PATCH", "api/users/\(user.id)", values) }
    static func delete(_ user: AdminUser) async throws { _ = try await ServerSync.shared.extraRequest("DELETE", "api/users/\(user.id)") }

    static func devices(of user: AdminUser) async throws -> [SyncDevice] {
        try await get(Devices.self, "api/devices", query: [URLQueryItem(name: "user", value: user.id)]).devices
    }
    static func remove(_ device: SyncDevice) async throws { _ = try await ServerSync.shared.extraRequest("DELETE", "api/devices/\(device.id)") }

    static func addons() async throws -> [AdminAddon] { try await get(Addons.self, "api/admin/addons").addons }
    static func give(_ addon: AdminAddon, to user: AdminUser, _ on: Bool) async throws {
        try await send(on ? "PUT" : "DELETE", "api/admin/addons/\(addon.id)/users/\(user.id)")
    }

    static func requests() async throws -> [AdminRequest] { try await get(Requests.self, "api/requests").requests }
    static func answer(_ request: AdminRequest, _ status: String) async throws { try await send("PATCH", "api/requests/\(request.id)", ["status": status]) }

    static func backups() async throws -> AdminBackups { try await get(AdminBackups.self, "api/admin/backups") }
    static func backUp() async throws { try await send("POST", "api/admin/backups") }
    static func setDailyBackups(_ on: Bool) async throws { try await send("PUT", "api/admin/backups/schedule", ["daily": on]) }

    static func activity() async throws -> [AdminEvent] {
        try await get(Events.self, "api/audit", query: [URLQueryItem(name: "limit", value: "60")]).events
    }
}
