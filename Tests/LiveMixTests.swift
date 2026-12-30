import XCTest
@testable import StreamForge

final class LiveMixTests: XCTestCase {
    func testChannelIDsOfOtherSources() {
        let a = UUID(uuidString: "11111111-2222-3333-4444-555555555555")!
        let b = UUID(uuidString: "11111111-2222-3333-4444-555555555556")!
        let id = LiveMix.id(a, 42)
        XCTAssertTrue(LiveMix.isOther(id))
        XCTAssertFalse(LiveMix.isOther(42))
        XCTAssertEqual(LiveMix.real(id), 42)
        XCTAssertEqual(LiveMix.real(42), 42)
        XCTAssertNotEqual(id, LiveMix.id(b, 42))
        XCTAssertEqual(LiveMix.number(ofChannel: id), LiveMix.number(a))
        // Favorites are saved with it, so it must never change.
        XCTAssertEqual(id, LiveMix.id(a, 42))
    }
}
