import SwiftUI

/// In Settings: every part of StreamForge, checked one after the other.
struct SelfCheckView: View {
    @State private var check = SelfCheck()

    var body: some View {
        ScrollView {
            SelfCheckLines(check: check)
                .frame(maxWidth: maxWidth)
                .padding(.horizontal, Theme.gutter)
                .padding(.vertical, 16)
                .frame(maxWidth: .infinity)
        }
        .screenBackground()
        .navigationTitle("Is everything working?")
    }

    #if os(tvOS)
    private let maxWidth: CGFloat = 1300
    #else
    private let maxWidth: CGFloat = 700
    #endif
}

struct SelfCheckLines: View {
    var check: SelfCheck
    @State private var run = 0

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(summary).font(.title3.weight(.bold)).padding(.bottom, 2)
            ForEach(check.lines) { line in
                #if os(tvOS)
                // A line can take the focus, so the remote can scroll through them.
                Button {} label: { row(line) }.cardButtonStyle()
                #else
                row(line)
                #endif
            }
            HStack(spacing: 12) {
                Button { run += 1 } label: { Label("Check again", systemImage: "arrow.clockwise") }
                    .disabled(check.isRunning)
                if check.speedSkipped && !check.isRunning {
                    Button("Test the speed") { Task { await check.speed() } }
                }
            }
            .buttonStyle(.bordered)
            .padding(.top, 8)
        }
        .task(id: run) { await check.run() }
    }

    private var summary: String {
        switch check.problems {
        case 0: return (check.isRunning ? "Checking…" : "Everything works").localizedUI
        case 1: return "1 thing needs attention".localizedUI
        default: return String(format: "%@ things need attention".localizedUI, String(check.problems))
        }
    }

    private func row(_ line: CheckLine) -> some View {
        HStack(alignment: .top, spacing: 12) {
            sign(line.state).frame(width: 26, height: 26)
            VStack(alignment: .leading, spacing: 3) {
                Text(line.title.localizedUI).font(.subheadline.weight(.semibold))
                if let found = line.found { Text(found).font(.footnote).foregroundStyle(Theme.secondaryText) }
                if let fix = line.fix { Text(fix.localizedUI).font(.footnote) }
            }
            .multilineTextAlignment(.leading)
            Spacer(minLength: 0)
        }
        .foregroundStyle(.white)
        .padding(13)
        .background(Theme.surface, in: RoundedRectangle(cornerRadius: Theme.cardRadius, style: .continuous))
        .hairline()
        .accessibilityElement(children: .combine)
    }

    @ViewBuilder
    private func sign(_ state: CheckLine.State) -> some View {
        switch state {
        case .running: ProgressView().tint(.white)
        case .good: badge("checkmark", Color(red: 0.20, green: 0.76, blue: 0.48), "Works")
        case .weak: badge("exclamationmark", Color(red: 0.91, green: 0.64, blue: 0.23), "Needs attention")
        case .bad: badge("xmark", Theme.live, "Doesn't work")
        case .unused: badge("minus", .white.opacity(0.16), "Not used")
        }
    }

    private func badge(_ icon: String, _ color: Color, _ label: String) -> some View {
        Image(systemName: icon)
            .font(.system(size: 13, weight: .bold))
            .foregroundStyle(.white)
            .frame(width: 26, height: 26)
            .background(color, in: Circle())
            .accessibilityLabel(label.localizedUI)
    }
}
