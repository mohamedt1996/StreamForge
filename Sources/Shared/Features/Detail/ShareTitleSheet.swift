import SwiftUI

/// Puts a title on a shared list or asks the sync server's admin for it.
struct ShareTitleSheet: View {
    var item: MediaItem
    @Environment(\.dismiss) private var dismiss
    @State private var ref: PartyItem?
    @State private var message: String?
    @State private var busy = false
    private var extras: ServerExtras { .shared }

    var body: some View {
        NavigationStack {
            List {
                if let message { Text(message).font(.footnote).foregroundStyle(Theme.live) }
                Section {
                    let asked = ref.flatMap { r in extras.requests.first { $0.item.matches(r) } }
                    if let asked, !asked.isDeclined {
                        LabeledContent("You asked for this title", value: asked.statusText)
                    } else {
                        Button { act { try await extras.request($0) } } label: { Label("Ask the admin for this title", systemImage: "hand.raised") }
                        if let asked { Text(asked.statusText).font(.footnote).foregroundStyle(Theme.secondaryText) }
                    }
                }
                Section("Shared lists") {
                    ForEach(extras.lists) { list in
                        let listed = ref.map { list.contains($0) } ?? false
                        Button { act { try await extras.setListed(list, $0, !listed) } } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(list.name)
                                    Text(list.members.joined(separator: ", ")).font(.caption).foregroundStyle(Theme.secondaryText)
                                }
                                Spacer()
                                Image(systemName: listed ? "checkmark.circle.fill" : "plus.circle")
                            }
                        }
                        .accessibilityValue(listed ? "On this list" : "Not on this list")
                    }
                    if extras.lists.isEmpty {
                        Text("Make a shared list on your sync server's web page, under Lists & requests.")
                            .font(.footnote).foregroundStyle(Theme.secondaryText)
                    }
                }
            }
            .disabled(busy || ref == nil)
            .overlay { if ref == nil && message == nil { ProgressView() } }
            .navigationTitle(item.title)
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
        }
        .task {
            await extras.refresh(force: true)
            do { ref = try await extras.reference(item) } catch { message = error.localizedDescription }
        }
    }

    private func act(_ work: @escaping (PartyItem) async throws -> Void) {
        guard let ref else { return }
        busy = true
        message = nil
        Task {
            do { try await work(ref) } catch { message = error.localizedDescription }
            busy = false
        }
    }
}
