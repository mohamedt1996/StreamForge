import Foundation
import CryptoKit

/// The phone remote's handshake (docs/REMOTE.md). Tests/RemoteTests.swift and Android's RemoteTests.kt
/// check the same values, so both apps derive the same keys.
enum RemoteCrypto {
    struct BadMessage: Error {}

    static func nonce() -> Data { Data((0..<32).map { _ in UInt8.random(in: 0...255) }) }

    static func shared(_ mine: P256.KeyAgreement.PrivateKey, _ theirs: Data) throws -> Data {
        // CryptoKit refuses points that aren't on the curve.
        let key = try P256.KeyAgreement.PublicKey(x963Representation: theirs)
        return try mine.sharedSecretFromKeyAgreement(with: key).withUnsafeBytes { Data($0) }
    }

    static func hkdf(_ secret: Data, salt: Data, info: String) -> Data {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: secret), salt: salt, info: Data(info.utf8), outputByteCount: 32)
            .withUnsafeBytes { Data($0) }
    }

    static func commitment(phoneKey: Data, phoneNonce: Data) -> Data { Data(SHA256.hash(data: phoneKey + phoneNonce)) }

    /// The six digits on both screens.
    static func code(phoneKey: Data, tvKey: Data, phoneNonce: Data, tvNonce: Data) -> String {
        let hash = SHA256.hash(data: Data("streamforge-remote-code".utf8) + phoneKey + tvKey + phoneNonce + tvNonce)
        let n = hash.prefix(4).reduce(UInt32(0)) { $0 << 8 | UInt32($1) }
        return String(format: "%06d", Int(n % 1_000_000))
    }

    static func pairKey(secret: Data, phoneNonce: Data, tvNonce: Data, phoneID: String, tvID: String) -> Data {
        hkdf(secret, salt: phoneNonce + tvNonce, info: "streamforge-remote-pair\(phoneID)|\(tvID)")
    }

    static func sessionKeys(pairKey: Data, secret: Data, phoneNonce: Data, tvNonce: Data) -> (phone: Data, tv: Data) {
        let salt = phoneNonce + tvNonce
        return (hkdf(pairKey + secret, salt: salt, info: "streamforge-remote-phone"), hkdf(pairKey + secret, salt: salt, info: "streamforge-remote-tv"))
    }
}

/// One direction of an encrypted connection: every message has its own number.
struct RemoteSeal {
    private let key: SymmetricKey
    private var count: UInt64 = 0

    init(_ key: Data) { self.key = SymmetricKey(data: key) }

    private func nonce() throws -> AES.GCM.Nonce {
        try AES.GCM.Nonce(data: Data(count: 4) + withUnsafeBytes(of: count.bigEndian) { Data($0) })
    }

    mutating func seal(_ plain: Data) throws -> Data {
        let box = try AES.GCM.seal(plain, using: key, nonce: nonce())
        count += 1
        return box.ciphertext + box.tag
    }

    /// Throws when the frame is forged, repeated or out of order.
    mutating func open(_ sealed: Data) throws -> Data {
        guard sealed.count >= 16 else { throw RemoteCrypto.BadMessage() }
        let box = try AES.GCM.SealedBox(nonce: nonce(), ciphertext: sealed.dropLast(16), tag: sealed.suffix(16))
        let plain = try AES.GCM.open(box, using: key)
        count += 1
        return plain
    }
}
