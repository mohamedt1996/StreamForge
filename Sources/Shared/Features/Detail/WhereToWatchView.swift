import SwiftUI

/// "Where to watch" on the details page: the streaming services that have the title in the viewer's country.
struct WhereToWatchView: View {
    var item: MediaItem
    var providers: WatchProviders
    @Environment(AppSettings.self) private var settings
    @State private var picksCountry = false
    @State private var unopened: String?

    var body: some View {
        let country = settings.values.streamingCountry
        let listing = providers.listing(in: country)
        VStack(alignment: .leading, spacing: 12) {
            if listing.offers.isEmpty {
                // Not "isn't streaming": JustWatch doesn't follow every service.
                SectionHeader(title: "Where to watch", subtitle: text("JustWatch lists no service in %@", WatchCountry.name(country)))
            } else {
                SectionHeader(title: "Where to watch", subtitle: text("%@ · data from JustWatch", WatchCountry.name(country)))
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: gap) {
                        ForEach(listing.offers) { offer in
                            Button { open(offer, country: country, page: listing.page) } label: {
                                tile(offer.name, offer.kinds.map { $0.label.localizedUI }.joined(separator: " · ")) {
                                    RemoteImage(url: offer.logo, placeholderSymbol: "play.tv")
                                }
                            }
                            .cardButtonStyle()
                        }
                        #if os(iOS)
                        if let page = listing.page {
                            Button { UIApplication.shared.open(page) } label: {
                                tile("Links to the title".localizedUI, "TMDB") { symbol("link") }
                            }
                            .cardButtonStyle()
                        }
                        #endif
                        Button { picksCountry = true } label: {
                            tile(WatchCountry.name(country), "Change country".localizedUI) { symbol("globe") }
                        }
                        .cardButtonStyle()
                    }
                    .padding(.horizontal, Theme.gutter)
                    #if os(tvOS)
                    .padding(.vertical, 30)
                    #endif
                }
                #if os(tvOS)
                .scrollClipDisabled()
                #endif
            }
        }
        .sheet(isPresented: $picksCountry) {
            NavigationStack {
                StreamingCountryList { picksCountry = false }
                    #if os(iOS)
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { picksCountry = false } } }
                    #endif
            }
        }
        .alert(text("%@ didn't open", unopened ?? ""), isPresented: Binding(get: { unopened != nil }, set: { if !$0 { unopened = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("The app may not be installed here. Open it yourself and search for the title.")
        }
    }

    private func text(_ format: String, _ value: String) -> String { String(format: format.localizedUI, value) }

    private func symbol(_ name: String) -> some View {
        ZStack { Theme.surface; Image(systemName: name).font(.headline).foregroundStyle(.white.opacity(0.8)) }
    }

    private func tile<Icon: View>(_ name: String, _ caption: String, @ViewBuilder icon: () -> Icon) -> some View {
        HStack(spacing: iconSize / 4) {
            icon().frame(width: iconSize, height: iconSize).clipShape(RoundedRectangle(cornerRadius: iconSize / 5, style: .continuous))
            VStack(alignment: .leading, spacing: 2) {
                Text(name).font(.subheadline.weight(.semibold))
                Text(caption).font(.caption).foregroundStyle(Theme.secondaryText)
            }
            .lineLimit(1)
        }
        .padding(iconSize / 5)
        .padding(.trailing, iconSize / 8)
        .background(Theme.surfaceHigh, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }

    #if os(tvOS)
    private let iconSize: CGFloat = 84
    private let gap: CGFloat = 32
    #else
    private let iconSize: CGFloat = 44
    private let gap: CGFloat = 10
    #endif

    // MARK: Opening

    private func open(_ offer: WatchOffer, country: String, page: URL?) {
        var steps = offer.app?.steps(title: item.title, series: item.type == .series, country: country,
                                     language: Locale.current.language.languageCode?.identifier ?? "en") ?? []
        #if os(iOS)
        if steps.isEmpty, let page { steps = [StreamingApp.Step(url: page, appOnly: false)] }
        #endif
        attempt(steps[...], name: offer.name)
    }

    /// Each address in turn until one opens.
    private func attempt(_ steps: ArraySlice<StreamingApp.Step>, name: String) {
        guard let step = steps.first else { unopened = name; return }
        UIApplication.shared.open(step.url, options: step.appOnly ? [.universalLinksOnly: true] : [:]) { opened in
            Task { @MainActor in
                if !opened { attempt(steps.dropFirst(), name: name) }
            }
        }
    }
}

/// The country for "Where to watch", from its row on a details page and from Settings.
struct StreamingCountryList: View {
    var done: () -> Void
    @Environment(AppSettings.self) private var settings

    var body: some View {
        let chosen = settings.values.streamingCountryStored
        let countries = WatchCountry.all.map { (code: $0, name: WatchCountry.name($0)) }.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
        List {
            Section {
                row("Automatic".localizedUI, detail: WatchCountry.name(WatchCountry.automatic), code: nil, chosen: chosen)
            }
            Section {
                ForEach(countries, id: \.code) { row($0.name, code: $0.code, chosen: chosen) }
            }
        }
        .hiddenListBackground()
        .screenBackground()
        .navigationTitle("Country")
    }

    private func row(_ name: String, detail: String? = nil, code: String?, chosen: String?) -> some View {
        Button {
            settings.values.streamingCountryStored = code
            done()
        } label: {
            HStack {
                Text(name)
                Spacer()
                if let detail { Text(detail).foregroundStyle(.secondary) } // the theme's own stays white on a focused row of Apple TV
                if code == chosen { Image(systemName: "checkmark").foregroundStyle(Theme.accent) }
            }
            .contentShape(Rectangle())
        }
        #if os(iOS)
        .buttonStyle(.plain)
        #endif
        .accessibilityAddTraits(code == chosen ? .isSelected : [])
    }
}
