import SwiftUI

/// What the directory answers to the chosen country, language, genre or name, page by page.
@MainActor
@Observable
final class RadioSearch {
    private(set) var stations: [RadioStation] = []
    private(set) var isLoading = false
    private(set) var failure: String?
    private var query: RadioQuery?
    private var offset = 0
    private var isComplete = false

    func load(_ query: RadioQuery, again: Bool = false) async {
        guard again || query != self.query || failure != nil else { return }
        self.query = query
        stations = []
        offset = 0
        isComplete = false
        await more()
    }

    func more() async {
        guard let query, !isComplete else { return }
        isLoading = true
        failure = nil
        defer { if self.query == query { isLoading = false } }
        do {
            let found = try await RadioDirectory.shared.search(query, offset: offset)
            guard self.query == query, !Task.isCancelled else { return }
            let known = Set(stations.map(\.id))
            stations += found.filter { !known.contains($0.id) }
            offset += RadioDirectory.page
            isComplete = found.count < RadioDirectory.page / 2 // some of a page are left out as doubles
        } catch {
            guard self.query == query else { return }
            // Left before the answer came: the next visit asks again.
            if Task.isCancelled { self.query = nil } else { failure = error.localizedDescription }
        }
    }
}

struct RadioView: View {
    private enum Source: Hashable { case favorites, recent, playlists, world }

    @Environment(LibraryStore.self) private var library
    @Environment(DispatcharrStore.self) private var store
    @State private var source: Source?
    @State private var name = ""
    @State private var search = RadioSearch()
    @State private var language: RadioGroup?
    @State private var genre: RadioGroup?
    @State private var picking: RadioDirectory.Kind?
    /// Starts with the country the device is set to; empty: all of them.
    @AppStorage("radio.country") private var country = Locale.current.region?.identifier ?? ""

    private var words: String { name.trimmed }
    private var favorites: [RadioStation] { library.favoriteRadio }
    private var playlists: [RadioStation] { store.channels.filter(\.isRadio).map(RadioStation.init) }
    private var shown: Source { source ?? (favorites.isEmpty ? .world : .favorites) }

    /// A name is looked for everywhere, with the chosen country's stations first.
    private var query: RadioQuery {
        words.isEmpty ? RadioQuery(country: country.nilIfEmpty, language: language?.id, genre: genre?.id) : RadioQuery(name: words)
    }
    private var found: [RadioStation] {
        guard !words.isEmpty, !country.isEmpty else { return search.stations }
        return search.stations.filter { $0.country == country } + search.stations.filter { $0.country != country }
    }
    private var isWorld: Bool { shown == .world || !words.isEmpty }

    private var list: [RadioStation] {
        if !words.isEmpty {
            let own = (favorites + playlists).filter { $0.name.localizedCaseInsensitiveContains(words) }
            let known = Set(own.map(\.id))
            return own.filter { $0.channelID != nil } + found.filter { !known.contains($0.id) || own.contains($0) }
        }
        switch shown {
        case .favorites: return favorites
        case .recent: return library.recentStations
        case .playlists: return playlists
        case .world: return found
        }
    }

    var body: some View {
        let list = self.list
        ScrollView {
            LazyVStack(alignment: .leading, spacing: spacing) {
                #if os(tvOS)
                HStack(spacing: 24) {
                    TextField("Search stations", text: $name).frame(maxWidth: 600)
                    RadioPanel()
                }
                .focusSection()
                #endif
                if words.isEmpty { choices }
                ForEach(list) { station in
                    RadioRow(station: station, list: list)
                        .onAppear { if isWorld, station.id == list.last?.id, !search.isLoading { Task { await search.more() } } }
                }
                if isWorld { footer(isEmpty: list.isEmpty) } else if list.isEmpty {
                    EmptyStateView(icon: "radio", title: shown == .favorites ? "No favorites yet" : "Nothing here",
                                   message: "Tap the star next to a station to keep it here.")
                }
            }
            .padding(.horizontal, Theme.gutter)
            .padding(.vertical, 10)
        }
        .screenBackground()
        .navigationTitle("Radio")
        // Decided once: the first star must not take the person away from the list.
        .onAppear { if source == nil { source = shown } }
        #if os(iOS)
        .searchable(text: $name, prompt: "Search stations")
        #endif
        .task(id: isWorld ? query : nil) {
            guard isWorld else { return }
            // Not for every letter.
            if !words.isEmpty { try? await Task.sleep(nanoseconds: 450_000_000) }
            if !Task.isCancelled { await search.load(query) }
        }
        .sheet(item: $picking) { kind in
            RadioPicker(kind: kind, chosen: chosen(kind)) { pick in
                switch kind {
                case .countries: country = pick?.id ?? ""
                case .languages: language = pick
                case .tags: genre = pick
                }
                source = .world
            }
        }
    }

    @ViewBuilder
    private func footer(isEmpty: Bool) -> some View {
        if search.isLoading {
            ProgressView().frame(maxWidth: .infinity).padding(.vertical, 24)
        } else if let failure = search.failure {
            EmptyStateView(icon: "wifi.exclamationmark", title: "Couldn't load stations", message: failure, actionTitle: "Retry") { Task { await search.load(query, again: true) } }
        } else if isEmpty {
            EmptyStateView(icon: "radio", title: "No stations found", message: "Try another name, or fewer filters.")
        } else {
            Text("Stations from radio-browser.info, a free public directory.").font(.caption).foregroundStyle(Theme.secondaryText)
                .frame(maxWidth: .infinity).padding(.vertical, 12)
        }
    }

    private func chosen(_ kind: RadioDirectory.Kind) -> String? {
        switch kind {
        case .countries: country.nilIfEmpty
        case .languages: language?.id
        case .tags: genre?.id
        }
    }

    private var choices: some View {
        VStack(alignment: .leading, spacing: 10) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: chipSpacing) {
                    chip("Favorites", "star.fill", .favorites)
                    chip("Recent", "clock", .recent)
                    if store.channels.contains(where: \.isRadio) { chip("My playlists", "music.note.list", .playlists) }
                    chip("All stations", "globe", .world)
                }
                .padding(chipRoom)
            }
            if shown == .world {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: chipSpacing) {
                        pick(.countries, country.isEmpty ? nil : Locale.current.localizedString(forRegionCode: country) ?? country, "Country")
                        pick(.tags, genre?.name, "Genre")
                        pick(.languages, language?.name, "Language")
                    }
                    .padding(chipRoom)
                }
            }
        }
        #if os(tvOS)
        .focusSection()
        #endif
    }

    private func chip(_ title: String, _ icon: String, _ value: Source) -> some View {
        let on = shown == value
        return Button { source = value } label: { capsule(Label(title.localizedUI, systemImage: icon).labelStyle(.titleAndIcon), on) }
            .radioChipStyle()
            .accessibilityAddTraits(on ? .isSelected : [])
    }

    /// Opens the choice; once something is chosen, it shows that instead of its own name.
    private func pick(_ kind: RadioDirectory.Kind, _ value: String?, _ title: String) -> some View {
        Button { picking = kind } label: {
            capsule(HStack(spacing: 6) {
                Text(value ?? title.localizedUI)
                Image(systemName: "chevron.down").font(.caption2.weight(.bold)).opacity(0.7)
            }, value != nil)
        }
        .radioChipStyle()
        .accessibilityLabel(title.localizedUI)
        .accessibilityValue(value ?? "")
    }

    private func capsule(_ label: some View, _ on: Bool) -> some View {
        label.font(.subheadline.weight(on ? .bold : .medium)).lineLimit(1)
            .padding(.horizontal, 14).padding(.vertical, 10)
            .background(on ? AnyShapeStyle(Theme.accentGradient) : AnyShapeStyle(Theme.surface), in: Capsule())
    }

    #if os(tvOS)
    private let spacing = 20.0, chipSpacing = 20.0, chipRoom = 14.0
    #else
    private let spacing = 8.0, chipSpacing = 8.0, chipRoom = 0.0
    #endif
}

extension RadioDirectory.Kind: Identifiable { var id: String { rawValue } }

private extension View {
    @ViewBuilder func radioChipStyle() -> some View {
        #if os(tvOS)
        buttonStyle(.card)
        #else
        buttonStyle(.plain)
        #endif
    }
}

/// One of the directory's countries, languages or genres, those with the most stations first.
private struct RadioPicker: View {
    var kind: RadioDirectory.Kind
    var chosen: String?
    var onPick: (RadioGroup?) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var groups: [RadioGroup] = []
    @State private var failure: String?
    @State private var words = ""

    var body: some View {
        NavigationStack {
            List {
                if words.isEmpty { row(nil, "All".localizedUI, nil) }
                ForEach(words.isEmpty ? groups : groups.filter { $0.name.localizedCaseInsensitiveContains(words) || $0.id.localizedCaseInsensitiveContains(words) }) { row($0, $0.name, $0.count) }
                if let failure { Text(failure).foregroundStyle(Theme.secondaryText) } else if groups.isEmpty { ProgressView().frame(maxWidth: .infinity) }
            }
            .navigationTitle((kind == .countries ? "Country" : kind == .languages ? "Language" : "Genre").localizedUI)
            #if os(iOS)
            .searchable(text: $words, placement: .navigationBarDrawer(displayMode: .always))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
            #endif
        }
        .preferredColorScheme(.dark)
        .task {
            do { groups = try await RadioDirectory.shared.list(kind) } catch { failure = error.localizedDescription }
        }
    }

    private func row(_ group: RadioGroup?, _ name: String, _ count: Int?) -> some View {
        Button { onPick(group); dismiss() } label: {
            HStack {
                Text(verbatim: name)
                Spacer()
                if let count { Text(count, format: .number).foregroundStyle(Theme.secondaryText) }
                if group?.id == chosen { Image(systemName: "checkmark").foregroundStyle(Theme.accent) }
            }
            .contentShape(Rectangle())
        }
        #if os(iOS)
        .buttonStyle(.plain)
        #endif
    }
}

struct RadioRow: View {
    var station: RadioStation
    var list: [RadioStation]
    @Environment(LibraryStore.self) private var library
    private var radio: RadioPlayer { .shared }

    var body: some View {
        let isOn = radio.station?.id == station.id
        let isFavorite = library.isFavorite(station)
        HStack(spacing: 10) {
            Button { isOn ? radio.toggle() : radio.play(station, in: list) } label: {
                HStack(spacing: 14) {
                    ChannelLogo(url: station.pictureURL, name: station.name, size: logo, symbol: "radio")
                    VStack(alignment: .leading, spacing: 3) {
                        Text(verbatim: station.name).font(.callout.weight(.semibold)).lineLimit(1).foregroundStyle(isOn ? Theme.accent : .white)
                        let line = isOn ? radio.errorText ?? radio.song ?? station.detail : station.detail
                        if !line.isEmpty { Text(verbatim: line).font(.footnote).foregroundStyle(Theme.secondaryText).lineLimit(1) }
                    }
                    Spacer(minLength: 0)
                    if isOn { RadioSign() }
                }
                .padding(12)
                .contentShape(Rectangle())
            }
            #if os(tvOS)
            .buttonStyle(.card)
            .contextMenu { star(isFavorite) }
            #else
            .buttonStyle(.plain)
            #endif
            star(isFavorite).labelStyle(.iconOnly)
                #if os(iOS)
                .buttonStyle(.plain)
                .foregroundStyle(isFavorite ? Theme.gold : Theme.secondaryText)
                .frame(width: 44, height: 44)
                #endif
        }
        #if os(iOS)
        .padding(.trailing, 6)
        .background(Theme.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .hairline(16)
        #else
        .focusSection()
        #endif
    }

    private func star(_ on: Bool) -> some View {
        Button { library.toggleFavorite(station) } label: {
            Label((on ? "Remove from favorites" : "Add to favorites").localizedUI, systemImage: on ? "star.fill" : "star")
        }
    }

    #if os(tvOS)
    private let logo = 72.0
    #else
    private let logo = 48.0
    #endif
}

/// A station on Home.
struct RadioTile: View {
    var station: RadioStation
    var list: [RadioStation]
    private var radio: RadioPlayer { .shared }

    var body: some View {
        let isOn = radio.station?.id == station.id
        Button { isOn ? radio.toggle() : radio.play(station, in: list) } label: {
            VStack(spacing: 10) {
                ChannelLogo(url: station.pictureURL, name: station.name, size: size, symbol: "radio")
                    .overlay(alignment: .bottomTrailing) { if isOn { RadioSign().padding(6).background(Theme.background, in: Circle()).padding(6) } }
                Text(verbatim: station.name).font(.footnote.weight(.semibold)).lineLimit(1).foregroundStyle(isOn ? Theme.accent : .white)
            }
            .frame(width: size)
        }
        .cardButtonStyle()
    }

    #if os(tvOS)
    private let size = 200.0
    #else
    private let size = 104.0
    #endif
}

/// Whether the station is heard, waited for or paused.
private struct RadioSign: View {
    private var radio: RadioPlayer { .shared }
    var body: some View {
        if radio.isWaiting { ProgressView().controlSize(.small) } else {
            Image(systemName: radio.errorText != nil ? "exclamationmark.triangle" : radio.isPaused ? "play.fill" : "waveform")
                .foregroundStyle(radio.errorText != nil ? Theme.live : Theme.accent)
                .accessibilityLabel(radio.isPlaying ? "Playing" : "Paused")
        }
    }
}

/// Play and pause, and the stations around it in the list it was picked from.
struct RadioButtons: View {
    var size: CGFloat = 20
    var steps = true
    private var radio: RadioPlayer { .shared }

    var body: some View {
        HStack(spacing: size * 0.6) {
            if steps, radio.hasNext { key("backward.fill", "Previous station", radio.previous) }
            key(radio.isPlaying ? "pause.fill" : "play.fill", radio.isPlaying ? "Pause" : "Play", radio.toggle)
            if steps, radio.hasNext { key("forward.fill", "Next station", radio.next) }
        }
        // The arrows mean back and forth in the list, whatever the language.
        .environment(\.layoutDirection, .leftToRight)
    }

    private func key(_ icon: String, _ label: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon).font(.system(size: size))
                #if os(iOS)
                .frame(width: max(44, size * 2), height: max(44, size * 2)).contentShape(Rectangle())
                #endif
        }
        .accessibilityLabel(label.localizedUI)
        #if os(iOS)
        .buttonStyle(.plain)
        #endif
    }
}

#if os(tvOS)
/// What plays, at the top of the radio page.
private struct RadioPanel: View {
    private var radio: RadioPlayer { .shared }
    var body: some View {
        if let station = radio.station {
            HStack(spacing: 20) {
                ChannelLogo(url: station.pictureURL, name: station.name, size: 80, symbol: "radio")
                VStack(alignment: .leading, spacing: 4) {
                    Text(verbatim: station.name).font(.headline).lineLimit(1)
                    Text(verbatim: radio.errorText ?? radio.song ?? station.detail).font(.footnote).foregroundStyle(Theme.secondaryText).lineLimit(2)
                }
                Spacer(minLength: 0)
                RadioButtons(size: 26)
            }
        } else {
            Spacer(minLength: 0)
        }
    }
}
#endif

#if os(iOS)
/// The station that plays, above the tab bar on every page.
struct RadioBar: View {
    private var radio: RadioPlayer { .shared }
    @State private var isOpen = false

    var body: some View {
        if let station = radio.station {
            HStack(spacing: 4) {
                Button { isOpen = true } label: {
                    HStack(spacing: 12) {
                        ChannelLogo(url: station.pictureURL, name: station.name, size: 38, symbol: "radio")
                        VStack(alignment: .leading, spacing: 2) {
                            Text(verbatim: station.name).font(.subheadline.weight(.semibold)).lineLimit(1)
                            Text(verbatim: radio.errorText ?? radio.song ?? "Radio".localizedUI).font(.caption).foregroundStyle(Theme.secondaryText).lineLimit(1)
                        }
                        Spacer(minLength: 8)
                        if radio.isWaiting { ProgressView().controlSize(.small) }
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                RadioButtons(steps: false)
                Button { radio.stop() } label: { Image(systemName: "xmark").font(.system(size: 15, weight: .semibold)).frame(width: 40, height: 44).contentShape(Rectangle()) }
                    .buttonStyle(.plain)
                    .foregroundStyle(Theme.secondaryText)
                    .accessibilityLabel("Stop the radio")
            }
            .padding(.leading, 10).padding(.trailing, 4)
            .frame(minHeight: 54)
            .background(.ultraThinMaterial)
            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
            .hairline(14)
            .padding(.horizontal, 8).padding(.bottom, 6)
            .sheet(isPresented: $isOpen) { RadioSheet() }
        }
    }
}

private struct RadioSheet: View {
    private var radio: RadioPlayer { .shared }
    private var library: LibraryStore { .shared }
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 22) {
            if let station = radio.station {
                if let artwork = radio.artwork {
                    Image(uiImage: artwork).resizable().aspectRatio(1, contentMode: .fit).frame(maxWidth: 280)
                        .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous)).hairline(24)
                        .accessibilityHidden(true)
                }
                VStack(spacing: 6) {
                    Text(verbatim: station.name).font(.title2.weight(.bold)).multilineTextAlignment(.center).lineLimit(2)
                    if let line = radio.errorText ?? radio.song { Text(verbatim: line).font(.subheadline).multilineTextAlignment(.center).lineLimit(3) }
                    Text(verbatim: station.detail).font(.footnote).foregroundStyle(Theme.secondaryText).lineLimit(1)
                }
                RadioButtons(size: 32)
                HStack(spacing: 36) {
                    let on = library.isFavorite(station)
                    Button { library.toggleFavorite(station) } label: {
                        Image(systemName: on ? "star.fill" : "star").font(.system(size: 22)).foregroundStyle(on ? Theme.gold : .white).frame(width: 44, height: 44)
                    }
                    .accessibilityLabel((on ? "Remove from favorites" : "Add to favorites").localizedUI)
                    RoutePickerButton().frame(width: 44, height: 44).accessibilityLabel("AirPlay")
                }
                .buttonStyle(.plain)
            }
        }
        .padding(28)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Theme.background)
        .preferredColorScheme(.dark)
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .onChange(of: radio.station == nil) { _, gone in if gone { dismiss() } }
    }
}
#endif
