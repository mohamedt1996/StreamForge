import SwiftUI
import UniformTypeIdentifiers

/// Brings lists from Letterboxd, IMDb and Trakt into the library.
struct ImportListsView: View {
    @Environment(TraktService.self) private var trakt
    @State private var choosing = false
    private var importer: ListImport { ListImport.shared }

    var body: some View {
        Form {
            #if os(iOS)
            Section {
                Button { choosing = true } label: { Label("Choose files", systemImage: "folder") }
                    .disabled(importer.isRunning)
            } header: {
                Text("From a file")
            } footer: {
                Text("Letterboxd: Settings > Data > Export your data, then choose the ZIP here. IMDb: open your watchlist or ratings on the website, press Export, then choose the CSV.")
            }
            #endif
            Section {
                if trakt.isSignedIn {
                    Button { Task { await importer.openTrakt() } } label: { Label("Show my Trakt lists", systemImage: "arrow.clockwise") }
                        .disabled(importer.isRunning || importer.isLoading)
                } else {
                    Text("Sign in to Trakt first, in Settings > Trakt.").foregroundStyle(Theme.secondaryText)
                }
            } header: {
                Text("From Trakt")
            } footer: {
                #if os(tvOS)
                Text("Files from Letterboxd and IMDb are imported on a phone or tablet. With a sync server the titles then appear here too.")
                #endif
            }
            if let message = importer.message { Text(message).font(.footnote).foregroundStyle(Theme.live) }
            if importer.isRunning { progress } else { found }
        }
        .hiddenListBackground()
        .screenBackground()
        .navigationTitle("Import lists")
        #if os(iOS)
        .fileImporter(isPresented: $choosing, allowedContentTypes: [.zip, .commaSeparatedText, .plainText, .data], allowsMultipleSelection: true) { result in
            if case .success(let urls) = result { importer.open(urls) }
        }
        #endif
    }

    private var progress: some View {
        Section {
            Text(importer.total == 0 ? "Reading the lists…".localizedUI : String(format: "%@ of %@ titles".localizedUI, String(importer.done), String(importer.total)))
            ProgressView(value: Double(importer.done), total: Double(max(1, importer.total)))
            Button("Stop") { importer.stop() }
        } header: {
            Text("Importing")
        } footer: {
            Text("You can leave this page. Keep StreamForge open until it is done.")
        }
    }

    @ViewBuilder
    private var found: some View {
        ForEach(importer.lists) { list in
            Section {
                VStack(alignment: .leading, spacing: 10) {
                    Text(["Watchlist", "Watched"].contains(list.name) ? list.name.localizedUI : list.name).font(.headline)
                    Text([list.source, list.count.map { String(format: "%@ titles".localizedUI, String($0)) }].compactMap { $0 }.joined(separator: " · "))
                        .font(.footnote).foregroundStyle(Theme.secondaryText)
                    Picker("Import", selection: Binding(get: { list.target }, set: { importer.setTarget($0, for: list.id) })) {
                        Text("Watchlist").tag(FoundList.Target.watchlist)
                        Text("Watched").tag(FoundList.Target.watched)
                        Text("Skip list").tag(FoundList.Target.skip)
                    }
                    .pickerStyle(.segmented)
                    .labelsHidden()
                }
                .padding(.vertical, 4)
            }
        }
        if importer.lists.contains(where: { $0.target != .skip }) {
            Section { Button("Import") { importer.start() }.fontWeight(.semibold) }
        }
        if let result = importer.result {
            Section("Imported") {
                Text(String(format: "%@ titles added".localizedUI, String(result.added)))
                if result.known > 0 { Text(String(format: "%@ were already there".localizedUI, String(result.known))).foregroundStyle(Theme.secondaryText) }
                if !result.missing.isEmpty {
                    Text(String(format: "%@ not found:".localizedUI, String(result.missing.count))).foregroundStyle(Theme.secondaryText)
                    Text(result.missing.prefix(40).map { e in e.title + (e.year.map { " (\($0))" } ?? "") }.joined(separator: "\n") + (result.missing.count > 40 ? "\n…" : ""))
                        .font(.footnote)
                }
            }
        }
    }
}
