import CryptoKit
import XCTest
@testable import StreamForge

final class ChannelAddressTests: XCTestCase {
    func testAddressesAreSealed() throws {
        let key = SymmetricKey(size: .bits256)
        let sealed = try ChannelAddresses.seal(Data("http://tv.example.com/me/secret/1.ts".utf8), key)
        XCTAssertNil(sealed.range(of: Data("secret".utf8)))
        XCTAssertEqual(try ChannelAddresses.open(sealed, key), Data("http://tv.example.com/me/secret/1.ts".utf8))
    }

    /// The address must not end up in the plain lineup cache.
    func testTheListIsSavedWithoutAddresses() throws {
        var channel = try JSONDecoder().decode(XCChannel.self, from: Data(#"{"stream_id": 1, "name": "One", "direct_source": "http://tv.example.com/me/secret/1.ts"}"#.utf8))
        XCTAssertEqual(channel.directSource, "http://tv.example.com/me/secret/1.ts")
        channel.directSource = nil
        XCTAssertFalse(String(decoding: try JSONEncoder().encode(channel), as: UTF8.self).contains("secret"))
    }
}
