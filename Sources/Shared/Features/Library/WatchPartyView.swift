import SwiftUI

/// Joining others who watch the same title, through the sync server.
struct WatchPartyView: View {
    @Environment(AppRouter.self) private var router
    @State private var code = ""
    @State private var busy = false
    @State private var message: String?
    private var party: WatchParty { .shared }

    var body: some View {
        Form {
            if !ServerSync.shared.isSignedIn {
                Section {
                    Text("Watching together goes through your StreamForge sync server. Sign in to it in Settings first.")
                }
            } else if let room = party.room {
                Section("In a room") {
                    LabeledContent("Watching", value: room.item.label)
                    LabeledContent("Code", value: room.code)
                    LabeledContent("People", value: room.people)
                    Button("Open") { router.push(.detail(room.item.mediaItem)) }
                    Button("Leave", role: .destructive) { party.leave() }
                }
                Section { Text("Pick a source for this title and it follows along.").foregroundStyle(Theme.secondaryText) }
            } else {
                Section {
                    TextField("Code, e.g. K7Q-4MX", text: $code)
                        #if os(iOS)
                        .textInputAutocapitalization(.characters)
                        .autocorrectionDisabled()
                        #endif
                    Button(busy ? "Joining…" : "Join") { join() }.disabled(busy || code.trimmed.isEmpty)
                } header: { Text("Join") } footer: {
                    Text("Play, pause and seeking are shared. Start one from the player's settings, then give the others the code. Everyone needs an account on this sync server and their own source for the title. Movies and episodes only.")
                }
            }
            if let note = message ?? party.notice {
                Section { Text(note).font(.footnote).foregroundStyle(Theme.secondaryText) }
            }
        }
        .hiddenListBackground()
        .screenBackground()
        .navigationTitle("Watch Together")
    }

    private func join() {
        busy = true
        message = nil
        Task {
            do {
                let room = try await party.join(code)
                code = ""
                router.push(.detail(room.item.mediaItem))
            } catch {
                message = error.localizedDescription
            }
            busy = false
        }
    }
}
