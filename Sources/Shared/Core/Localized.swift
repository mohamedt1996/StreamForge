import Foundation

extension String {
    /// The translation of a text the app wrote itself, for views that take their title as a `String`
    /// (SwiftUI translates only literals). Unknown texts, such as names, come back unchanged.
    /// The table is Localization/strings.tsv.
    var localizedUI: String { Bundle.main.localizedString(forKey: self, value: self, table: nil) }
}
