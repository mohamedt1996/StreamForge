import SwiftUI

struct SourceSheetContext: Identifiable {
    let id = UUID()
    var item: MediaItem
    var episode: EpisodeRef?
    var upcoming: [EpisodeRef]
}

/// Every source for a title or episode, the app's own pick first. A full page with filters and details on Apple TV.
/// The player opens it too: with `playing` (the source on screen), `onPick` and `onClose`.
struct SourcesSheet: View {
    var context: SourceSheetContext
    var playing: PlaybackSource?
    var onPick: ((PlaybackSource) -> Void)?
    var onClose: (() -> Void)?
    @Environment(PlayerCoordinator.self) private var player
    @Environment(AppSettings.self) private var settings
    @Environment(\.dismiss) private var dismiss
    @State private var model: SourcesModel?
    @State private var addonFilter: String?
    @State private var qualityFilter: String?
    @State private var showWeak = false
    #if os(tvOS)
    @FocusState private var focusedID: String?
    @State private var lastFocusedID: String?
    @State private var remoteUsed = false
    #endif

    private var choices: SourceChoices { .shared }
    private var titleText: String { context.episode.map { "\(context.item.title) · \($0.code)" } ?? context.item.title }

    var body: some View {
        page
            .task {
                let m = SourcesModel(item: context.item, episode: context.episode)
                model = m
                await m.load()
            }
    }

    // MARK: What to show

    private struct Shelf {
        var qualities: [(name: String, count: Int)]
        var addons: [(name: String, count: Int)]
        var total: Int
        var good: [SourceGroup]
        var weak: [SourceGroup]
        var hidden: Int
    }

    private func shelf(_ model: SourcesModel) -> Shelf {
        let hidden = choices.hidden(context.item, context.episode)
        let all = SourceRules.group(model.sorted.filter { source in
            // The player can't open what plays in another app.
            if onPick != nil, case .external = source.kind { return false }
            return true
        })
        let shown = all.filter { !hidden.contains($0.source.signature) }
        let filtered = shown.filter { (qualityFilter == nil || $0.source.resolutionLabel == qualityFilter) && (addonFilter == nil || $0.addons.contains(addonFilter ?? "")) }
        let keep = Set([playing?.signature, choices.last(context.item, context.episode)?.signature].compactMap { $0 })
        let parts = SourceRules.shelve(filtered, keep: keep) { model.estimate($0)?.mayBuffer == true }
        let qualities = Dictionary(grouping: shown.map(\.source).filter { $0.resolution > 0 }, by: \.resolutionLabel)
            .sorted { ($0.value.first?.resolution ?? 0) > ($1.value.first?.resolution ?? 0) }
        let addons = Dictionary(grouping: shown.flatMap(\.addons), by: { $0 }).sorted { $0.key < $1.key }
        return Shelf(qualities: qualities.map { ($0.key, $0.value.count) }, addons: addons.map { ($0.key, $0.value.count) }, total: shown.count,
                     good: parts.good, weak: parts.weak, hidden: all.count - shown.count)
    }

    private func note(_ source: PlaybackSource) -> String? {
        if source.signature == playing?.signature { return "Playing" }
        return source.signature == choices.last(context.item, context.episode)?.signature ? "Played last" : nil
    }

    @ViewBuilder
    private func rows(_ model: SourcesModel, _ shelf: Shelf) -> some View {
        if model.isLoading {
            HStack(spacing: 10) {
                ProgressView()
                Text("Still searching…").font(.footnote).foregroundStyle(Theme.secondaryText)
            }
        }
        if shelf.good.isEmpty {
            if model.isLoading {
                SourcePlaceholders()
            } else {
                EmptyStateView(icon: "antenna.radiowaves.left.and.right.slash", title: "No sources",
                               message: "None of your addons returned a stream for this title. Install more stream addons in Settings → Addons.")
            }
        }
        LazyVStack(alignment: .leading, spacing: SourceMetrics.spacing) {
            if let first = shelf.good.first {
                heading(settings.values.streamSort == .fastest ? "Fastest start" : settings.values.streamSort == .quality ? "Best match" : nil)
                row(first, model, best: true)
                #if os(iOS)
                if shelf.good.count > 1 { heading("More sources") }
                #endif
            }
            ForEach(shelf.good.dropFirst()) { row($0, model, best: false) }
            if !shelf.weak.isEmpty {
                menuAction(showWeak ? "Show fewer".localizedUI : String(format: "Show %lld more that may stall".localizedUI, shelf.weak.count)) { showWeak.toggle() }
                if showWeak { ForEach(shelf.weak) { row($0, model, best: false) } }
            }
            if shelf.hidden > 0 {
                menuAction(String(format: "Show %lld hidden".localizedUI, shelf.hidden)) { choices.showHidden(context.item, context.episode) }
            }
        }
    }

    private func row(_ g: SourceGroup, _ model: SourcesModel, best: Bool) -> some View {
        SourceRow(source: g.source, estimate: model.estimate(g.source), best: best, addons: g.addons, note: note(g.source)) { start(g.source) }
            #if os(tvOS)
            .focused($focusedID, equals: g.id)
            #endif
            .contextMenu {
                Section(g.source.filename ?? g.source.title) {
                    Button { start(g.source) } label: { Label("Play", systemImage: "play.fill") }
                    if onPick == nil {
                        Button { start(g.source, at: 0) } label: { Label("Play from the start", systemImage: "backward.end.fill") }
                        #if os(iOS)
                        if DownloadManager.canDownload(g.source) {
                            Button {
                                DownloadManager.shared.start(item: context.item, episode: context.episode, source: g.source)
                                close()
                            } label: { Label("Download", systemImage: "arrow.down.circle") }
                        }
                        #endif
                    }
                    Button { choices.hide(g.source, item: context.item, episode: context.episode) } label: { Label("Hide this source", systemImage: "eye.slash") }
                }
            }
    }

    private func menuAction(_ title: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title).font(.subheadline.weight(.semibold)).padding(SourceMetrics.padding).frame(maxWidth: .infinity)
        }
        .buttonStyle(SourceButtonStyle(shape: RoundedRectangle(cornerRadius: 14, style: .continuous), fill: Theme.surfaceHigh, edge: .clear))
    }

    @ViewBuilder
    private func heading(_ title: String?) -> some View {
        if let title {
            Text(title.localizedUI).font(.footnote.weight(.semibold)).foregroundStyle(Theme.secondaryText)
                .padding(.top, 6).accessibilityAddTraits(.isHeader)
        }
    }

    private var sortPicker: some View {
        Picker("Sort", selection: Binding(get: { settings.values.streamSort }, set: { settings.values.streamSort = $0 })) {
            ForEach(StreamSort.allCases) { Text($0.label.localizedUI).tag($0) }
        }
        .pickerStyle(.menu)
    }

    private func start(_ source: PlaybackSource, at position: Double? = nil) {
        close()
        if let onPick {
            onPick(source)
        } else {
            player.play(PlaybackRequest(item: context.item, episode: context.episode, source: source, startPosition: position, upcoming: context.upcoming))
        }
    }

    private func close() {
        if let onClose { onClose() } else { dismiss() }
    }

    // MARK: iPhone and iPad

    #if os(iOS)
    private var page: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: SourceMetrics.spacing) {
                    header
                    if let model {
                        let shelf = shelf(model)
                        filters(shelf)
                        rows(model, shelf)
                    } else {
                        SourcePlaceholders()
                    }
                }
                .frame(maxWidth: SourceMetrics.maxWidth, alignment: .leading)
                .padding(Theme.gutter)
                .frame(maxWidth: .infinity)
            }
            .ambientBackground(context.item.backdrop ?? context.item.poster)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close") { close() } }
                ToolbarItem(placement: .primaryAction) {
                    Menu {
                        sortPicker
                        Section("Preferences") { SourcePreferencePickers() }
                    } label: { Image(systemName: "slider.horizontal.3").accessibilityLabel(Text("Preferences")) }
                }
            }
        }
    }

    private var header: some View {
        HStack(spacing: 14) {
            RemoteImage(url: context.item.poster, size: SourceMetrics.poster)
                .frame(width: SourceMetrics.poster.width, height: SourceMetrics.poster.height)
                .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
                .hairline(9)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 3) {
                Text("Choose a source").font(.display(24)).accessibilityAddTraits(.isHeader)
                Text(titleText).font(.subheadline).foregroundStyle(Theme.secondaryText).lineLimit(1)
            }
        }
        .padding(.bottom, 4)
    }

    @ViewBuilder
    private func filters(_ shelf: Shelf) -> some View {
        if shelf.addons.count > 1 || shelf.qualities.count > 1 {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: SourceMetrics.spacing) {
                    SourceChip(title: "All".localizedUI, count: shelf.total, active: addonFilter == nil && qualityFilter == nil) { addonFilter = nil; qualityFilter = nil }
                    if shelf.qualities.count > 1 {
                        ForEach(shelf.qualities, id: \.name) { q in
                            SourceChip(title: q.name, count: q.count, active: qualityFilter == q.name) { qualityFilter = qualityFilter == q.name ? nil : q.name }
                        }
                    }
                    if shelf.addons.count > 1 {
                        ForEach(shelf.addons, id: \.name) { a in
                            SourceChip(title: a.name, count: a.count, active: addonFilter == a.name) { addonFilter = addonFilter == a.name ? nil : a.name }
                        }
                    }
                }
                .padding(.vertical, 2)
            }
            .scrollClipDisabled()
        }
    }
    #endif

    // MARK: Apple TV

    #if os(tvOS)
    /// Filters on the left, the list in the middle, everything about the focused source on the right.
    private var page: some View {
        let shelf = model.map { self.shelf($0) }
        let best = shelf?.good.first
        return HStack(alignment: .top, spacing: 44) {
            ScrollView {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Choose a source").font(.display(46)).accessibilityAddTraits(.isHeader)
                    Text(titleText).font(.subheadline).foregroundStyle(Theme.secondaryText).lineLimit(2).padding(.bottom, 18)
                    if let shelf { filters(shelf) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.vertical, 60)
                .padding(.horizontal, 8)
            }
            .frame(width: 390)
            .focusSection()
            ScrollView {
                VStack(alignment: .leading, spacing: SourceMetrics.spacing) {
                    if let model, let shelf { rows(model, shelf) } else { SourcePlaceholders() }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.vertical, 60)
                .padding(.horizontal, 14)
            }
            .focusSection()
            Group {
                if let model, let shelf, let shown = (shelf.good + shelf.weak).first(where: { $0.id == lastFocusedID }) ?? best {
                    SourceDetails(group: shown, estimate: model.estimate(shown.source))
                }
            }
            .frame(width: 440)
            .padding(.top, 60)
        }
        .padding(.horizontal, 80)
        .ignoresSafeArea()
        .ambientBackground(context.item.backdrop ?? context.item.poster)
        // A click plays the best match at once: focus follows it while sources come in, until the remote is used.
        .onChange(of: best?.id, initial: true) { _, id in
            if !remoteUsed, let id { focusedID = id }
        }
        .onChange(of: focusedID) { old, id in
            if let id { lastFocusedID = id }
            if old != nil, id != best?.id { remoteUsed = true }
        }
    }

    @ViewBuilder
    private func filters(_ shelf: Shelf) -> some View {
        filter("All sources", count: nil, active: addonFilter == nil && qualityFilter == nil) { addonFilter = nil; qualityFilter = nil }
        if shelf.qualities.count > 1 {
            ForEach(shelf.qualities, id: \.name) { q in
                filter(q.name, count: q.count, active: qualityFilter == q.name) { qualityFilter = qualityFilter == q.name ? nil : q.name }
            }
        }
        if shelf.addons.count > 1 {
            Color.clear.frame(height: 10)
            ForEach(shelf.addons, id: \.name) { a in
                filter(a.name, count: a.count, active: addonFilter == a.name) { addonFilter = addonFilter == a.name ? nil : a.name }
            }
        }
        Color.clear.frame(height: 10)
        Menu {
            sortPicker
            SourcePreferencePickers()
        } label: { Text("Preferences").font(.subheadline.weight(.medium)) }
    }

    private func filter(_ title: String, count: Int?, active: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack {
                Text(title.localizedUI).fontWeight(active ? .bold : .medium).lineLimit(1)
                Spacer(minLength: 8)
                if let count { Text(verbatim: count.formatted()).opacity(0.65) }
            }
            .font(.subheadline)
            .padding(.horizontal, 20).padding(.vertical, 13)
        }
        .buttonStyle(SourceButtonStyle(shape: RoundedRectangle(cornerRadius: 14, style: .continuous), fill: active ? Theme.accent.opacity(0.55) : .clear, edge: .clear))
        .accessibilityAddTraits(active ? .isSelected : [])
    }
    #endif
}

/// Also in Settings.
struct SourcePreferencePickers: View {
    var body: some View {
        @Bindable var choices = SourceChoices.shared
        Picker("Favourite quality", selection: $choices.preferences.quality) {
            Text("Best available").tag(0)
            Text(verbatim: "4K").tag(2160); Text(verbatim: "1080p").tag(1080); Text(verbatim: "720p").tag(720)
        }
        .pickerStyle(.menu)
        Picker("Largest file", selection: $choices.preferences.maxSizeGB) {
            Text("No limit").tag(0)
            ForEach([2, 5, 10, 20, 40], id: \.self) { Text(verbatim: "\($0) GB").tag($0) }
        }
        .pickerStyle(.menu)
        Picker("Language", selection: $choices.preferences.language) {
            Text("Any").tag("")
            ForEach(PlaybackSource.languageChoices, id: \.self) { code in
                Text(verbatim: (Locale.current.localizedString(forLanguageCode: code) ?? code).capitalized).tag(code)
            }
        }
        .pickerStyle(.menu)
    }
}

#if os(tvOS)
/// Everything known about one source, in words.
private struct SourceDetails: View {
    var group: SourceGroup
    var estimate: StartEstimator.Estimate?

    var body: some View {
        let source = group.source
        VStack(alignment: .leading, spacing: 16) {
            Text(verbatim: source.filename ?? source.title).font(.caption.weight(.semibold)).lineLimit(6)
            if !source.languages.isEmpty {
                fact("Languages", source.languages.map { Locale.current.localizedString(forLanguageCode: $0) ?? $0 }.joined(separator: ", "))
            }
            let picture = [source.originLabel, source.codecLabel, source.pictureLabel.map { $0 == "DV" ? "Dolby Vision" : $0 }].compactMap { $0 }
            if !picture.isEmpty { fact("Picture", picture.joined(separator: " · ")) }
            if let sound = source.soundLabel { fact("Sound", sound) }
            fact("Offered by", (group.addons + [source.siteLabel].compactMap { $0 }).joined(separator: ", "))
            if let estimate { speed(estimate) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(26)
        .background(Theme.surface, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
        .hairline(22)
        .accessibilityElement(children: .combine)
    }

    private func fact(_ name: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(name.localizedUI).font(.caption2).foregroundStyle(Theme.secondaryText)
            Text(verbatim: value).font(.caption).lineLimit(2)
        }
    }

    private func speed(_ e: StartEstimator.Estimate) -> some View {
        let color: Color = e.mayBuffer ? .red : .green
        // A full bar is the speed the file needs, or more.
        let share = min(max(e.expectedSpeed / max(e.bitrate, 1), 0.04), 1)
        return VStack(alignment: .leading, spacing: 8) {
            Text("Speed").font(.caption2).foregroundStyle(Theme.secondaryText)
            Capsule().fill(Theme.surfaceHigh).frame(height: 8)
                .overlay(alignment: .leading) {
                    GeometryReader { geo in Capsule().fill(color).frame(width: geo.size.width * share) }
                }
            Text(verbatim: String(format: "Needs %@/s, about %@/s expected".localizedUI, Int64(e.bitrate).byteText, Int64(e.expectedSpeed).byteText))
                .font(.caption2).foregroundStyle(color)
        }
    }
}
#endif

private enum SourceMetrics {
    #if os(tvOS)
    static let tile = CGSize(width: 116, height: 84)
    static let spacing: CGFloat = 12
    static let padding: CGFloat = 16
    static let quality: CGFloat = 36
    static let longQuality: CGFloat = 28
    static let picture: CGFloat = 19
    #else
    static let tile = CGSize(width: 60, height: 56)
    static let poster = CGSize(width: 46, height: 68)
    static let spacing: CGFloat = 8
    static let padding: CGFloat = 12
    static let maxWidth: CGFloat = 720
    static let quality: CGFloat = 21
    static let longQuality: CGFloat = 15
    static let picture: CGFloat = 10.5
    #endif
}

/// Fades on touch; turns white under the remote's focus, like every other TV list.
private struct SourceButtonStyle<S: Shape>: ButtonStyle {
    var shape: S
    var fill: Color
    var edge: Color = .white.opacity(0.09)

    func makeBody(configuration: Configuration) -> some View { Surface(style: self, configuration: configuration) }

    private struct Surface: View {
        var style: SourceButtonStyle
        var configuration: Configuration
        @Environment(\.isFocused) private var focused

        private var lit: Bool {
            #if os(tvOS)
            focused
            #else
            false
            #endif
        }

        var body: some View {
            configuration.label
                .environment(\.sourceLit, lit)
                .foregroundStyle(lit ? Theme.ink : .white)
                .background(lit ? .white : style.fill, in: style.shape)
                .overlay(style.shape.stroke(lit ? .clear : style.edge, lineWidth: 1))
                .contentShape(style.shape)
                .opacity(configuration.isPressed ? 0.75 : 1)
                .scaleEffect(lit ? 1.02 : 1)
                .animation(.easeOut(duration: 0.15), value: lit)
                .animation(.easeOut(duration: 0.15), value: configuration.isPressed)
        }
    }
}

private struct SourceLitKey: EnvironmentKey { static let defaultValue = false }
private extension EnvironmentValues {
    /// True while the row is white under the remote's focus.
    var sourceLit: Bool {
        get { self[SourceLitKey.self] }
        set { self[SourceLitKey.self] = newValue }
    }
}

#if os(iOS)
private struct SourceChip: View {
    var title: String
    var count: Int
    var active: Bool
    var action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 6) {
                Text(title).fontWeight(.semibold)
                Text(verbatim: "\(count)").opacity(0.6)
            }
            .font(.subheadline).lineLimit(1)
            .padding(.horizontal, SourceMetrics.padding + 2).padding(.vertical, SourceMetrics.padding * 0.7)
        }
        .buttonStyle(SourceButtonStyle(shape: Capsule(), fill: active ? Theme.accent : Theme.surfaceHigh, edge: .clear))
        .accessibilityAddTraits(active ? .isSelected : [])
    }
}

#endif

/// One source: quality at the start, then who offers it, its size and seeders, and how soon it starts.
/// The release name comes last and small; on Apple TV it is in the details beside the list instead.
/// `best` marks the app's own pick, `note` says "Playing" or "Played last".
struct SourceRow: View {
    var source: PlaybackSource
    var estimate: StartEstimator.Estimate? = nil
    var best = false
    var addons: [String] = []
    var note: String?
    var onTap: () -> Void

    var body: some View {
        Button(action: onTap) { SourceRowContent(source: source, estimate: estimate, addons: addons, note: note) }
            .buttonStyle(SourceButtonStyle(shape: RoundedRectangle(cornerRadius: 16, style: .continuous),
                                           fill: best ? Theme.accent.opacity(0.2) : Theme.surface,
                                           edge: best ? Theme.accent.opacity(0.7) : .white.opacity(0.09)))
    }
}

private struct SourceRowContent: View {
    var source: PlaybackSource
    var estimate: StartEstimator.Estimate?
    var addons: [String]
    var note: String?
    @Environment(\.sourceLit) private var lit

    private var from: String {
        addons.count > 1 ? addons.joined(separator: ", ") : [source.addonLabel, source.siteLabel].compactMap { $0 }.joined(separator: " · ")
    }
    private var dim: Color { lit ? Theme.ink.opacity(0.68) : Theme.secondaryText }

    var body: some View {
        HStack(spacing: SourceMetrics.padding) {
            tile
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 8) {
                    Text(verbatim: from)
                        .font(.subheadline.weight(.bold)).lineLimit(1)
                    Spacer(minLength: 0)
                    start.layoutPriority(1)
                }
                // Fewer extras on a narrow screen, rather than a row wider than the page.
                if hasFacts {
                    ViewThatFits(in: .horizontal) {
                        facts(tags: 3, flags: true)
                        facts(tags: 1, flags: true)
                        facts(tags: 0, flags: false)
                    }
                }
                if showsTitle { Text(verbatim: source.title).font(.caption).foregroundStyle(dim).lineLimit(1).truncationMode(.middle) }
            }
        }
        .padding(SourceMetrics.padding)
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }

    private var tile: some View {
        let color = qualityColor
        let label = source.resolutionLabel.isEmpty ? "?" : source.resolutionLabel
        return VStack(spacing: 1) {
            Text(verbatim: label).font(.custom(Font.appBold, fixedSize: label.count > 3 ? SourceMetrics.longQuality : SourceMetrics.quality))
            if let picture = source.pictureLabel {
                Text(verbatim: picture).font(.custom(Font.appBold, fixedSize: SourceMetrics.picture)).opacity(0.85)
            }
        }
        .foregroundStyle(color)
        .frame(width: SourceMetrics.tile.width, height: SourceMetrics.tile.height)
        .background(lit ? Theme.ink : color.opacity(0.16), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    private var showsTitle: Bool {
        #if os(tvOS)
        !hasFacts
        #else
        true
        #endif
    }

    private var hasFacts: Bool {
        note != nil || source.sizeBytes != nil || source.seeders != nil || !source.extraTags.isEmpty || !source.flags.isEmpty || source.tags.contains("CAM")
    }

    private func facts(tags: Int, flags: Bool) -> some View {
        HStack(spacing: 10) {
            if let note { Pill(text: note, color: Theme.accent) }
            if let size = source.sizeBytes { Text(verbatim: size.byteText).fontWeight(.semibold) }
            if let seeders = source.seeders {
                fact("person.2.fill", seeders.formatted(), seeders >= 50 ? .green : seeders >= 10 ? .yellow : .orange)
                    .accessibilityLabel(Text("\(seeders) seeders"))
            }
            if source.tags.contains("CAM") { Pill(text: "CAM", color: .red) }
            if tags > 0, !source.extraTags.isEmpty { Text(verbatim: source.extraTags.prefix(tags).joined(separator: " · ")).foregroundStyle(dim) }
            if flags, !source.flags.isEmpty { Text(verbatim: source.flags.joined(separator: " ")) }
        }
        .font(.footnote).lineLimit(1).fixedSize()
    }

    @ViewBuilder
    private var start: some View {
        if let estimate, estimate.mayBuffer {
            fact("exclamationmark.triangle.fill", "May buffer".localizedUI, .red)
        } else if source.isCached || estimate?.rating == .instant {
            fact("bolt.fill", "Ready".localizedUI, .green)
        } else if let estimate {
            fact("timer", "\u{200E}" + estimate.label, estimate.rating == .slow ? .orange : estimate.rating == .okay ? .yellow : .green)
                .accessibilityLabel(Text("Starts in \(estimate.label)"))
        }
    }

    private func fact(_ icon: String, _ text: String, _ color: Color) -> some View {
        HStack(spacing: 4) {
            Image(systemName: icon).imageScale(.small)
            Text(verbatim: text)
        }
        .font(.footnote.weight(.semibold)).lineLimit(1).fixedSize()
        .foregroundStyle(lit ? Theme.ink : color)
    }

    private var qualityColor: Color {
        switch source.resolution {
        case 2160...: return Theme.gold
        case 1080..<2160: return Color(red: 0.71, green: 0.6, blue: 0.98)
        case 720..<1080: return .teal
        default: return Color(white: 0.74)
        }
    }
}

/// Grey rows while the first addons answer.
struct SourcePlaceholders: View {
    var count = 4

    var body: some View {
        VStack(spacing: SourceMetrics.spacing) {
            ForEach(0..<count, id: \.self) { i in
                HStack(spacing: SourceMetrics.padding) {
                    RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Theme.surface)
                        .frame(width: SourceMetrics.tile.width, height: SourceMetrics.tile.height)
                    VStack(alignment: .leading, spacing: 10) {
                        Capsule().fill(Theme.surface).frame(maxWidth: 120).frame(height: 11)
                        Capsule().fill(Theme.surface).frame(maxWidth: 230).frame(height: 9)
                    }
                    Spacer(minLength: 0)
                }
                .padding(SourceMetrics.padding)
                .background(Theme.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                .opacity(1 - Double(i) * 0.22)
            }
        }
        .accessibilityHidden(true)
    }
}
