package com.mohamedt.streamforge.remote

import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The phone remote's handshake (docs/REMOTE.md). No Android classes, so it runs in plain tests. */
internal object RemoteCrypto {
    private val random = SecureRandom()

    fun nonce(): ByteArray = ByteArray(32).also(random::nextBytes)

    fun newKeys(): KeyPair = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }

    private val curve: ECParameterSpec by lazy {
        AlgorithmParameters.getInstance("EC").run { init(ECGenParameterSpec("secp256r1")); getParameterSpec(ECParameterSpec::class.java) }
    }

    private fun BigInteger.fixed(): ByteArray {
        val raw = toByteArray()
        return ByteArray(32).also { out ->
            val n = minOf(32, raw.size)
            raw.copyInto(out, 32 - n, raw.size - n)
        }
    }

    /** 0x04 ‖ x ‖ y */
    fun encode(keys: KeyPair): ByteArray = (keys.public as ECPublicKey).w.let { byteArrayOf(4) + it.affineX.fixed() + it.affineY.fixed() }

    fun shared(mine: PrivateKey, theirs: ByteArray): ByteArray {
        require(theirs.size == 65 && theirs[0] == 4.toByte()) { "Bad key" }
        val x = BigInteger(1, theirs.copyOfRange(1, 33))
        val y = BigInteger(1, theirs.copyOfRange(33, 65))
        // A point off the curve could leak the private key; not every provider checks.
        val p = (curve.curve.field as ECFieldFp).p
        require(x < p && y < p && y.multiply(y).mod(p) == x.pow(3).add(curve.curve.a.multiply(x)).add(curve.curve.b).mod(p)) { "Bad key" }
        val key = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), curve))
        return KeyAgreement.getInstance("ECDH").run { init(mine); doPhase(key, true); generateSecret() }
    }

    fun sha256(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run { parts.forEach(::update); digest() }

    fun hkdf(secret: ByteArray, salt: ByteArray, info: ByteArray): ByteArray {
        fun mac(key: ByteArray, vararg data: ByteArray) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); data.forEach(::update); doFinal() }
        return mac(mac(salt, secret), info, byteArrayOf(1))
    }

    fun commitment(phoneKey: ByteArray, phoneNonce: ByteArray) = sha256(phoneKey, phoneNonce)

    /** The six digits on both screens. */
    fun code(phoneKey: ByteArray, tvKey: ByteArray, phoneNonce: ByteArray, tvNonce: ByteArray): String {
        val hash = sha256("streamforge-remote-code".toByteArray(), phoneKey, tvKey, phoneNonce, tvNonce)
        val n = ByteBuffer.wrap(hash).int.toLong() and 0xffffffffL
        return (n % 1_000_000).toString().padStart(6, '0')
    }

    fun pairKey(secret: ByteArray, phoneNonce: ByteArray, tvNonce: ByteArray, phoneId: String, tvId: String) =
        hkdf(secret, phoneNonce + tvNonce, "streamforge-remote-pair$phoneId|$tvId".toByteArray())

    /** Keys for (what the phone sends, what the TV sends). */
    fun sessionKeys(pairKey: ByteArray, secret: ByteArray, phoneNonce: ByteArray, tvNonce: ByteArray): Pair<ByteArray, ByteArray> {
        val material = pairKey + secret
        val salt = phoneNonce + tvNonce
        return hkdf(material, salt, "streamforge-remote-phone".toByteArray()) to hkdf(material, salt, "streamforge-remote-tv".toByteArray())
    }
}

/** One direction of an encrypted connection: every message has its own number. Not thread safe. */
internal class RemoteSeal(key: ByteArray) {
    private val secret = SecretKeySpec(key, "AES")
    private var count = 0L

    private fun cipher(mode: Int) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, secret, GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).putLong(count).array()))
    }

    fun seal(plain: ByteArray): ByteArray = cipher(Cipher.ENCRYPT_MODE).doFinal(plain).also { count++ }

    /** Throws when the frame is forged, repeated or out of order. */
    fun open(sealed: ByteArray): ByteArray = cipher(Cipher.DECRYPT_MODE).doFinal(sealed).also { count++ }
}

internal object RemoteFrames {
    const val MAX = 1 shl 20
    /** Before the other side proved who it is. */
    const val MAX_HANDSHAKE = 4096

    fun write(out: OutputStream, body: ByteArray) {
        require(body.size <= MAX) { "Too long" }
        out.write(ByteBuffer.allocate(4 + body.size).putInt(body.size).put(body).array())
        out.flush()
    }

    /** Null at the end of the stream. */
    fun read(input: InputStream, max: Int): ByteArray? {
        val head = exactly(input, 4) ?: return null
        val size = ByteBuffer.wrap(head).int
        if (size < 0 || size > max) throw java.io.IOException("Bad frame")
        return exactly(input, size)
    }

    private fun exactly(input: InputStream, n: Int): ByteArray? {
        val out = ByteArray(n)
        var at = 0
        while (at < n) {
            val r = input.read(out, at, n - at)
            if (r < 0) return null
            at += r
        }
        return out
    }
}
