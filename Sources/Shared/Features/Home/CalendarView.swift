import SwiftUI

/// New episodes and films of the titles being followed, by day.
struct CalendarView: View {
    private enum Filter: String, CaseIterable { case all = "All", series = "Series", movies = "Movies" }

    @Environment(AppRouter.self) private var router
    @Environment(LibraryStore.self) private var library
    @State private var calendar = ReleaseCalendar.shared
    @State private var filter = Filter.all

    private struct Day: Identifiable {
        var date: Date
        var releases: [Release]
        var id: Date { date }
    }

    private var shown: [Release] {
        calendar.entries.filter { filter == .all || (filter == .series) == ($0.kind == .episode) }
    }

    var body: some View {
        let today = Calendar.current.startOfDay(for: Date())
        let entries = shown
        let days = Dictionary(grouping: entries) { $0.day ?? today }
        let coming = days.filter { $0.key >= today }.map { Day(date: $0.key, releases: $0.value) }.sorted { $0.date < $1.date }
        let out = Array(entries.filter { ($0.day ?? today) < today }.reversed())
        Group {
            if calendar.entries.isEmpty {
                if calendar.isLoading {
                    LoadingView(text: "Checking release dates…")
                } else {
                    EmptyStateView(icon: "calendar", title: "Nothing coming up yet",
                                   message: "Add series and movies to My List, or start watching a series. New episodes and releases then show here.",
                                   actionTitle: "Check again") { Task { await calendar.refresh(force: true) } }
                }
            } else {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: rowSpacing) {
                        filters
                        ForEach(coming) { day in
                            heading(title(day.date, today), detail: day.date <= today.addingTimeInterval(86_400 * 1.5) ? text(day.date) : nil)
                            ForEach(day.releases) { row($0) }
                        }
                        if coming.isEmpty {
                            Text("Nothing coming up yet").foregroundStyle(Theme.secondaryText)
                        }
                        if !out.isEmpty {
                            heading("Out in the last 7 days".localizedUI, detail: nil)
                            ForEach(out) { row($0, dated: true) }
                        }
                        if calendar.isIncomplete {
                            Text("Some titles couldn't be checked. Open this page again later.").font(.footnote).foregroundStyle(Theme.secondaryText).padding(.top, 8)
                        }
                    }
                    .frame(maxWidth: maxWidth, alignment: .leading)
                    .padding(.horizontal, Theme.gutter)
                    .padding(.bottom, 40)
                    .frame(maxWidth: .infinity)
                }
                .refreshable { await calendar.refresh(force: true) }
            }
        }
        .screenBackground()
        .navigationTitle("Release calendar")
        .task(id: "\(ProfileStore.shared.activeProfileID)-\(library.favorites.count)") { await calendar.refresh() }
    }

    #if os(tvOS)
    private let rowSpacing: CGFloat = 20
    private let maxWidth: CGFloat = 1400
    private let picture = CGSize(width: 240, height: 135)
    #else
    private let rowSpacing: CGFloat = 10
    private let maxWidth: CGFloat = 760
    private let picture = CGSize(width: 112, height: 63)
    #endif

    private var filters: some View {
        HStack(spacing: Theme.gutter > 40 ? 24 : 8) {
            ForEach(Filter.allCases, id: \.self) { option in
                Button { filter = option } label: {
                    Text(option.rawValue.localizedUI)
                        .font(.subheadline.weight(.semibold))
                        .padding(.horizontal, 14).padding(.vertical, 10)
                        .background(option == filter ? AnyShapeStyle(Theme.accentGradient) : AnyShapeStyle(Theme.surface), in: Capsule())
                        .foregroundStyle(.white)
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(option == filter ? .isSelected : [])
            }
        }
        .padding(.top, 10)
    }

    private func title(_ day: Date, _ today: Date) -> String {
        if day == today { return "Today".localizedUI }
        if Calendar.current.isDateInTomorrow(day) { return "Tomorrow".localizedUI }
        return text(day)
    }

    private func text(_ day: Date) -> String {
        let sameYear = Calendar.current.isDate(day, equalTo: Date(), toGranularity: .year)
        let style = Date.FormatStyle.dateTime.weekday(.wide).day().month(.wide)
        return day.formatted(sameYear ? style : style.year())
    }

    private func heading(_ title: String, detail: String?) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 10) {
            Text(title).font(.title3.weight(.bold))
            if let detail { Text(detail).font(.footnote).foregroundStyle(Theme.secondaryText) }
        }
        .padding(.top, 14)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isHeader)
    }

    private func row(_ r: Release, dated: Bool = false) -> some View {
        Button { router.push(.detail(r.item)) } label: {
            HStack(spacing: Theme.gutter > 40 ? 28 : 12) {
                RemoteImage(url: r.episode?.still ?? r.item.backdrop ?? r.item.poster, size: picture)
                    .frame(width: picture.width, height: picture.height)
                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                VStack(alignment: .leading, spacing: 3) {
                    Text(r.item.title).font(.headline).lineLimit(1)
                    Text(what(r)).font(.footnote).foregroundStyle(Theme.secondaryText).lineLimit(2)
                    if dated, let day = r.day { Text(text(day)).font(.caption).foregroundStyle(Theme.secondaryText) }
                }
                Spacer(minLength: 8)
                if r.opensSeason { Pill(text: r.episode?.season == 1 ? "NEW SERIES" : "NEW SEASON", color: Theme.accent.opacity(0.45)) }
            }
            .foregroundStyle(.white)
            .padding(10)
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.cardRadius, style: .continuous))
            .hairline()
        }
        .cardButtonStyle()
    }

    private func what(_ r: Release) -> String {
        switch r.kind {
        case .episode: return r.episode.map { "\($0.code) · \($0.title)" } ?? ""
        case .cinema: return "In cinemas".localizedUI
        case .home: return "To stream or buy".localizedUI
        }
    }
}
