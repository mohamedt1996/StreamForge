import Foundation

/// How a service offers a title. The order is the order on the page.
enum WatchKind: CaseIterable {
    case subscription, free, ads, rent, buy
    var label: String {
        switch self {
        case .subscription: return "Subscription"
        case .free: return "Free"
        case .ads: return "Free with ads"
        case .rent: return "Rent"
        case .buy: return "Buy"
        }
    }
}

struct WatchOffer: Identifiable, Equatable {
    var id: Int
    var name: String
    var logo: URL?
    var kinds: [WatchKind]
    var app: StreamingApp? { StreamingApp.of(id, name: name) }
}

/// What one country gets. `page` is TMDB's page of the title, with links straight to it in each service.
struct WatchListing: Equatable {
    var page: URL?
    var offers: [WatchOffer] = []
}

/// Which streaming services have a title, by country: TMDB's watch providers, whose data comes from JustWatch and
/// must be credited to it. The services play only in their own apps, so the app opens those and plays nothing itself.
struct WatchProviders: Decodable {
    struct Provider: Decodable {
        var provider_id: Int
        var provider_name: String
        var logo_path: String?
        var display_priority: Int?
    }
    struct Country: Decodable {
        var link: String?
        var flatrate: LossyArray<Provider>?
        var free: LossyArray<Provider>?
        var ads: LossyArray<Provider>?
        var rent: LossyArray<Provider>?
        var buy: LossyArray<Provider>?

        func providers(_ kind: WatchKind) -> [Provider] {
            let list: LossyArray<Provider>?
            switch kind {
            case .subscription: list = flatrate
            case .free: list = free
            case .ads: list = ads
            case .rent: list = rent
            case .buy: list = buy
            }
            return (list?.elements ?? []).sorted { ($0.display_priority ?? .max) < ($1.display_priority ?? .max) }
        }
    }
    var results: [String: Country]

    func listing(in country: String) -> WatchListing {
        guard let here = results[country] else { return WatchListing() }
        var offers: [WatchOffer] = []
        var keys: [String] = []
        for kind in WatchKind.allCases {
            for p in here.providers(kind) {
                // "Netflix" and "Netflix Standard with Ads" are one app.
                let app = StreamingApp.of(p.provider_id, name: p.provider_name)
                let key = app.flatMap { $0.ids.contains(p.provider_id) ? $0.key : nil } ?? "id:\(p.provider_id)"
                if let i = keys.firstIndex(of: key) {
                    if !offers[i].kinds.contains(kind) { offers[i].kinds.append(kind) }
                } else {
                    keys.append(key)
                    offers.append(WatchOffer(id: p.provider_id, name: p.provider_name, logo: TMDBClient.image(p.logo_path, size: "w92"), kinds: [kind]))
                }
            }
        }
        let page = here.link.flatMap { $0.hasPrefix("https://www.themoviedb.org/") ? URL(string: $0) : nil }
        return WatchListing(page: page, offers: offers)
    }
}

enum WatchCountry {
    /// The countries TMDB has this for (/watch/providers/regions).
    static let all: [String] = (
        "AD AE AG AL AO AR AT AU AZ BA BB BE BF BG BH BM BO BR BS BY BZ CA CD CH CI CL CM CO CR CU CV CY CZ DE DK DO DZ EC EE EG " +
        "ES FI FJ FR GB GF GH GI GP GQ GR GT GY HK HN HR HU ID IE IL IN IQ IS IT JM JO JP KE KR KW LB LC LI LT LU LV LY MA MC MD " +
        "ME MG MK ML MT MU MW MX MY MZ NE NG NI NL NO NZ OM PA PE PF PG PH PK PL PS PT PY QA RO RS RU SA SC SE SG SI SK SM SN SV " +
        "TC TD TH TN TR TT TW TZ UA UG US UY VA VE XK YE ZA ZM ZW"
    ).components(separatedBy: " ")

    /// The device's region, unless TMDB has nothing for it.
    static var automatic: String {
        let region = Locale.current.region?.identifier ?? "US"
        return all.contains(region) ? region : "US"
    }

    static func name(_ code: String) -> String { Locale.current.localizedString(forRegionCode: code) ?? code }
}

/// A service whose app can be opened. Its addresses were checked against the list of addresses that each iPhone app
/// takes (apple-app-site-association): Netflix and Prime Video take a search for the title, the others only a start page.
struct StreamingApp: Equatable {
    /// One address to try. `appOnly`: only the installed app may take it, never the browser.
    struct Step: Equatable {
        var url: URL
        var appOnly: Bool
    }

    let key: String
    let ids: Set<Int>

    static func == (a: StreamingApp, b: StreamingApp) -> Bool { a.key == b.key }

    static let all: [StreamingApp] = [
        StreamingApp(key: "netflix", ids: [8, 175, 1796]), StreamingApp(key: "prime", ids: [9, 10, 119, 2100]),
        // The shop has other offers than the subscription, so it stays a service of its own.
        StreamingApp(key: "appletv", ids: [350]), StreamingApp(key: "applestore", ids: [2]),
        StreamingApp(key: "disney", ids: [337]), StreamingApp(key: "osn", ids: [629]), StreamingApp(key: "shahid", ids: [1715]),
        StreamingApp(key: "starzplay", ids: [630]), StreamingApp(key: "tod", ids: [1750]),
        StreamingApp(key: "crunchyroll", ids: [283]), StreamingApp(key: "mubi", ids: [11]),
    ]

    /// Channels inside Prime Video and Apple TV ("MUBI Amazon Channel") are watched in those apps.
    static func of(_ id: Int, name: String) -> StreamingApp? {
        if let own = all.first(where: { $0.ids.contains(id) }) { return own }
        if name.hasSuffix("Amazon Channel") { return all.first { $0.key == "prime" } }
        if name.hasSuffix("Apple TV Channel") { return all.first { $0.key == "appletv" } }
        return nil
    }

    /// What to open, in this order: the app, then the service's website (Apple TV has no browser, there it's the app or nothing).
    func steps(title: String, series: Bool, country: String, language: String) -> [Step] {
        // "&" and "+" mean something in an address, so only letters and digits stay as they are.
        let q = title.addingPercentEncoding(withAllowedCharacters: .alphanumerics.intersection(CharacterSet(charactersIn: "\u{0}"..."\u{7F}"))) ?? ""
        let lang = language == "ar" ? "ar" : "en"
        let shelf = series ? "series" : "movies"
        func app(_ s: String) -> Step? { URL(string: s).map { Step(url: $0, appOnly: $0.scheme == "https") } }
        func site(_ s: String) -> Step? { URL(string: s).map { Step(url: $0, appOnly: false) } }
        let list: [Step?]
        switch key {
        #if os(tvOS)
        // The Apple TV apps don't take a search.
        case "netflix": list = [app("nflx://")]
        case "prime": list = [app("aiv://")]
        #else
        case "netflix": list = [app("https://www.netflix.com/search?q=\(q)"), app("nflx://"), site("https://www.netflix.com/search?q=\(q)")]
        case "prime": list = [app("https://www.primevideo.com/search?phrase=\(q)"), app("aiv://"), site("https://www.primevideo.com/search?phrase=\(q)")]
        #endif
        case "appletv", "applestore":
            let url = "https://tv.apple.com/\(country.lowercased())/search?term=\(q)"
            list = [app(url), site(url)]
        case "disney": list = [app("https://www.disneyplus.com/"), site("https://www.disneyplus.com/")]
        case "osn": list = [app("https://osnplus.com/"), site("https://osnplus.com/")]
        // Shahid's and TOD's apps don't take their start page, but the shelf with the films or the series.
        case "shahid": list = [app("https://shahid.mbc.net/\(lang)/\(shelf)/"), site("https://shahid.mbc.net/\(lang)")]
        case "starzplay": list = [app("https://starzplay.com/\(lang)"), site("https://starzplay.com/\(lang)")]
        case "tod": list = [app("https://www.tod.tv/\(lang)/\(shelf)/"), site("https://www.tod.tv/\(lang)")]
        case "crunchyroll": list = [app("crunchyroll://"), site("https://www.crunchyroll.com/search?q=\(q)")]
        case "mubi": list = [app("https://mubi.com/showing"), site("https://mubi.com/showing")]
        default: list = []
        }
        return list.compactMap { $0 }
    }
}
