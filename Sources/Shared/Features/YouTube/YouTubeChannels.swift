#if os(iOS)
import SwiftUI

/// The YouTube channels, playlists and live streams this profile follows: a group of Live TV.
struct YouTubeChannels: View {
    @Environment(LibraryStore.self) private var library
    @Environment(AppRouter.self) private var router
    @State private var adding = false
    private let info = YouTubeInfo.shared

    var body: some View {
        Group {
            if library.youtube.isEmpty {
                EmptyStateView(icon: "play.rectangle.on.rectangle", title: "No YouTube channels yet",
                               message: "Follow a channel, a playlist or a live stream with its link. It then shows here on all your devices.",
                               actionTitle: "Follow a channel") { adding = true }
            } else {
                ScrollView {
                    LazyVStack(spacing: 8) {
                        ForEach(library.youtube) { row($0) }
                        Button { adding = true } label: {
                            Label("Follow a channel", systemImage: "plus").font(.headline).padding(.horizontal, 8).padding(.vertical, 6)
                        }
                        .buttonStyle(.bordered)
                        .padding(.top, 8)
                    }
                    .padding(.horizontal, Theme.gutter)
                    .padding(.vertical, 10)
                }
            }
        }
        .sheet(isPresented: $adding) { YouTubeFollowSheet() }
    }

    private func row(_ follow: YouTubeFollow) -> some View {
        Button { router.push(.youtube(follow)) } label: {
            HStack(spacing: 14) {
                YouTubePicture(url: info.of(follow.id)?.thumbnail).frame(width: 114, height: 64)
                VStack(alignment: .leading, spacing: 3) {
                    Text(info.name(follow)).font(.callout.weight(.semibold)).lineLimit(2).multilineTextAlignment(.leading)
                    Text(kind(follow).localizedUI).font(.footnote).foregroundStyle(Theme.secondaryText)
                }
                Spacer(minLength: 0)
                Menu {
                    unfollow(follow)
                } label: {
                    Image(systemName: "ellipsis").foregroundStyle(Theme.secondaryText).frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .accessibilityLabel("More")
            }
            .padding(.leading, 10)
            .padding(.vertical, 10)
            .background(Theme.surface)
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .hairline(16)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .contextMenu { unfollow(follow) }
        .task(id: follow.id) { await info.load(follow.id) }
    }

    private func unfollow(_ follow: YouTubeFollow) -> some View {
        Button(role: .destructive) { library.followYouTube(follow, false) } label: { Label("Unfollow", systemImage: "person.crop.circle.badge.minus") }
    }

    private func kind(_ follow: YouTubeFollow) -> String {
        switch follow.kind {
        case .channel: return "YouTube channel"
        case .playlist: return "YouTube playlist"
        case .video: return "YouTube video"
        }
    }
}

/// Following something by its link.
struct YouTubeFollowSheet: View {
    @Environment(LibraryStore.self) private var library
    @Environment(\.dismiss) private var dismiss
    @State private var link = ""
    @State private var busy = false
    @State private var problem: String?
    @FocusState private var typing: Bool

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    HStack {
                        TextField("Link, @name or channel ID", text: $link)
                            .textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.URL).submitLabel(.done)
                            .focused($typing)
                            .onSubmit(follow)
                            .onChange(of: link) { problem = nil }
                        PasteButton(payloadType: String.self) { texts in
                            Task { @MainActor in link = texts.first ?? link }
                        }
                        .labelStyle(.iconOnly)
                    }
                    if let problem { Text(problem).font(.footnote).foregroundStyle(Theme.live) }
                } footer: {
                    Text("A channel's ID: open the channel on YouTube's website on a computer, press its description, then Share channel and Copy channel ID. Links to playlists, videos and live streams work as they are.")
                }
                Section {
                    Link("YouTube's terms", destination: URL(string: "https://www.youtube.com/t/terms")!)
                    Link("Google's privacy policy", destination: URL(string: "https://policies.google.com/privacy")!)
                } footer: {
                    Text("Everything plays in YouTube's own player. By following you agree to YouTube's Terms of Service (youtube.com/t/terms).")
                }
            }
            .hiddenListBackground()
            .screenBackground()
            .navigationTitle("Follow on YouTube")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if busy { ProgressView() } else { Button("Follow", action: follow).disabled(link.trimmed.isEmpty) }
                }
            }
            .onAppear { typing = true }
        }
    }

    private func follow() {
        guard !busy, !link.trimmed.isEmpty else { return }
        busy = true
        problem = nil
        Task {
            do {
                library.followYouTube(try await YouTubeInfo.shared.find(link), true)
                dismiss()
            } catch let e as YouTubeInfo.Problem {
                problem = e.errorDescription
            } catch {
                problem = "YouTube didn't answer. Check the internet connection and try again.".localizedUI
            }
            busy = false
        }
    }
}
#endif
