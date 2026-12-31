import Foundation
extension String { var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) } }
enum Keychain {
    private static var all: [String: String] = [:]
    static func set(_ value: String?, for key: String) { all[key] = value }
    static func get(_ key: String) -> String? { all[key] }
}
