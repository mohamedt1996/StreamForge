import SwiftUI
import XCTest
@testable import StreamForge

/// The bundled typeface has to load, and SwiftUI has to find its heavier faces from `.weight()`.
@MainActor
final class AppFontTests: XCTestCase {
    private func width(_ font: Font, _ text: String = "Continue Watching 2160p") -> CGFloat {
        ImageRenderer(content: Text(text).font(font).fixedSize()).uiImage?.size.width ?? 0
    }

    func testEveryFaceIsInTheApp() {
        for face in ["Regular", "Medium", "SemiBold", "Bold", "ExtraBold"] {
            XCTAssertNotNil(UIFont(name: "PlusJakartaSans-\(face)", size: 17), face)
        }
    }

    func testTextStylesUseTheTypeface() {
        let size = UIFont.preferredFont(forTextStyle: .body, compatibleWith: UITraitCollection(preferredContentSizeCategory: .large)).pointSize
        XCTAssertEqual(width(.bodyInApp), width(.custom("PlusJakartaSans-Regular", fixedSize: size)), accuracy: 1)
        XCTAssertNotEqual(width(.bodyInApp), width(.system(size: size)), accuracy: 1)
    }

    func testWeightsPickTheirOwnFace() {
        for (weight, face) in [(Font.Weight.semibold, "SemiBold"), (.bold, "Bold"), (.heavy, "ExtraBold")] {
            XCTAssertEqual(width(.app(40, weight)), width(.custom("PlusJakartaSans-\(face)", fixedSize: 40)), accuracy: 1, face)
        }
    }
}
