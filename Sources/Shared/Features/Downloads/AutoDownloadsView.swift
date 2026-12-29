import SwiftUI

#if os(iOS)
/// Which series download by themselves, and how much of them.
struct AutoDownloadsView: View {
    @State private var auto = AutoDownloads.shared

    var body: some View {
        Form {
            Section {
                Picker("Episodes to keep", selection: $auto.saved.count) {
                    ForEach([1, 2, 3, 5, 10], id: \.self) { Text(String($0)).tag($0) }
                }
                Picker("Largest file", selection: $auto.saved.maxGB) {
                    ForEach([2, 4, 8], id: \.self) { Text(verbatim: "\($0) GB").tag($0) }
                    Text("No limit").tag(0)
                }
                Toggle("Download on Wi-Fi only", isOn: $auto.saved.wifiOnly)
                Toggle("Delete them once watched", isOn: $auto.saved.deleteWatched)
            } footer: {
                Text("On a series page, tap Auto-download. The next unwatched episodes are then kept here, and new ones arrive after they come out. Torrents only download while StreamForge is open, unless you use a remote TorrServer.")
            }
            if !auto.series.isEmpty {
                Section {
                    ForEach(auto.series, id: \.item.id) { s in
                        HStack {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(s.item.title).fontWeight(.semibold).lineLimit(1)
                                if let note = s.note { Text(note.localizedUI).font(.footnote).foregroundStyle(Theme.secondaryText) }
                            }
                            Spacer()
                            Button("Turn off") { auto.set(s.item, false) }.buttonStyle(.borderless).foregroundStyle(Theme.live)
                        }
                    }
                }
            }
        }
        .hiddenListBackground()
        .screenBackground()
        .navigationTitle("Automatic episode downloads")
        .onChange(of: auto.saved.count) { auto.check() }
    }
}
#endif
