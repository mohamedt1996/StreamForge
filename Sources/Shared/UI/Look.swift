import SwiftUI
import Nuke
import NukeUI
import Observation

extension Font {
    /// The app's own lettering, for titles only (Archivo, SIL Open Font License; Resources/Fonts).
    /// It grows with the text size setting, and Arabic falls back to the system's letters.
    static func display(_ size: CGFloat, relativeTo style: Font.TextStyle = .title) -> Font {
        .custom("Archivo-SemiBold", size: size, relativeTo: style)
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
                    .font(.custom("Archivo-SemiBold", fixedSize: Theme.posterWidth * 0.92))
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
