import SwiftUI

enum Theme {
    static let surface = Color(white: 1, opacity: 0.06), surfaceHigh = Color(white: 1, opacity: 0.11)
    static let accent = Color(red: 0.55, green: 0.36, blue: 0.96)
    static let accentGradient = LinearGradient(colors: [accent, accent], startPoint: .topLeading, endPoint: .bottomTrailing)
    static let gutter: CGFloat = 16
}
enum F: Hashable { case favorites, recents, sports, all, category(String) }
let variant = Int(ProcessInfo.processInfo.environment["V"] ?? "0") ?? 0

struct Page: View {
    @State private var filter: F = .all
    @State private var query = ""
    @State private var opened = false

    var body: some View {
        Group { content }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Color.black)
            .navigationTitle("Live TV \(variant)")
            .modifier(Refresh(on: variant != 3))
            .onAppear { opened = true }
    }

    @ViewBuilder private var content: some View {
        #if os(tvOS)
        HStack(alignment: .top, spacing: 40) {
            ScrollView {
                VStack(alignment: .leading, spacing: 6) {
                    HStack(spacing: 12) {
                        Button {} label: { Label("Guide", systemImage: "calendar") }
                        Button {} label: { Label("Multiview", systemImage: "rectangle.split.2x2") }
                    }.font(.callout.weight(.semibold)).padding(.bottom, 10)
                    Text("default"); row
                    Text("tint white"); row.tint(.white)
                    Text("tint nil"); row.tint(nil)
                    Text("foreground white"); row.foregroundStyle(.white)
                    Text("bordered"); row.buttonStyle(.bordered)
                    Text("bordered, tint nil"); row.buttonStyle(.bordered).tint(nil)
                    Text("plain"); row.buttonStyle(.plain)
                    chips(true)
                }.padding(.vertical, 20)
            }.frame(width: 420)
            list
        }.padding(.horizontal, 60)
        #else
        VStack(spacing: 0) {
            if variant == 1 { reader(leading: true) } else {
                HStack(spacing: 8) {
                    Button {} label: {
                        Image(systemName: "line.3.horizontal.decrease").font(.subheadline.weight(.bold)).frame(width: 44, height: 38).background(Theme.surface, in: Capsule())
                    }.buttonStyle(.plain).padding(.leading, Theme.gutter)
                    reader(leading: false)
                }
            }
            list
        }.searchable(text: $query, prompt: "Filter channels")
        #endif
    }

    private var row: some View {
        HStack(spacing: 10) {
            Button {} label: { Label("Filter", systemImage: "line.3.horizontal.decrease").labelStyle(.titleAndIcon).lineLimit(1) }
            Button {} label: { Image(systemName: "xmark") }
        }
    }

    private func reader(leading: Bool) -> some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) { chips(false) }.padding(leading ? .horizontal : .trailing, Theme.gutter).padding(.vertical, 8)
            }
            .onAppear {
                switch variant {
                case 2: break
                case 4: Task { try? await Task.sleep(nanoseconds: 100_000_000); proxy.scrollTo(filter, anchor: .center) }
                case 5: proxy.scrollTo(filter)
                default: proxy.scrollTo(filter, anchor: .center)
                }
            }
            .onChange(of: filter) { withAnimation { proxy.scrollTo(filter, anchor: .center) } }
        }
    }

    @ViewBuilder private func chips(_ v: Bool) -> some View {
        chip(.favorites, "Favorites", "star.fill", v); chip(.recents, "Recent", "clock", v); chip(.sports, "Sports", "sportscourt", v); chip(.all, "All Channels", "square.grid.2x2", v)
        ForEach(["News", "Movies", "Sports", "General", "Documentary"], id: \.self) { chip(.category($0), $0, nil, v) }
    }

    private func chip(_ f: F, _ title: String, _ icon: String?, _ vertical: Bool) -> some View {
        let selected = filter == f
        return Button { filter = f } label: {
            HStack(spacing: 8) {
                if let icon { Image(systemName: icon).frame(width: 20) }
                Text(title).lineLimit(1)
                if vertical { Spacer(); Text("4").font(.caption) }
            }
            .font(.subheadline.weight(selected ? .bold : .medium)).padding(.horizontal, vertical ? 12 : 14).padding(.vertical, 10)
            .frame(maxWidth: vertical ? .infinity : nil, alignment: .leading)
            .background { RoundedRectangle(cornerRadius: vertical ? 10 : 20, style: .continuous).fill(selected ? AnyShapeStyle(Theme.accentGradient) : AnyShapeStyle(Theme.surface)) }
            .clipShape(RoundedRectangle(cornerRadius: vertical ? 10 : 20, style: .continuous))
        }
        .buttonStyle(.plain).id(f)
        #if os(iOS)
        .listRowBackground(Color.clear).listRowInsets(EdgeInsets(top: 2, leading: 8, bottom: 2, trailing: 8))
        #endif
        .contextMenu { if case .category = f { Button("Hide") {} } }
    }

    private var list: some View {
        ScrollView { LazyVStack { ForEach(0..<20) { n in Text("Channel \(n)").frame(maxWidth: .infinity).padding().background(Theme.surface) } }.padding(16) }
    }
}

struct Refresh: ViewModifier {
    var on: Bool
    func body(content: Content) -> some View { if on { content.refreshable { try? await Task.sleep(nanoseconds: 1_000_000_000) } } else { content } }
}

@main struct Mini: App {
    @State private var ready = variant < 10
    var body: some Scene {
        WindowGroup {
            NavigationStack {
                Page()
                #if os(iOS)
                    .navigationBarTitleDisplayMode(.inline)
                #endif
            }
            .preferredColorScheme(.dark).tint(Theme.accent)
            .task {
                try? await Task.sleep(nanoseconds: 4_000_000_000)
                func walk(_ v: UIView, _ out: inout [String]) {
                    if let s = v as? UIScrollView { out.append("frame \(s.frame) offset \(s.contentOffset) size \(s.contentSize) inset \(s.adjustedContentInset)") }
                    v.subviews.forEach { walk($0, &out) }
                }
                var out: [String] = []
                UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows).forEach { walk($0, &out) }
                try? out.joined(separator: "\n").write(toFile: "/tmp/mini/v\(variant).txt", atomically: true, encoding: .utf8)
            }
        }
    }
}
