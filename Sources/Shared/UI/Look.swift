import SwiftUI
import Nuke
import NukeUI
import Observation

/// The app's typeface everywhere: Plus Jakarta Sans, the one Stremio uses (SIL Open Font License,
/// Resources/Fonts). It has no Arabic letters, so those come from the system.
///
/// The text styles below replace SwiftUI's own inside this module: `.font(.headline)` and
/// `.font(.caption.weight(.bold))` pick up the typeface without naming it. Sizes are the system's for
/// each platform, and they still follow the text size setting.
extension Font {
    static let appRegular = "PlusJakartaSans-Regular"
    static let appBold = "PlusJakartaSans-Bold"

    /// The system's sizes, asked for once.
    private static let sizes: [UIFont.TextStyle: CGFloat] = {
        let standard = UITraitCollection(preferredContentSizeCategory: .large)
        var out: [UIFont.TextStyle: CGFloat] = [:]
        for s: UIFont.TextStyle in [.title1, .title2, .title3, .headline, .subheadline, .body, .callout, .footnote, .caption1, .caption2] {
            out[s] = UIFont.preferredFont(forTextStyle: s, compatibleWith: standard).pointSize
        }
        #if os(iOS)
        out[.largeTitle] = UIFont.preferredFont(forTextStyle: .largeTitle, compatibleWith: standard).pointSize
        #endif
        return out
    }()

    private static func style(_ style: Font.TextStyle, _ base: UIFont.TextStyle) -> Font {
        .custom(appRegular, size: (sizes[base] ?? 17) * TVTextSize.scale, relativeTo: style)
    }

    #if os(tvOS)
    static var largeTitle: Font { style(.largeTitle, .title1) }
    #else
    static var largeTitle: Font { style(.largeTitle, .largeTitle) }
    #endif
    static var title: Font { style(.title, .title1) }
    static var title2: Font { style(.title2, .title2) }
    static var title3: Font { style(.title3, .title3) }
    static var headline: Font { style(.headline, .headline).weight(.semibold) }
    static var subheadline: Font { style(.subheadline, .subheadline) }
    static var body: Font { style(.body, .body) }
    static var callout: Font { style(.callout, .callout) }
    static var footnote: Font { style(.footnote, .footnote) }
    static var caption: Font { style(.caption, .caption1) }
    static var caption2: Font { style(.caption2, .caption2) }
    /// What `.body` means inside the app. Tests import SwiftUI next to the app, where the plain name is ambiguous.
    static var bodyInApp: Font { .body }

    /// A fixed size, for text that has to fit a shape (initials, badges, keypads).
    static func app(_ size: CGFloat, _ weight: Font.Weight) -> Font {
        .custom(appRegular, fixedSize: size).weight(weight)
    }

    /// Titles.
    static func display(_ size: CGFloat, relativeTo style: Font.TextStyle = .title) -> Font {
        .custom(appBold, size: size * TVTextSize.scale, relativeTo: style)
    }

    /// The same, with its own size for the couch.
    static func display(_ size: CGFloat, tv: CGFloat, relativeTo style: Font.TextStyle = .title) -> Font {
        #if os(tvOS)
        return display(tv, relativeTo: style)
        #else
        return display(size, relativeTo: style)
        #endif
    }
}

/// Settings > Text size on Apple TV, which has no text size setting of its own for apps. Phones and
/// tablets follow the system's. Views that use a text style are drawn again when it changes.
@Observable
final class TVTextSize {
    static let shared = TVTextSize()
    static let choices: [(name: String, scale: Double)] = [("Normal", 1), ("Large", 1.15), ("Larger", 1.3)]
    private static let key = "tvTextScale"

    var value: Double {
        didSet { UserDefaults.standard.set(value, forKey: Self.key) }
    }

    private init() {
        let saved = UserDefaults.standard.double(forKey: Self.key)
        value = (1...1.5).contains(saved) ? saved : 1
    }

    static var scale: CGFloat {
        #if os(tvOS)
        return CGFloat(shared.value)
        #else
        return 1
        #endif
    }
}

/// The parts UIKit draws for SwiftUI: page titles and the tab bar.
@MainActor
enum AppTypeface {
    static func applyToBars() {
        #if os(iOS)
        func font(_ size: CGFloat, _ name: String, _ style: UIFont.TextStyle) -> UIFont? {
            UIFont(name: name, size: size).map { UIFontMetrics(forTextStyle: style).scaledFont(for: $0) }
        }
        if let large = font(32, Font.appBold, .largeTitle) { UINavigationBar.appearance().largeTitleTextAttributes = [.font: large] }
        if let inline = font(17, Font.appBold, .headline) { UINavigationBar.appearance().titleTextAttributes = [.font: inline] }
        if let tab = UIFont(name: "PlusJakartaSans-SemiBold", size: 10) { UITabBarItem.appearance().setTitleTextAttributes([.font: tab], for: .normal) }
        if let segment = UIFont(name: "PlusJakartaSans-SemiBold", size: 13) { UISegmentedControl.appearance().setTitleTextAttributes([.font: segment], for: .normal) }
        #endif
    }
}

extension Theme {
    static let cardRadius: CGFloat = 14
    /// Text on white buttons.
    static let ink = Color(red: 0.05, green: 0.043, blue: 0.086)
    #if os(tvOS)
    static let sectionTitle: CGFloat = 34
    #else
    static let sectionTitle: CGFloat = 19
    #endif
}

extension View {
    /// A thin light edge that separates dark artwork from the dark page.
    func hairline(_ radius: CGFloat = Theme.cardRadius) -> some View {
        overlay(RoundedRectangle(cornerRadius: radius, style: .continuous).strokeBorder(.white.opacity(0.09), lineWidth: 1))
    }

    /// Lets artwork dissolve into whatever is behind it, from `start` (0 = top, 1 = bottom) down.
    func fadeBottom(from start: CGFloat) -> some View {
        mask(LinearGradient(stops: [.init(color: .black, location: 0), .init(color: .black, location: start), .init(color: .clear, location: 1)],
                            startPoint: .top, endPoint: .bottom))
    }

    /// Colours the page with its artwork.
    func ambientBackground(_ url: URL?) -> some View {
        background(AmbientLight(url: url).ignoresSafeArea())
    }
}

/// A blurred, darkened copy of the artwork behind the page. Blurred once at 60 pixels, so scrolling over it costs nothing.
struct AmbientLight: View {
    var url: URL?

    var body: some View {
        ZStack {
            Theme.background
            if let url {
                LazyImage(request: ImageRequest(url: url, processors: [.resize(size: CGSize(width: 60, height: 60), unit: .pixels), .gaussianBlur(radius: 7)])) { state in
                    if let image = state.image {
                        Color.clear
                            .overlay { image.resizable().aspectRatio(contentMode: .fill).scaleEffect(1.25) }
                            .clipped()
                            .opacity(0.45)
                            .transition(.opacity)
                    }
                }
                .pipeline(ImagePipeline.shared)
                .id(url)
                .transition(.opacity)
                LinearGradient(stops: [.init(color: Theme.background.opacity(0.25), location: 0),
                                       .init(color: Theme.background.opacity(0.55), location: 0.6),
                                       .init(color: Theme.background, location: 1)], startPoint: .top, endPoint: .bottom)
            }
        }
        .animation(.easeInOut(duration: 0.6), value: url)
        .accessibilityHidden(true)
    }
}

/// The artwork Home is lit with. Kept apart from the page's own state, so a new slide redraws the light and not the rows.
@MainActor
@Observable
final class HomeLight {
    var url: URL?
}

struct HomeLightView: View {
    var light: HomeLight
    var body: some View { AmbientLight(url: light.url) }
}

/// The main action over artwork: white, so it reads on any picture.
struct ProminentButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var enabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.headline)
            .foregroundStyle(Theme.ink)
            .frame(maxWidth: .infinity, minHeight: 50)
            .background(.white, in: RoundedRectangle(cornerRadius: Theme.cardRadius, style: .continuous))
            .opacity(enabled ? (configuration.isPressed ? 0.8 : 1) : 0.45)
            .scaleEffect(configuration.isPressed ? 0.98 : 1)
            .animation(.easeOut(duration: 0.15), value: configuration.isPressed)
    }
}

/// The second action next to it: see-through.
struct GlassButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.headline)
            .foregroundStyle(.white)
            .frame(maxWidth: .infinity, minHeight: 50)
            .background(.white.opacity(configuration.isPressed ? 0.26 : 0.16), in: RoundedRectangle(cornerRadius: Theme.cardRadius, style: .continuous))
            .hairline()
            .animation(.easeOut(duration: 0.15), value: configuration.isPressed)
    }
}

/// Icon over a short label, for the actions under a title's Play button.
struct ActionLabel: View {
    var title: String
    var icon: String

    var body: some View {
        VStack(spacing: 7) {
            Image(systemName: icon).font(.system(size: 22, weight: .medium)).frame(height: 26)
            Text(title.localizedUI).font(.caption.weight(.medium)).lineLimit(1).minimumScaleFactor(0.8).foregroundStyle(.white.opacity(0.8))
        }
        .frame(maxWidth: .infinity, minHeight: 58)
        .contentShape(Rectangle())
    }
}

struct PlayGlyph: View {
    var size: CGFloat = 28

    var body: some View {
        Image(systemName: "play.fill")
            .font(.system(size: size * 0.42, weight: .bold))
            .foregroundStyle(Theme.ink)
            .offset(x: size * 0.04)
            .frame(width: size, height: size)
            .background(.white, in: Circle())
            .accessibilityHidden(true)
    }
}

/// A chart position: the number stands behind the poster's edge.
struct Ranked<Content: View>: View {
    var rank: Int?
    @ViewBuilder var content: Content

    var body: some View {
        if let rank {
            ZStack(alignment: .topLeading) {
                Text("\(rank)")
                    .font(.app(Theme.posterWidth * 0.92, .heavy))
                    .tracking(Theme.posterWidth * -0.07)
                    .lineLimit(1)
                    .fixedSize()
                    .foregroundStyle(LinearGradient(colors: [.white.opacity(0.95), .white.opacity(0.25)], startPoint: .top, endPoint: .bottom))
                    .frame(height: Theme.posterHeight, alignment: .bottomLeading)
                    .accessibilityHidden(true)
                content.padding(.leading, Theme.posterWidth * (rank >= 10 ? 0.62 : 0.4))
            }
        } else {
            content
        }
    }
}

/// How far the programme is, along the whole lower edge of its card.
struct AiringLine: View {
    var fraction: Double?

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                Color.white.opacity(0.08)
                if let fraction { Theme.accent.frame(width: geo.size.width * max(0, min(1, fraction))) }
            }
        }
        .frame(height: 3)
    }
}

extension Date {
    /// "24 min left", or "Until 21:30" when it is still long.
    var timeLeftText: String {
        let minutes = max(1, Int(timeIntervalSinceNow / 60))
        return minutes >= 90
            ? String(format: "Until %@".localizedUI, formatted(date: .omitted, time: .shortened))
            : String(format: "%lld min left".localizedUI, minutes)
    }
}
