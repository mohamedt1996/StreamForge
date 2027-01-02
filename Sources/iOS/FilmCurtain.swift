import SwiftUI
import UIKit

/// Keeps the screen awake while the phone shakes with the film, and dark once nobody has touched it for a while:
/// on most iPhones black costs next to no power. Any touch brings the app back.
@MainActor
final class FilmCurtain {
    static let shared = FilmCurtain()
    private static let after: TimeInterval = 20

    private var awake = false
    private var touched = Date()
    private var window: UIWindow?
    private var timer: Task<Void, Never>?
    private let watcher = TouchWatcher()

    func keepAwake(_ on: Bool) {
        guard on != awake else { return }
        awake = on
        UIApplication.shared.isIdleTimerDisabled = on
        timer?.cancel()
        timer = nil
        guard on else { return open() }
        touched = Date()
        watcher.onTouch = { [weak self] in self?.touched = Date() }
        timer = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                guard !Task.isCancelled, let self else { return }
                self.watch()
                if self.window == nil, Date().timeIntervalSince(self.touched) > Self.after { self.close() }
                // A player on this phone may have let the screen sleep again.
                UIApplication.shared.isIdleTimerDisabled = true
                FilmShaker.shared.update()
            }
        }
    }

    private var scene: UIWindowScene? { UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first { $0.activationState == .foregroundActive } }

    /// Sheets have a window of their own now and then, so this looks again every time.
    private func watch() {
        guard window == nil, let key = scene?.keyWindow, watcher.view !== key else { return }
        watcher.view?.removeGestureRecognizer(watcher)
        key.addGestureRecognizer(watcher)
    }

    private func close() {
        // Somebody who listens to the screen has no use for a dark one.
        guard let scene, !UIAccessibility.isVoiceOverRunning else { return }
        let w = UIWindow(windowScene: scene)
        w.windowLevel = .alert + 1
        w.rootViewController = CurtainController(rootView: CurtainView { [weak self] in self?.open() })
        w.alpha = 0
        w.isHidden = false
        UIView.animate(withDuration: 0.8) { w.alpha = 1 }
        window = w
    }

    private func open() {
        touched = Date()
        guard let w = window else { return }
        window = nil
        UIView.animate(withDuration: 0.25, animations: { w.alpha = 0 }, completion: { _ in w.isHidden = true })
    }
}

/// Sees every touch and leaves it to whoever it is for.
private final class TouchWatcher: UIGestureRecognizer, UIGestureRecognizerDelegate {
    var onTouch: (() -> Void)?

    init() {
        super.init(target: nil, action: nil)
        cancelsTouchesInView = false
        delaysTouchesEnded = false
        delegate = self
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
        onTouch?()
        state = .failed
    }

    func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }
}

private final class CurtainController: UIHostingController<CurtainView> {
    override var prefersStatusBarHidden: Bool { true }
    override var prefersHomeIndicatorAutoHidden: Bool { true }
}

private struct CurtainView: View {
    var open: () -> Void

    var body: some View {
        Color.black.ignoresSafeArea()
            .overlay(alignment: .bottom) {
                // Moves a little every minute, so it doesn't stay in the same pixels for a whole film.
                TimelineView(.periodic(from: .now, by: 60)) { context in
                    let minute = Int(context.date.timeIntervalSince1970 / 60)
                    Text("Tap to show the remote")
                        .font(.footnote).foregroundStyle(.white.opacity(0.28))
                        .padding(.bottom, CGFloat(40 + minute % 5 * 14)).offset(x: CGFloat(minute % 7 - 3) * 10)
                }
            }
            .contentShape(Rectangle())
            .onTapGesture(perform: open)
            .accessibilityAddTraits(.isButton)
    }
}
