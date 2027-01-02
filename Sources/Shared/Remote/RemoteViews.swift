import SwiftUI
import NukeUI

extension View {
    /// The question of a phone on the TV; the remote on the phone. Once, on the root view.
    @MainActor
    func phoneRemote() -> some View { modifier(RemotePresentation()) }

    /// Tells the TV which page this phone shows.
    @ViewBuilder
    func followedByTV(_ tab: AppTab? = nil, _ route: Route? = nil) -> some View {
        #if os(iOS)
        onAppear { RemotePhone.shared.shows(tab ?? AppRouter.shared.tab, route) }
        #else
        self
        #endif
    }
}

private extension String {
    /// "482913" → "482 913"
    var spacedCode: String { count == 6 ? "\(prefix(3)) \(suffix(3))" : self }
}

#if os(tvOS)
private struct RemotePresentation: ViewModifier {
    private var remote: RemoteTV { .shared }

    func body(content: Content) -> some View {
        content.background {
            Color.clear.alert("Use this phone as a remote?", isPresented: Binding(get: { remote.request != nil }, set: { if !$0 { remote.answer(false) } }), presenting: remote.request) { _ in
                // Not on Allow first: a stray press must not let a stranger in.
                Button("Don't allow", role: .cancel) { remote.answer(false) }
                Button("Allow") { remote.answer(true) }
            } message: { request in
                Text(verbatim: "\(request.name)\n\n\(request.code.spacedCode)\n\n\("Allow it only if the phone shows the same number:".localizedUI) \(request.code.spacedCode)")
            }
        }
    }
}

struct RemoteSettingsView: View {
    private var remote: RemoteTV { .shared }

    var body: some View {
        List {
            Section {
                Toggle("Let phones control this TV", isOn: Binding(get: { remote.enabled }, set: { remote.enable($0) }))
            } footer: {
                VStack(alignment: .leading, spacing: 8) {
                    Text("On the phone, open StreamForge and tap the remote on Home. Both need to be on the same Wi-Fi.")
                    if let address = remote.address { Text(String(format: "If the phone doesn't find this TV, enter this address there: %@".localizedUI, address)) }
                }
            }
            .onAppear { remote.readAddress() }
            if !remote.paired.isEmpty {
                Section("Paired") {
                    ForEach(remote.paired) { phone in
                        Button { remote.forget(phone.id) } label: {
                            HStack {
                                Text(phone.name)
                                Spacer()
                                Text("Remove").foregroundStyle(Theme.secondaryText)
                            }
                        }
                    }
                }
            }
        }
        .hiddenListBackground()
        .screenBackground()
        .navigationTitle("Phone as TV remote")
    }
}
#endif

#if os(iOS)
private struct RemotePresentation: ViewModifier {
    private var remote: RemotePhone { .shared }

    func body(content: Content) -> some View {
        content
            .background {
                Color.clear.sheet(isPresented: Binding(get: { remote.isOpen }, set: { remote.isOpen = $0 })) { RemoteSheet() }
            }
            .overlay(alignment: .top) {
                if let note = remote.note {
                    Text(note)
                        .font(.subheadline.weight(.semibold))
                        .padding(.horizontal, 18).padding(.vertical, 12)
                        .background(.ultraThinMaterial, in: Capsule())
                        .padding(.top, 8)
                        .transition(.move(edge: .top).combined(with: .opacity))
                        .task(id: note) {
                            try? await Task.sleep(nanoseconds: 2_500_000_000)
                            if !Task.isCancelled { remote.note = nil }
                        }
                }
            }
            .animation(.spring(duration: 0.35), value: remote.note)
    }
}

/// Seconds, counted on between two messages of the TV.
private func playingPosition(_ p: RemotePlaying, since: Date, now: Date) -> Double {
    let more = p.paused || p.buffering ? 0 : min(3, max(0, now.timeIntervalSince(since)))
    return min(p.position + more, max(p.duration, p.position))
}

/// The TV this phone controls, above the tab bar.
struct RemoteBar: View {
    private var remote: RemotePhone { .shared }

    var body: some View {
        if let tv = remote.connected {
            HStack(spacing: 12) {
                Button { remote.isOpen = true } label: {
                    HStack(spacing: 12) {
                        Image(systemName: FilmListener.shared.isOn ? "headphones" : "tv").font(.system(size: 18, weight: .semibold)).foregroundStyle(Theme.accent)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(remote.state.player?.title ?? tv).font(.subheadline.weight(.semibold)).lineLimit(1)
                            Text(remote.state.player == nil ? "What you pick here plays on the TV".localizedUI : String(format: "Playing on %@".localizedUI, tv))
                                .font(.caption).foregroundStyle(Theme.secondaryText).lineLimit(1)
                        }
                        Spacer(minLength: 8)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                if let p = remote.state.player {
                    Button { remote.act("toggle") } label: {
                        Image(systemName: p.paused ? "play.fill" : "pause.fill").font(.system(size: 20)).frame(width: 44, height: 44)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(p.paused ? "Play" : "Pause")
                } else {
                    Text("Remote").font(.subheadline.weight(.semibold)).foregroundStyle(Theme.accent).accessibilityHidden(true)
                }
            }
            .padding(.leading, 14).padding(.trailing, remote.state.player == nil ? 14 : 4)
            .frame(minHeight: 54)
            .overlay(alignment: .top) {
                if let p = remote.state.player, !p.live, p.duration > 0 {
                    TimelineView(.periodic(from: .now, by: 1)) { context in
                        GeometryReader { box in
                            Theme.accent.frame(width: box.size.width * min(1, playingPosition(p, since: remote.stateAt, now: context.date) / p.duration))
                        }
                        .frame(height: 2)
                    }
                }
            }
            .background(.ultraThinMaterial)
            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
            .hairline(14)
            .padding(.horizontal, 8).padding(.bottom, 6)
        }
    }
}

/// The remote.
struct RemoteSheet: View {
    private var remote: RemotePhone { .shared }

    var body: some View {
        NavigationStack {
            ScrollView {
                Group {
                    if remote.isActive {
                        RemoteControls()
                    } else if let pairing = remote.pairing {
                        PairingSteps(pairing: pairing)
                    } else {
                        TVList()
                    }
                }
                .frame(maxWidth: 520)
                .frame(maxWidth: .infinity)
                .padding(.horizontal, 20).padding(.vertical, 12)
            }
            .screenBackground()
            .navigationTitle(remote.connected ?? "TV remote".localizedUI)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button { remote.isOpen = false } label: { Image(systemName: "chevron.down") }.accessibilityLabel("Close")
                }
            }
        }
        .preferredColorScheme(.dark)
        .onAppear { remote.look(true) }
        .onDisappear {
            remote.look(false)
            if remote.pairing != nil { remote.cancelPairing() }
        }
    }
}

private struct TVList: View {
    private var remote: RemotePhone { .shared }
    @State private var typing = false
    @State private var address = ""
    @Environment(\.openURL) private var openURL

    var body: some View {
        VStack(spacing: 14) {
            Image(systemName: "tv").font(.system(size: 34, weight: .medium)).foregroundStyle(Theme.accent)
                .frame(width: 84, height: 84).background(Theme.surface, in: Circle()).overlay(Circle().strokeBorder(.white.opacity(0.09)))
                .padding(.top, 16)
            Text("Control your TV from here").font(.display(24)).multilineTextAlignment(.center)
            Text("Search and pick anything on this phone and it plays on the TV.").font(.subheadline).foregroundStyle(Theme.secondaryText).multilineTextAlignment(.center)
            if let error = remote.error { Text(error).font(.footnote).foregroundStyle(Theme.gold).multilineTextAlignment(.center) }
            VStack(spacing: 0) {
                ForEach(remote.tvs) { tv in
                    Button { remote.connect(tv) } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(tv.name).font(.headline)
                                Text((remote.connecting == tv.name ? "Connecting…" : remote.isPaired(tv) ? "Ready" : "Tap to pair").localizedUI)
                                    .font(.footnote).foregroundStyle(Theme.secondaryText)
                            }
                            Spacer()
                            if remote.connecting == tv.name { ProgressView() } else { Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary) }
                        }
                        .padding(14)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
                if remote.tvs.isEmpty {
                    HStack(spacing: 10) {
                        ProgressView()
                        Text("Looking for TVs…").foregroundStyle(Theme.secondaryText)
                        Spacer()
                    }
                    .padding(16)
                }
            }
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
            .hairline(18)
            .padding(.top, 8)
            Text("Open StreamForge on the TV. Both need to be on the same Wi-Fi.").font(.footnote).foregroundStyle(Theme.secondaryText).multilineTextAlignment(.center)
            if remote.denied {
                Text("StreamForge can't look for devices on your network. Turn on Local Network for it in the iPhone's Settings.").font(.footnote).foregroundStyle(Theme.gold).multilineTextAlignment(.center)
                Button("Open Settings") { if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) } }.buttonStyle(.bordered)
            }
            if typing {
                TextField("192.168.1.20", text: $address)
                    .keyboardType(.numbersAndPunctuation).autocorrectionDisabled().textInputAutocapitalization(.never).submitLabel(.go)
                    .onSubmit { remote.connect(address: address) }
                    .padding(14).background(Theme.surface, in: RoundedRectangle(cornerRadius: 14, style: .continuous)).hairline(14)
                Text("On the TV, Settings > Phone as TV remote shows it.").font(.footnote).foregroundStyle(Theme.secondaryText).multilineTextAlignment(.center)
                Button("Connect") { remote.connect(address: address) }.buttonStyle(ProminentButtonStyle()).frame(maxWidth: 280)
            } else {
                Button("Enter the TV's address") {
                    address = remote.typed
                    typing = true
                }.buttonStyle(.bordered)
            }
        }
    }
}

private struct PairingSteps: View {
    var pairing: RemotePhone.Pairing

    var body: some View {
        VStack(spacing: 26) {
            Text("Does the TV show this number?").font(.display(24)).multilineTextAlignment(.center).padding(.top, 36)
            Text(verbatim: pairing.code.spacedCode).font(.display(54)).monospacedDigit().accessibilityLabel(Text(verbatim: pairing.code.map(String.init).joined(separator: " ")))
            if pairing.confirmed {
                Text(String(format: "Now choose Allow on %@".localizedUI, pairing.tv.name)).foregroundStyle(Theme.secondaryText).multilineTextAlignment(.center)
            } else {
                Button("Yes, it's the same") { RemotePhone.shared.confirmPairing() }.buttonStyle(ProminentButtonStyle()).frame(maxWidth: 280)
            }
        }
    }
}

/// A key of the remote.
private struct Key: View {
    var icon: String
    var label: String
    var size: CGFloat = 58
    var plain = false
    var action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: icon).font(.system(size: size * (plain ? 0.48 : 0.36), weight: .semibold))
                .frame(width: size, height: size)
                .background { if !plain { Circle().fill(Theme.surface).overlay(Circle().strokeBorder(.white.opacity(0.09))) } }
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(label.localizedUI))
    }
}

private struct RemoteControls: View {
    private var remote: RemotePhone { .shared }
    @State private var presses = 0

    var body: some View {
        VStack(spacing: 22) {
            if let p = remote.state.player { NowOnTV(p: p) }
            if remote.state.arrows { pad }
            HStack {
                Key(icon: "arrow.uturn.backward", label: "Back") { press("back") }
                Spacer()
                Key(icon: "house.fill", label: "Home") { press("home") }
                Spacer()
                Key(icon: "speaker.wave.1.fill", label: "Volume down") { press("volumeBy", -5) }
                Spacer()
                Key(icon: "speaker.wave.3.fill", label: "Volume up") { press("volumeBy", 5) }
            }
            .padding(.horizontal, 8)
            if !remote.state.arrows {
                Text("Apple TV moves its selection only with its own remote. Pick on this phone instead: the TV opens it.")
                    .font(.footnote).foregroundStyle(Theme.secondaryText).multilineTextAlignment(.center)
            }
            VStack(alignment: .leading, spacing: 10) {
                Text("Open on the TV").font(.footnote.weight(.semibold)).foregroundStyle(Theme.secondaryText)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 100), spacing: 8)], spacing: 8) {
                    ForEach([AppTab.home, .live, .movies, .series, .search, .activity, .settings], id: \.self) { tab in
                        chip(tab.title, on: remote.state.player == nil && remote.state.title == nil && remote.state.tab == tab) { remote.open(tab) }
                    }
                    chip("TV Guide", on: false) { remote.open(.live, .guide) }
                }
            }
            FilmShakeCard()
            Toggle("The TV shows the page I open here", isOn: Binding(get: { remote.follow }, set: { remote.follow = $0 }))
                .padding(14)
                .background(Theme.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                .hairline(16)
            Button("Disconnect") { remote.disconnect() }.buttonStyle(GlassButtonStyle()).frame(maxWidth: 220)
        }
        .sensoryFeedback(.impact(weight: .light), trigger: presses)
    }

    private func press(_ what: String, _ value: Double? = nil) {
        presses += 1
        remote.act(what, value)
    }

    private func chip(_ title: String, on: Bool, action: @escaping () -> Void) -> some View {
        Button { presses += 1; action() } label: {
            Text(title.localizedUI).font(.subheadline.weight(on ? .bold : .medium)).lineLimit(1).minimumScaleFactor(0.8)
                .frame(maxWidth: .infinity, minHeight: 40)
                .background(on ? Theme.accent : Theme.surfaceHigh, in: Capsule())
        }
        .buttonStyle(.plain)
    }

    /// Arrows around OK.
    private var pad: some View {
        ZStack {
            Circle().fill(Theme.surface).overlay(Circle().strokeBorder(.white.opacity(0.09)))
            VStack {
                Key(icon: "chevron.up", label: "Up", size: 72, plain: true) { press("up") }
                Spacer()
                Key(icon: "chevron.down", label: "Down", size: 72, plain: true) { press("down") }
            }
            HStack {
                Key(icon: "chevron.left", label: "Left", size: 72, plain: true) { press("left") }
                Spacer()
                Key(icon: "chevron.right", label: "Right", size: 72, plain: true) { press("right") }
            }
            Button { press("ok") } label: {
                Text(verbatim: "OK").font(.display(20)).frame(width: 88, height: 88).background(Theme.surfaceHigh, in: Circle())
            }
            .buttonStyle(.plain)
        }
        .frame(width: 248, height: 248)
        .environment(\.layoutDirection, .leftToRight)
    }
}

/// How much this phone shakes with the film on the TV.
private struct FilmShakeCard: View {
    var body: some View {
        if FilmShaker.isPossible, RemotePhone.shared.state.shake {
            VStack(alignment: .leading, spacing: 10) {
                Label("Feel the film", systemImage: "iphone.radiowaves.left.and.right").font(.subheadline.weight(.semibold))
                FilmShakePicker()
                Text("This phone shakes with the explosions and engines of a film on the TV. Keep StreamForge open on it: the screen stays on, but dark. It uses some battery.")
                    .font(.footnote).foregroundStyle(Theme.secondaryText)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(14)
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            .hairline(16)
        }
    }
}

private struct FilmShakePicker: View {
    private var shaker: FilmShaker { .shared }

    var body: some View {
        Picker("Feel the film", selection: Binding(get: { shaker.strength }, set: { shaker.strength = $0 })) {
            ForEach(FilmShaker.Strength.allCases) { Text($0.title.localizedUI).tag($0) }
        }
        .pickerStyle(.segmented)
        .labelsHidden()
    }
}

private struct NowOnTV: View {
    var p: RemotePlaying
    private var remote: RemotePhone { .shared }
    @State private var dragging: Double?

    var body: some View {
        VStack(spacing: 14) {
            HStack(spacing: 14) {
                if let poster = p.poster {
                    LazyImage(url: poster) { state in
                        if let image = state.image { image.resizable().aspectRatio(contentMode: p.live ? .fit : .fill) } else { Theme.surfaceHigh }
                    }
                    .frame(width: p.live ? 72 : 58, height: p.live ? 48 : 87)
                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                }
                VStack(alignment: .leading, spacing: 4) {
                    Text(p.title).font(.display(20)).lineLimit(2)
                    if let subtitle = p.subtitle { Text(subtitle).font(.subheadline).foregroundStyle(Theme.secondaryText).lineLimit(1) }
                    if p.buffering { Text("Loading…").font(.footnote).foregroundStyle(Theme.accent) }
                }
                Spacer(minLength: 0)
            }
            if !p.live, p.duration > 0 { timeline }
            HStack {
                Key(icon: "backward.end.fill", label: p.live ? "Previous channel" : "From the start", size: 46, plain: true) { remote.act("previous") }
                Spacer()
                Key(icon: "gobackward.10", label: "Back 10 seconds", size: 46, plain: true) { remote.act("seekBy", -10) }
                Spacer()
                Button { remote.act("toggle") } label: {
                    Image(systemName: p.paused ? "play.fill" : "pause.fill").font(.system(size: 26, weight: .bold)).foregroundStyle(Theme.ink)
                        .frame(width: 66, height: 66).background(.white, in: Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(p.paused ? "Play" : "Pause")
                Spacer()
                Key(icon: "goforward.30", label: "Forward 30 seconds", size: 46, plain: true) { remote.act("seekBy", 30) }
                Spacer()
                Key(icon: "forward.end.fill", label: p.live ? "Next channel" : "Next episode", size: 46, plain: true) { remote.act("next") }
                    .disabled(!p.next).opacity(p.next ? 1 : 0.35)
            }
            .environment(\.layoutDirection, .leftToRight)
            if let skip = p.skip { Button(skip.localizedUI) { remote.act("skip") }.buttonStyle(ProminentButtonStyle()).frame(maxWidth: 220) }
            HStack(alignment: .top) {
                if p.audio.count > 1 { tracks("Audio", "waveform", "audio", p.audio, off: false) }
                if !p.subtitles.isEmpty { tracks("Subtitles", "captions.bubble", "subtitle", p.subtitles, off: true) }
                if let item = p.item {
                    Button {
                        remote.isOpen = false
                        let router = AppRouter.shared
                        if router.tab == .live || router.tab == .search { router.tab = .home }
                        router.push(.detail(item))
                    } label: { ActionLabel(title: "Sources", icon: "square.stack.3d.up") }
                }
                Button { remote.act("stop") } label: { ActionLabel(title: "Stop", icon: "stop.fill") }
            }
            .buttonStyle(.plain)
            if !p.live { ListenButton(p: p) }
        }
        .padding(16)
        .background(Theme.surface, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
        .hairline(22)
    }

    private var timeline: some View {
        TimelineView(.periodic(from: .now, by: 0.5)) { context in
            let at = dragging ?? playingPosition(p, since: remote.stateAt, now: context.date)
            VStack(spacing: 4) {
                Slider(value: Binding(get: { min(at, p.duration) }, set: { dragging = $0 }), in: 0...p.duration) { editing in
                    if !editing, let d = dragging {
                        remote.act("seek", d)
                        // Stays there until the TV reports the new position.
                        Task {
                            try? await Task.sleep(nanoseconds: 900_000_000)
                            dragging = nil
                        }
                    }
                }
                .tint(Theme.accent)
                .accessibilityLabel("Position")
                HStack {
                    Text(verbatim: at.clockText)
                    Spacer()
                    Text(verbatim: "-" + max(0, p.duration - at).clockText)
                }
                .font(.caption).monospacedDigit().foregroundStyle(Theme.secondaryText)
            }
        }
        .environment(\.layoutDirection, .leftToRight)
    }

    private func tracks(_ title: String, _ icon: String, _ what: String, _ list: [RemoteTrack], off: Bool) -> some View {
        Menu {
            Picker(title.localizedUI, selection: Binding(get: { list.first(where: \.on)?.id ?? -1 }, set: { remote.act(what, Double($0)) })) {
                if off { Text("Off").tag(-1) }
                ForEach(list) { Text($0.name).tag($0.id) }
            }
        } label: { ActionLabel(title: title, icon: icon) }
    }
}

struct RemoteSettingsView: View {
    private var remote: RemotePhone { .shared }

    var body: some View {
        List {
            Section {
                Button(remote.isActive ? "Open the remote" : "Connect to a TV") { remote.isOpen = true }
                Toggle("The TV shows the page I open here", isOn: Binding(get: { remote.follow }, set: { remote.follow = $0 }))
            } footer: {
                Text("Open StreamForge on the TV, then connect. What you pick on this phone plays there.")
            }
            if FilmShaker.isPossible {
                Section { FilmShakePicker() } header: { Text("Feel the film") } footer: {
                    Text("This phone shakes with the explosions and engines of a film on the TV. Keep StreamForge open on it: the screen stays on, but dark. It uses some battery.")
                }
            }
            if !remote.paired.isEmpty {
                Section("Paired") {
                    ForEach(remote.paired) { tv in
                        HStack {
                            Text(tv.name)
                            Spacer()
                            Button("Remove", role: .destructive) { remote.forget(tv.id) }.buttonStyle(.borderless)
                        }
                    }
                }
            }
        }
        .hiddenListBackground()
        .screenBackground()
        .navigationTitle("Phone as TV remote")
    }
}
#endif
