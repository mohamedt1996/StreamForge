import SwiftUI

private struct GuideOffsetKey: PreferenceKey {
    static var defaultValue: CGPoint = .zero
    static func reduce(value: inout CGPoint, nextValue: () -> CGPoint) { value = nextValue() }
}

/// Scroll position of the guide. Observed only by the sticky header and channel cells, so scrolling
/// moves those without rebuilding every visible row of programmes.
@Observable
private final class GuideScroll {
    private(set) var stickyX: CGFloat = 0
    private(set) var stickyY: CGFloat = 0
    @ObservationIgnored var contentHeight: CGFloat = 0
    @ObservationIgnored var viewportHeight: CGFloat = 0

    func update(_ origin: CGPoint) {
        let x = max(0, -origin.x), y = max(0, -origin.y)
        if x != stickyX { stickyX = x }
        if y != stickyY { stickyY = y }
    }

    /// Where the viewport sits vertically (0 top, 1 bottom), to scroll sideways without moving up or down.
    var verticalFraction: CGFloat {
        let range = contentHeight - viewportHeight
        return range > 0 ? min(1, stickyY / range) : 0
    }
}

/// Keeps its content pinned while the guide scrolls. Only this modifier re-runs on scroll.
private struct GuideSticky: ViewModifier {
    var scroll: GuideScroll
    var axis: Axis
    var base: CGFloat = 0

    func body(content: Content) -> some View {
        content.offset(x: axis == .horizontal ? base + scroll.stickyX : 0,
                       y: axis == .vertical ? base + scroll.stickyY : 0)
    }
}

private struct GuideSelection: Identifiable {
    var channel: XCChannel
    var programme: XCEPGListing
    var id: String { "\(channel.id)|\(programme.id)" }
}

/// Classic TV guide: channels down, time across, with a sticky channel column and a "now" line.
/// Uses the bulk XMLTV guide: pick a day (yesterday for catch-up, then today + the downloaded days).
struct GuideView: View {
    @Environment(DispatcharrStore.self) private var store
    @Environment(LibraryStore.self) private var library
    @Environment(PlayerCoordinator.self) private var player
    @Environment(AppSettings.self) private var settings
    @State private var categoryID: String?
    @State private var favoritesOnly = false
    @State private var sportsOnly = false
    @State private var scroll = GuideScroll()
    @State private var jumpToNow = 0
    @State private var selected: GuideSelection?
    @State private var day = Calendar.current.startOfDay(for: Date())
    @State private var now = Date()

    private var guide: GuideStore { .shared }

    #if os(tvOS)
    private let ppm: CGFloat = 9
    private let rowHeight: CGFloat = 96
    private let columnWidth: CGFloat = 300
    #else
    private var ppm: CGFloat { UIDevice.current.userInterfaceIdiom == .pad ? 6 : 4.2 }
    private let rowHeight: CGFloat = 64
    private var columnWidth: CGFloat { UIDevice.current.userInterfaceIdiom == .pad ? 190 : 118 }
    #endif

    /// The guide shows a whole day (local time).
    private var windowStart: Date { day }
    private var windowEnd: Date { Calendar.current.date(byAdding: .day, value: 1, to: day) ?? day.addingTimeInterval(86_400) }
    private var hours: Double { windowEnd.timeIntervalSince(windowStart) / 3600 }
    private var timelineWidth: CGFloat { CGFloat(hours * 60) * ppm }

    private var days: [Date] {
        let cal = Calendar.current
        let today = cal.startOfDay(for: Date())
        let back = store.channels.contains(where: \.hasArchive) ? 1 : 0
        var forward = settings.values.guideDays
        if let latest = guide.latest {
            let available = cal.dateComponents([.day], from: today, to: cal.startOfDay(for: latest)).day ?? 0
            forward = max(1, min(forward, available + 1))
        } else {
            forward = 1
        }
        return (-back..<forward).compactMap { cal.date(byAdding: .day, value: $0, to: today) }
    }

    private var channels: [XCChannel] {
        var list: [XCChannel]
        if favoritesOnly {
            list = library.favoriteChannelIDs.compactMap { store.channel($0) }
        } else if let categoryID {
            list = store.channelsByCategory[categoryID] ?? []
        } else {
            list = store.channels.filter { !library.isHidden(category: "live:\($0.categoryID)") }
        }
        if sportsOnly {
            let ids = Set(guide.liveSportsNow(channels: list, limit: 500).map(\.channel.id))
            list = list.filter { ids.contains($0.id) || SportsDetector.isSportsCategory(store.categoryName($0.categoryID, kind: .channel)) }
        }
        return list
    }

    var body: some View {
        // Filtered once per update, not once per row.
        let channels = self.channels
        return VStack(spacing: 0) {
            dayPicker
            ScrollViewReader { proxy in
                ScrollView([.horizontal, .vertical]) {
                    VStack(alignment: .leading, spacing: 0) {
                        timeHeader
                        LazyVStack(alignment: .leading, spacing: 4) {
                            ForEach(channels) { channel in
                                GuideRow(channel: channel, windowStart: windowStart, windowEnd: windowEnd, ppm: ppm, rowHeight: rowHeight,
                                         columnWidth: columnWidth, timelineWidth: timelineWidth, scroll: scroll,
                                         list: channels) { programme in selected = GuideSelection(channel: channel, programme: programme) }
                            }
                        }
                    }
                    .overlay(alignment: .topLeading) { nowLine }
                    .background(GeometryReader { geo in
                        Color.clear
                            .preference(key: GuideOffsetKey.self, value: geo.frame(in: .named("guide")).origin)
                            .onAppear { scroll.contentHeight = geo.size.height }
                            .onChange(of: geo.size.height) { _, height in scroll.contentHeight = height }
                    })
                }
                .coordinateSpace(name: "guide")
                .onPreferenceChange(GuideOffsetKey.self) { scroll.update($0) }
                .background(GeometryReader { geo in
                    Color.clear
                        .onAppear { scroll.viewportHeight = geo.size.height }
                        .onChange(of: geo.size.height) { _, height in scroll.viewportHeight = height }
                })
                .onAppear { scrollToNow(proxy) }
                .onChange(of: day) { scrollToNow(proxy) }
                .onChange(of: jumpToNow) {
                    withAnimation { proxy.scrollTo("guide-now", anchor: UnitPoint(x: 0, y: scroll.verticalFraction)) }
                }
            }
        }
        .screenBackground()
        .navigationTitle("TV guide")
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    Button { favoritesOnly = true; sportsOnly = false; categoryID = nil } label: { Label("Favorites", systemImage: "star") }
                    Button { sportsOnly = true; favoritesOnly = false; categoryID = nil } label: { Label("Sports", systemImage: "sportscourt") }
                    Button { favoritesOnly = false; sportsOnly = false; categoryID = nil } label: { Label("All Channels", systemImage: "square.grid.2x2") }
                    Divider()
                    ForEach(store.liveCategories) { cat in
                        Button(cat.name) { favoritesOnly = false; sportsOnly = false; categoryID = cat.id }
                    }
                } label: {
                    Label("Filter", systemImage: "line.3.horizontal.decrease.circle")
                }
            }
        }
        .sheet(item: $selected) { sel in
            ProgrammeDetailSheet(channel: sel.channel, programme: sel.programme)
                #if os(iOS)
                .presentationDetents([.medium, .large])
                #endif
        }
        .task {
            await guide.refreshIfStale()
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 60_000_000_000)
                now = Date()
                let today = Calendar.current.startOfDay(for: now)
                if !days.contains(day) { day = today }
            }
        }
    }

    private var dayPicker: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                Button {
                    now = Date()
                    let today = Calendar.current.startOfDay(for: now)
                    // Changing the day already scrolls to the current time.
                    if day != today { day = today } else { jumpToNow += 1 }
                } label: {
                    Label("Now", systemImage: "clock")
                        .font(.subheadline.weight(.semibold))
                        .padding(.horizontal, 14).padding(.vertical, 7)
                        .background(Theme.surface, in: Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Jump to now")
                ForEach(days, id: \.self) { d in
                    Button { day = d } label: {
                        Text(dayLabel(d))
                            .font(.subheadline.weight(.semibold))
                            .padding(.horizontal, 14).padding(.vertical, 7)
                            .background(d == day ? AnyShapeStyle(Theme.accentGradient) : AnyShapeStyle(Theme.surface), in: Capsule())
                    }
                    .buttonStyle(.plain)
                }
                if guide.phase.isBusy {
                    ProgressView().padding(.leading, 6)
                    Text(guide.statusText).font(.caption).foregroundStyle(Theme.secondaryText)
                } else if !guide.hasData {
                    Button { Task { await guide.refresh(force: true) } } label: {
                        Label("Download full guide", systemImage: "arrow.down.circle").font(.caption.weight(.semibold))
                    }
                    .buttonStyle(.bordered)
                }
            }
            .padding(.horizontal, Theme.gutter)
            .padding(.vertical, 8)
        }
    }

    private func dayLabel(_ d: Date) -> String {
        let cal = Calendar.current
        if cal.isDateInToday(d) { return "Today" }
        if cal.isDateInYesterday(d) { return "Yesterday" }
        if cal.isDateInTomorrow(d) { return "Tomorrow" }
        return d.formatted(.dateTime.weekday(.abbreviated).day().month(.abbreviated))
    }

    private func scrollToNow(_ proxy: ScrollViewProxy) {
        let cal = Calendar.current
        let target: Int
        if cal.isDate(day, inSameDayAs: Date()) {
            target = max(0, Int(Date().timeIntervalSince(windowStart) / 1800) - 1)
        } else if day < Date() {
            target = 36  // 18:00 yesterday: primetime catch-up
        } else {
            target = 36
        }
        DispatchQueue.main.async {
            withAnimation(nil) { proxy.scrollTo("slot-\(target)", anchor: .topLeading) }
        }
    }

    private var timeHeader: some View {
        let slots = Int(hours * 2)
        return HStack(spacing: 0) {
            Color.clear.frame(width: columnWidth)
            ForEach(0..<slots, id: \.self) { i in
                let date = windowStart.addingTimeInterval(Double(i) * 1800)
                Text(date, style: .time)
                    .font(.caption.weight(.semibold).monospacedDigit())
                    .foregroundStyle(Theme.secondaryText)
                    .frame(width: 30 * ppm, alignment: .leading)
                    .padding(.leading, 6)
                    .id("slot-\(i)")
            }
        }
        .frame(height: 30)
        .background(Theme.background.opacity(0.95))
        .modifier(GuideSticky(scroll: scroll, axis: .vertical))
        .zIndex(2)
    }

    @ViewBuilder
    private var nowLine: some View {
        if now >= windowStart && now < windowEnd {
            let x = columnWidth + CGFloat(now.timeIntervalSince(windowStart) / 60) * ppm
            Rectangle()
                .fill(Theme.accent.opacity(0.7))
                .frame(width: 2)
                .frame(maxHeight: .infinity)
                .offset(x: x)
                .allowsHitTesting(false)
            // Scroll target for "Now": half an hour before it, clear of the sticky channel column.
            HStack(spacing: 0) {
                Color.clear.frame(width: max(0, x - columnWidth - 30 * ppm))
                Color.clear.frame(width: 1).id("guide-now")
            }
            .allowsHitTesting(false)
        }
    }
}

private struct GuideRow: View {
    var channel: XCChannel
    var windowStart: Date
    var windowEnd: Date
    var ppm: CGFloat
    var rowHeight: CGFloat
    var columnWidth: CGFloat
    var timelineWidth: CGFloat
    var scroll: GuideScroll
    var list: [XCChannel]
    var onSelect: (XCEPGListing) -> Void
    @Environment(DispatcharrStore.self) private var store
    @Environment(PlayerCoordinator.self) private var player
    private var reminders: ReminderCenter { .shared }

    var body: some View {
        let programmes = store.epg(for: channel.id).filter { $0.end > windowStart && $0.start < windowEnd }
        ZStack(alignment: .topLeading) {
            // Programme blocks
            ForEach(programmes) { p in
                let start = max(p.start, windowStart)
                let end = min(p.end, windowEnd)
                let x = columnWidth + CGFloat(start.timeIntervalSince(windowStart) / 60) * ppm
                let w = max(CGFloat(end.timeIntervalSince(start) / 60) * ppm - 3, 8)
                let reminded = reminders.has(channelID: channel.id, programme: p)
                Button { tap(p) } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        HStack(spacing: 4) {
                            if p.isSports { SportBadge() }
                            if reminded { Image(systemName: "bell.fill").font(.caption2).foregroundStyle(Theme.gold) }
                            Text(p.title).font(.subheadline.weight(.semibold)).lineLimit(1)
                        }
                        Text(p.timeRangeText).font(.caption).foregroundStyle(Theme.secondaryText).lineLimit(1)
                    }
                    .padding(.horizontal, 12)
                    .frame(width: w, height: rowHeight, alignment: .leading)
                    .background(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .fill(p.isLive ? AnyShapeStyle(Theme.accent.opacity(0.35))
                                  : (p.end < Date() ? AnyShapeStyle(Theme.surface) : AnyShapeStyle(Theme.surfaceHigh)))
                    )
                    .overlay(alignment: .bottom) { if p.isLive { AiringLine(fraction: p.progress) } }
                    .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                }
                .buttonStyle(.plain)
                .contextMenu {
                    Button { onSelect(p) } label: { Label("Details", systemImage: "info.circle") }
                    if p.start > Date() {
                        Button { reminders.toggle(channel: channel, programme: p) } label: {
                            Label(reminded ? "Cancel Reminder" : "Remind Me", systemImage: reminded ? "bell.slash" : "bell")
                        }
                    }
                    if p.end < Date(), p.hasArchive || channel.hasArchive {
                        Button { player.playCatchup(channel, programme: p) } label: { Label("Watch from Start", systemImage: "gobackward") }
                    }
                }
                .offset(x: x)
            }
            if programmes.isEmpty {
                Text("No guide data")
                    .font(.caption).foregroundStyle(Theme.secondaryText)
                    .frame(width: 30 * 6 * ppm, height: rowHeight, alignment: .leading)
                    .padding(.leading, 10)
                    .background(Theme.surface.opacity(0.5), in: RoundedRectangle(cornerRadius: 8))
                    .modifier(GuideSticky(scroll: scroll, axis: .horizontal, base: columnWidth))
            }
            // Sticky channel cell
            Button { player.playChannel(channel, in: list) } label: {
                HStack(spacing: 8) {
                    ChannelLogo(url: channel.icon, name: channel.name, size: rowHeight * 0.62)
                    Text(channel.name).font(.caption.weight(.semibold)).lineLimit(2)
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 8)
                .frame(width: columnWidth - 4, height: rowHeight)
                .background(Theme.background.opacity(0.97))
                .background(Theme.surfaceHigh, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            }
            .buttonStyle(.plain)
            .modifier(GuideSticky(scroll: scroll, axis: .horizontal))
            .zIndex(1)
        }
        .frame(width: columnWidth + timelineWidth, height: rowHeight, alignment: .topLeading)
        .task(id: channel.id) { await store.loadEPG(channel.id) }
    }

    private func tap(_ p: XCEPGListing) {
        if p.isLive { player.playChannel(channel, in: list) } else { onSelect(p) }
    }
}

struct ProgrammeDetailSheet: View {
    var channel: XCChannel
    var programme: XCEPGListing
    @Environment(DispatcharrStore.self) private var store
    @Environment(PlayerCoordinator.self) private var player
    @Environment(\.dismiss) private var dismiss
    @State private var message: String?
    private var reminders: ReminderCenter { .shared }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 12) {
                ChannelLogo(url: channel.icon, name: channel.name, size: 52)
                VStack(alignment: .leading) {
                    Text(channel.name).font(.subheadline).foregroundStyle(Theme.secondaryText)
                    Text("\(programme.start.formatted(.dateTime.weekday(.abbreviated))) \(programme.timeRangeText)")
                        .font(.caption).foregroundStyle(Theme.secondaryText)
                }
                Spacer()
                if programme.isLive { LiveBadge() }
            }
            HStack(spacing: 6) {
                if programme.isSports { SportBadge() }
                if programme.isNew { Pill(text: "NEW", color: Theme.accent.opacity(0.5)) }
                if programme.isPremiere { Pill(text: "PREMIERE", color: Theme.accent2.opacity(0.5)) }
                if programme.isLiveBroadcast { Pill(text: "LIVE BROADCAST", color: Theme.live.opacity(0.5)) }
                ForEach(programme.categories.prefix(3), id: \.self) { Pill(text: $0) }
            }
            Text(programme.title).font(.display(26, tv: 48))
            let sub = [programme.episodeNumber, programme.subtitle].compactMap { $0 }.joined(separator: " · ")
            if !sub.isEmpty {
                Text(sub).font(.headline).foregroundStyle(Theme.secondaryText)
            }
            if !programme.description.isEmpty {
                ScrollView { Text(programme.description).font(.body).foregroundStyle(.white.opacity(0.85)) }
            }
            Spacer(minLength: 0)
            HStack(spacing: 12) {
                if programme.isLive {
                    Button { dismiss(); player.playChannel(channel, in: []) } label: { Label("Watch Live", systemImage: "play.fill").frame(maxWidth: .infinity) }
                        .buttonStyle(.borderedProminent)
                } else if programme.end < Date(), programme.hasArchive || channel.hasArchive {
                    Button { dismiss(); player.playCatchup(channel, programme: programme) } label: {
                        Label("Watch from Start", systemImage: "gobackward").frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                } else if programme.start > Date() {
                    let on = reminders.has(channelID: channel.id, programme: programme)
                    Button { reminders.toggle(channel: channel, programme: programme) } label: {
                        Label(on ? "Reminder Set" : "Remind Me", systemImage: on ? "bell.fill" : "bell").frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(on ? Theme.gold : Theme.accent)
                    if store.canRecord {
                        Button {
                            Task {
                                do {
                                    try await store.scheduleRecording(channel: channel, programme: programme)
                                    message = "Scheduled to record."
                                } catch { message = error.localizedDescription }
                            }
                        } label: { Label("Record", systemImage: "record.circle").frame(maxWidth: .infinity) }
                        .buttonStyle(.borderedProminent)
                        .tint(Theme.live)
                    }
                }
            }
            if programme.end > Date(), store.canRecordSeries {
                Button {
                    Task {
                        do { message = try await store.recordSeries(channel: channel, programme: programme) } catch { message = error.localizedDescription }
                    }
                } label: { Label("Record Series", systemImage: "record.circle.fill").frame(maxWidth: .infinity) }
                .buttonStyle(.bordered)
            }
            if let message { Text(message).font(.footnote).foregroundStyle(Theme.secondaryText) }
        }
        .padding(24)
        .screenBackground()
    }
}
