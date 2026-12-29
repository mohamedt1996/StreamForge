import SwiftUI

struct SourceSheetContext: Identifiable {
    let id = UUID()
    var item: MediaItem
    var episode: EpisodeRef?
    var upcoming: [EpisodeRef]
}

/// Every source for a title or episode, the app's own pick first.
struct SourcesSheet: View {
    var context: SourceSheetContext
    @Environment(PlayerCoordinator.self) private var player
    @Environment(AppSettings.self) private var settings
    @Environment(\.dismiss) private var dismiss
    @State private var model: SourcesModel?
    @State private var addonFilter: String?
    @State private var qualityFilter: String?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: SourceMetrics.spacing) {
                    header
                    if let model { menu(model) } else { SourcePlaceholders() }
                }
                .frame(maxWidth: SourceMetrics.maxWidth, alignment: .leading)
                .padding(Theme.gutter)
                .frame(maxWidth: .infinity)
            }
            .ambientBackground(context.item.backdrop ?? context.item.poster)
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } }
                ToolbarItem(placement: .primaryAction) {
                    Menu {
                        Picker("Sort", selection: Binding(get: { settings.values.streamSort }, set: { settings.values.streamSort = $0 })) {
                            ForEach(StreamSort.allCases) { Text($0.label.localizedUI).tag($0) }
                        }
                    } label: { Image(systemName: "arrow.up.arrow.down").accessibilityLabel(Text("Sort")) }
                }
            }
        }
        .task {
            let m = SourcesModel(item: context.item, episode: context.episode)
            model = m
            await m.load()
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
                Text("Choose a source").font(.display(24, tv: 48)).accessibilityAddTraits(.isHeader)
                Text(context.episode.map { "\(context.item.title) · \($0.code)" } ?? context.item.title)
                    .font(.subheadline).foregroundStyle(Theme.secondaryText).lineLimit(1)
            }
        }
        .padding(.bottom, 4)
    }

    @ViewBuilder
    private func menu(_ model: SourcesModel) -> some View {
        let all = model.sorted
        let list = all.filter { (addonFilter == nil || $0.addonLabel == addonFilter) && (qualityFilter == nil || $0.resolutionLabel == qualityFilter) }
        filters(all)
        if model.isLoading {
            HStack(spacing: 10) {
                ProgressView()
                Text("Still searching…").font(.footnote).foregroundStyle(Theme.secondaryText)
            }
        }
        if list.isEmpty {
            if model.isLoading {
                SourcePlaceholders()
            } else {
                EmptyStateView(icon: "antenna.radiowaves.left.and.right.slash", title: "No sources",
                               message: "None of your addons returned a stream for this title. Install more stream addons in Settings → Addons.")
            }
        }
        LazyVStack(alignment: .leading, spacing: SourceMetrics.spacing) {
            if let first = list.first {
                heading(settings.values.streamSort == .fastest ? "Fastest start" : settings.values.streamSort == .quality ? "Best match" : nil)
                SourceRow(source: first, estimate: model.estimate(first), best: true) { start(first) }
                if list.count > 1 { heading("More sources") }
            }
            ForEach(list.dropFirst()) { s in
                SourceRow(source: s, estimate: model.estimate(s)) { start(s) }
            }
        }
    }

    @ViewBuilder
    private func heading(_ title: String?) -> some View {
        if let title {
            Text(title.localizedUI).font(.footnote.weight(.semibold)).foregroundStyle(Theme.secondaryText)
                .padding(.top, 6).accessibilityAddTraits(.isHeader)
        }
    }

    @ViewBuilder
    private func filters(_ all: [PlaybackSource]) -> some View {
        let qualities = Dictionary(grouping: all.filter { $0.resolution > 0 }, by: \.resolutionLabel)
            .sorted { ($0.value.first?.resolution ?? 0) > ($1.value.first?.resolution ?? 0) }
        let addons = Dictionary(grouping: all, by: \.addonLabel).sorted { $0.key < $1.key }
        if addons.count > 1 || qualities.count > 1 {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: SourceMetrics.spacing) {
                    SourceChip(title: "All".localizedUI, count: all.count, active: addonFilter == nil && qualityFilter == nil) { addonFilter = nil; qualityFilter = nil }
                    if qualities.count > 1 {
                        ForEach(qualities, id: \.key) { q in
                            SourceChip(title: q.key, count: q.value.count, active: qualityFilter == q.key) { qualityFilter = qualityFilter == q.key ? nil : q.key }
                        }
                    }
                    if addons.count > 1 {
                        ForEach(addons, id: \.key) { a in
                            SourceChip(title: a.key, count: a.value.count, active: addonFilter == a.key) { addonFilter = addonFilter == a.key ? nil : a.key }
                        }
                    }
                }
                .padding(.vertical, SourceMetrics.chipRoom)
            }
            .scrollClipDisabled()
        }
    }

    private func start(_ source: PlaybackSource) {
        dismiss()
        player.play(PlaybackRequest(item: context.item, episode: context.episode, source: source, upcoming: context.upcoming))
    }
}

private enum SourceMetrics {
    #if os(tvOS)
    static let tile = CGSize(width: 124, height: 100)
    static let poster = CGSize(width: 90, height: 135)
    static let spacing: CGFloat = 18
    static let padding: CGFloat = 20
    static let maxWidth: CGFloat = 1240
    static let chipRoom: CGFloat = 12
    static let quality: CGFloat = 40
    static let longQuality: CGFloat = 29
    static let picture: CGFloat = 20
    #else
    static let tile = CGSize(width: 60, height: 56)
    static let poster = CGSize(width: 46, height: 68)
    static let spacing: CGFloat = 8
    static let padding: CGFloat = 12
    static let maxWidth: CGFloat = 720
    static let chipRoom: CGFloat = 2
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

/// One source: quality at the start, then who offers it, its size and seeders, and how soon it starts.
/// The release name comes last and small. `best` marks the app's own pick.
struct SourceRow: View {
    var source: PlaybackSource
    var estimate: StartEstimator.Estimate? = nil
    var best = false
    var onTap: () -> Void

    var body: some View {
        Button(action: onTap) { SourceRowContent(source: source, estimate: estimate) }
            .buttonStyle(SourceButtonStyle(shape: RoundedRectangle(cornerRadius: 16, style: .continuous),
                                           fill: best ? Theme.accent.opacity(0.2) : Theme.surface,
                                           edge: best ? Theme.accent.opacity(0.7) : .white.opacity(0.09)))
    }
}

private struct SourceRowContent: View {
    var source: PlaybackSource
    var estimate: StartEstimator.Estimate?
    @Environment(\.sourceLit) private var lit

    private var dim: Color { lit ? Theme.ink.opacity(0.68) : Theme.secondaryText }

    var body: some View {
        HStack(spacing: SourceMetrics.padding) {
            tile
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 8) {
                    Text([source.addonLabel, source.siteLabel].compactMap { $0 }.joined(separator: " · "))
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
                Text(source.title).font(.caption).foregroundStyle(dim).lineLimit(1).truncationMode(.middle)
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

    private var hasFacts: Bool {
        source.sizeBytes != nil || source.seeders != nil || !source.extraTags.isEmpty || !source.flags.isEmpty || source.tags.contains("CAM")
    }

    private func facts(tags: Int, flags: Bool) -> some View {
        HStack(spacing: 10) {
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
