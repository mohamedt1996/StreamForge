#if os(iOS)
import SwiftUI

/// In the remote, under what the TV plays: the way to hear it here in another language.
struct ListenButton: View {
    var p: RemotePlaying
    private var listener: FilmListener { .shared }

    var body: some View {
        NavigationLink { ListenView() } label: {
            HStack(spacing: 12) {
                Image(systemName: "headphones").font(.system(size: 20, weight: .semibold)).foregroundStyle(listener.isOn ? Theme.accent : .white)
                VStack(alignment: .leading, spacing: 2) {
                    Text(listener.choice.map { $0.name } ?? "Hear it in your language".localizedUI).font(.subheadline.weight(.semibold)).lineLimit(1)
                    Text(listener.isOn ? listener.status.text : "On your earphones, while the TV keeps its own sound".localizedUI)
                        .font(.caption).foregroundStyle(Theme.secondaryText).lineLimit(2).multilineTextAlignment(.leading)
                }
                Spacer(minLength: 0)
                Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
            }
            .padding(.horizontal, 14).padding(.vertical, 10)
            .frame(minHeight: 54)
            .background(.white.opacity(0.08), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

extension FilmListener.Choice {
    var name: String { aloud ? language.map(SpokenLanguage.name) ?? "" : track ?? language.map(SpokenLanguage.name) ?? "" }
}

extension FilmListener.Status {
    var text: String {
        switch self {
        case .starting: "Getting in step with the TV…".localizedUI
        case .waiting: "Waiting for the film".localizedUI
        case .playing: "In step with the TV".localizedUI
        case .away: "Looking for the TV…".localizedUI
        case .failed(let why): why.localizedUI
        }
    }
}

/// Picks the language, and keeps the sound in step by ear.
struct ListenView: View {
    private var listener: FilmListener { .shared }
    private var remote: RemotePhone { .shared }

    /// A language whose subtitles this device can read aloud.
    private struct Aloud: Identifiable {
        var id: String
        var name: String { SpokenLanguage.name(id) }
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                if listener.isOn { now }
                if let p = remote.state.player, !p.live {
                    if !remote.state.clock {
                        hint("Update StreamForge on the TV to hear its films here.")
                    } else {
                        if listener.isLoud, !listener.isOn { hint("Connect your earphones first, or everyone hears it.") }
                        soundtracks(p)
                        aloud(p)
                    }
                } else if !listener.isOn {
                    hint("Play a film or an episode on the TV first.")
                }
            }
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
            .padding(.horizontal, 20).padding(.vertical, 12)
        }
        .screenBackground()
        .navigationTitle("Hear it in your language")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            listener.readOutput()
            if let p = remote.state.player, !p.live { listener.look(p) }
        }
        .onChange(of: remote.state.player?.item?.id) { look() }
        .onChange(of: remote.state.player?.episode?.id) { look() }
    }

    private func look() {
        if let p = remote.state.player, !p.live { listener.look(p) }
    }

    // MARK: What is heard now

    private var now: some View {
        VStack(spacing: 14) {
            HStack(spacing: 14) {
                Image(systemName: "headphones").font(.system(size: 24, weight: .semibold)).foregroundStyle(Theme.accent)
                    .frame(width: 52, height: 52).background(.white.opacity(0.08), in: Circle())
                VStack(alignment: .leading, spacing: 3) {
                    Text(listener.choice?.name ?? "").font(.display(20)).lineLimit(2)
                    Text(listener.status.text).font(.subheadline).foregroundStyle(Theme.secondaryText)
                    if listener.isReading { Text("Subtitles read aloud").font(.footnote).foregroundStyle(Theme.accent) }
                }
                Spacer(minLength: 0)
            }
            if listener.kind != nil {
                HStack {
                    step("minus", "Sound earlier", listener.isReading ? -0.5 : -0.05)
                    Spacer()
                    VStack(spacing: 2) {
                        Text(verbatim: amount).font(.headline).monospacedDigit()
                        Text("Timing").font(.caption).foregroundStyle(Theme.secondaryText)
                    }
                    Spacer()
                    step("plus", "Sound later", listener.isReading ? 0.5 : 0.05)
                }
                Text(listener.isReading ? "Tap Sound later when the voice speaks before the actors do." : "Tap Sound later when you hear the words before the lips move. It is kept for these earphones.")
                    .font(.footnote).foregroundStyle(Theme.secondaryText).multilineTextAlignment(.center)
            }
            if listener.others > 0 { Button("Try other subtitles") { listener.tryOther() }.buttonStyle(GlassButtonStyle()) }
            Button("Stop listening") { listener.stop() }.buttonStyle(GlassButtonStyle())
        }
        .padding(16)
        .background(Theme.surface, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
        .hairline(22)
    }

    private var amount: String {
        let v = listener.isReading ? listener.textLater : listener.later
        return (v > 0 ? "+" : v < 0 ? "−" : "") + String(format: listener.isReading ? "%.1f s" : "%.2f s", abs(v))
    }

    private func step(_ icon: String, _ label: String, _ by: Double) -> some View {
        Button { listener.nudge(by) } label: {
            VStack(spacing: 4) {
                Image(systemName: icon).font(.system(size: 18, weight: .semibold)).frame(width: 52, height: 44).background(.white.opacity(0.1), in: Capsule())
                Text(label.localizedUI).font(.caption)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(label.localizedUI))
        .sensoryFeedback(.selection, trigger: listener.isReading ? listener.textLater : listener.later)
    }

    // MARK: Languages

    @ViewBuilder
    private func soundtracks(_ p: RemotePlaying) -> some View {
        if p.shares, !p.audio.isEmpty {
            list("The film's own soundtracks", "The first listener makes the TV pause for a moment.") {
                ForEach(p.audio) { t in
                    let choice = FilmListener.Choice(language: SpokenLanguage.code(t.lang), aloud: false, track: t.name)
                    row(t.name, on: listener.kind == .track(t.id)) { listener.start(choice) }
                }
            }
        } else if !p.buffering {
            hint("The soundtracks of this film can't be played here, but its subtitles can be read aloud.")
        }
    }

    private func languages(_ p: RemotePlaying) -> [Aloud] {
        let inside = p.shares ? p.subtitles.filter(\.text).compactMap { SpokenLanguage.code($0.lang) } : []
        let all = Set(inside + listener.files.compactMap { SpokenLanguage.code($0.lang) }).intersection(listener.voices)
        // The language of this iPhone and the one of the settings first.
        let mine = [SpokenLanguage.code(Locale.preferredLanguages.first), SpokenLanguage.code(AppSettings.shared.values.preferredSubtitleLanguage)]
        return all.map { Aloud(id: $0) }.sorted { a, b in
            let x = mine.contains(a.id), y = mine.contains(b.id)
            return x == y ? a.name.localizedCompare(b.name) == .orderedAscending : x
        }
    }

    @ViewBuilder
    private func aloud(_ p: RemotePlaying) -> some View {
        let all = languages(p)
        if !all.isEmpty {
            list("Subtitles read aloud", "The voices are the iPhone's own. Better ones can be downloaded in the iPhone's Settings, under Accessibility.") {
                ForEach(all) { l in
                    row(l.name, on: listener.isReading && listener.choice?.language == l.id) { listener.start(.init(language: l.id, aloud: true, track: nil)) }
                }
            }
        } else if listener.isLooking {
            HStack(spacing: 10) {
                ProgressView()
                Text("Looking for subtitles…").foregroundStyle(Theme.secondaryText)
            }
        } else {
            hint("There are no subtitles to read aloud for this film. Add a subtitles add-on to StreamForge to get more.")
        }
    }

    private func list<Rows: View>(_ title: String, _ foot: String, @ViewBuilder rows: () -> Rows) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title.localizedUI).font(.footnote.weight(.semibold)).foregroundStyle(Theme.secondaryText)
            VStack(spacing: 0) { rows() }
                .background(Theme.surface, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                .hairline(18)
            Text(foot.localizedUI).font(.footnote).foregroundStyle(Theme.secondaryText)
        }
    }

    private func row(_ name: String, on: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack {
                Text(name).font(.body.weight(on ? .semibold : .regular)).multilineTextAlignment(.leading)
                Spacer()
                if on { Image(systemName: "checkmark").font(.body.weight(.semibold)).foregroundStyle(Theme.accent) }
            }
            .padding(.horizontal, 16).padding(.vertical, 14)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
    }

    private func hint(_ text: String) -> some View {
        Text(text.localizedUI).font(.subheadline).foregroundStyle(Theme.secondaryText)
    }
}
#endif
