package com.mohamedt.streamforge.remote

import com.mohamedt.streamforge.core.obj
import com.mohamedt.streamforge.core.parseJson
import com.mohamedt.streamforge.core.str
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Who this device is to the other one. */
internal class RemoteSelf(val id: String, val name: String)

/** A socket before and after the handshake (docs/REMOTE.md). Blocking: never on the main thread. */
internal class RemoteLink(private val socket: Socket) {
    private val input = socket.getInputStream()
    private val output = socket.getOutputStream()
    private var sending: RemoteSeal? = null
    private var receiving: RemoteSeal? = null
    private var proven = false
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "remote-write").apply { isDaemon = true } }
    private val closed = AtomicBoolean()

    init {
        socket.tcpNoDelay = true
        socket.soTimeout = 15_000
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        writer.shutdown()
        runCatching { socket.close() }
    }

    val isClosed get() = closed.get()

    /** Queued: safe from the main thread once the handshake is over. */
    fun send(message: JsonObject) {
        if (isClosed) return
        runCatching { writer.execute { if (runCatching { write(message) }.isFailure) close() } }
    }

    /** Sends [message], then closes. */
    fun finish(message: JsonObject) {
        if (isClosed) return
        runCatching { writer.execute { runCatching { write(message) }; close() } }
    }

    /** Data after a byte that no message begins with. Waits until it has left; false when the other side is gone. */
    fun sendData(data: ByteArray): Boolean {
        if (isClosed) return false
        return try {
            writer.submit(java.util.concurrent.Callable {
                val seal = sending ?: return@Callable false
                RemoteFrames.write(output, seal.seal(byteArrayOf(DATA) + data))
                true
            }).get()
        } catch (e: InterruptedException) {
            throw e
        } catch (_: Exception) {
            close()
            false
        }
    }

    private fun write(message: JsonObject) {
        val body = message.toString().toByteArray()
        RemoteFrames.write(output, sending?.seal(body) ?: body)
    }

    /** The next message, or data sent with [sendData]. */
    fun readAny(): Any {
        val body = RemoteFrames.read(input, RemoteFrames.MAX) ?: throw IOException("Closed")
        val plain = (receiving ?: throw IOException("Bad message")).open(body)
        proven = true
        if (plain.firstOrNull() == DATA) return plain.copyOfRange(1, plain.size)
        return parseJson(String(plain)).obj() ?: throw IOException("Bad message")
    }

    fun read(): JsonObject {
        val body = RemoteFrames.read(input, if (proven) RemoteFrames.MAX else RemoteFrames.MAX_HANDSHAKE) ?: throw IOException("Closed")
        val seal = receiving ?: return parseJson(String(body)).obj() ?: throw IOException("Bad message")
        val plain = seal.open(body)
        proven = true
        return parseJson(String(plain)).obj() ?: throw IOException("Bad message")
    }

    private companion object { const val DATA: Byte = 1 }

    /** People take their time to compare the numbers. */
    fun waitLonger(ms: Int) { socket.soTimeout = ms }

    private fun JsonObject.bytes(key: String, size: Int): ByteArray {
        val b = str(key)?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        if (b?.size != size) throw IOException("Bad $key")
        return b
    }

    private fun ByteArray.text(): String = Base64.getEncoder().encodeToString(this)

    class Pairing(val otherId: String, val otherName: String, val code: String, val key: ByteArray)

    // MARK: Phone

    /** Id and name of whoever listens there; the id is null for a TV app that doesn't know the question yet. */
    fun phoneWho(): Pair<String?, String?> {
        write(buildJsonObject { put("t", "who"); put("v", 1) })
        val answer = read()
        if (answer.str("t") !in listOf("who", "bye")) throw IOException("Bad answer")
        return answer.str("id")?.take(64) to answer.str("name")?.take(60)
    }

    fun phonePair(me: RemoteSelf): Pairing {
        val keys = RemoteCrypto.newKeys()
        val mine = RemoteCrypto.encode(keys)
        val nonce = RemoteCrypto.nonce()
        write(buildJsonObject { put("t", "pair"); put("v", 1); put("id", me.id); put("name", me.name); put("commit", RemoteCrypto.commitment(mine, nonce).text()) })
        val answer = read()
        if (answer.str("t") != "pair") throw IOException(answer.str("t") ?: "Bad answer")
        val theirs = answer.bytes("key", 65)
        val theirNonce = answer.bytes("nonce", 32)
        val tvId = answer.str("id") ?: throw IOException("No id")
        val secret = RemoteCrypto.shared(keys.private, theirs)
        write(buildJsonObject { put("t", "reveal"); put("key", mine.text()); put("nonce", nonce.text()) })
        return Pairing(tvId, answer.str("name") ?: "TV", RemoteCrypto.code(mine, theirs, nonce, theirNonce),
            RemoteCrypto.pairKey(secret, nonce, theirNonce, me.id, tvId))
    }

    /** False when the TV no longer knows this phone. */
    fun phoneHello(me: RemoteSelf, tvId: String, pairKey: ByteArray, purpose: String? = null): Boolean {
        val keys = RemoteCrypto.newKeys()
        val nonce = RemoteCrypto.nonce()
        write(buildJsonObject { put("t", "hello"); put("v", 1); put("id", me.id); put("key", RemoteCrypto.encode(keys).text()); put("nonce", nonce.text()); purpose?.let { put("for", it) } })
        val answer = read()
        if (answer.str("t") == "unknown") return false
        if (answer.str("t") != "hello" || answer.str("id") != tvId) throw IOException("Another TV")
        val secret = RemoteCrypto.shared(keys.private, answer.bytes("key", 65))
        val (fromPhone, fromTv) = RemoteCrypto.sessionKeys(pairKey, secret, nonce, answer.bytes("nonce", 32))
        sending = RemoteSeal(fromPhone)
        receiving = RemoteSeal(fromTv)
        write(buildJsonObject { put("t", "ready") })
        return true
    }

    // MARK: TV

    /** The first message of a phone: `pair` or `hello`. */
    fun tvPair(me: RemoteSelf, first: JsonObject): Pairing {
        val phoneId = first.str("id")?.take(64) ?: throw IOException("No id")
        val commit = first.bytes("commit", 32)
        val keys = RemoteCrypto.newKeys()
        val mine = RemoteCrypto.encode(keys)
        val nonce = RemoteCrypto.nonce()
        write(buildJsonObject { put("t", "pair"); put("v", 1); put("id", me.id); put("name", me.name); put("key", mine.text()); put("nonce", nonce.text()) })
        val reveal = read()
        val theirs = reveal.bytes("key", 65)
        val theirNonce = reveal.bytes("nonce", 32)
        if (!MessageDigest.isEqual(commit, RemoteCrypto.commitment(theirs, theirNonce))) throw IOException("Changed its key")
        val secret = RemoteCrypto.shared(keys.private, theirs)
        return Pairing(phoneId, (first.str("name") ?: "Phone").take(40), RemoteCrypto.code(theirs, mine, theirNonce, nonce),
            RemoteCrypto.pairKey(secret, theirNonce, nonce, phoneId, me.id))
    }

    /** Returns once the phone proved that it holds [pairKey]. */
    fun tvHello(me: RemoteSelf, first: JsonObject, pairKey: ByteArray) {
        val theirs = first.bytes("key", 65)
        val theirNonce = first.bytes("nonce", 32)
        val keys = RemoteCrypto.newKeys()
        val nonce = RemoteCrypto.nonce()
        val secret = RemoteCrypto.shared(keys.private, theirs)
        write(buildJsonObject { put("t", "hello"); put("v", 1); put("id", me.id); put("key", RemoteCrypto.encode(keys).text()); put("nonce", nonce.text()) })
        val (fromPhone, fromTv) = RemoteCrypto.sessionKeys(pairKey, secret, theirNonce, nonce)
        sending = RemoteSeal(fromTv)
        receiving = RemoteSeal(fromPhone)
        if (read().str("t") != "ready") throw IOException("Not ready")
    }
}

/** Where phones find a TV without searching by name (docs/REMOTE.md). */
internal object RemoteAddress {
    const val PORT = 47180

    /** This device's own address on the home network. */
    fun mine(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
            .flatMap { n -> n.inetAddresses.asSequence().filter { it is Inet4Address && it.isSiteLocalAddress }.map { n.name to it.hostAddress } }
            // Not a hotspot or a virtual network when there is a real one.
            .sortedBy { (name, _) -> if (name.startsWith("wlan") || name.startsWith("eth")) 0 else 1 }.firstOrNull()?.second
    }.getOrNull()

    /** The other addresses of a home network: the last number differs. */
    fun neighbours(mine: String): List<String> {
        val base = mine.substringBeforeLast('.')
        return (1..254).map { "$base.$it" }.filter { it != mine }
    }

    /** "192.168.1.20" or "192.168.1.20:47180", as typed; null when it can't be an address. */
    fun parse(text: String): Pair<String, Int>? {
        // Arabic keyboards type their own digits.
        val t = text.trim().map { if (it.isDigit()) '0' + Character.digit(it, 10) else it }.joinToString("").replace(',', '.').replace('٫', '.')
        val parts = t.split(":")
        val port = if (parts.size == 2) parts[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null else PORT
        val numbers = parts[0].split(".").map { it.toIntOrNull() ?: return null }
        if (parts.size > 2 || numbers.size != 4 || numbers.any { it !in 0..255 }) return null
        return numbers.joinToString(".") to port
    }
}

/** The devices this one is paired with, their keys encrypted by the Android Keystore. */
internal class RemotePairs(private val pref: String) {
    data class Pair(val id: String, val name: String, val key: ByteArray)

    private val prefs get() = com.mohamedt.streamforge.core.Store.prefs

    fun all(): List<Pair> = parseJson(prefs.getString(pref, null) ?: return emptyList()).obj()?.mapNotNull { (id, v) ->
        val o = v.obj() ?: return@mapNotNull null
        val stored = o.str("key") ?: return@mapNotNull null
        val key = if (com.mohamedt.streamforge.core.SecretBox.isSealed(stored)) com.mohamedt.streamforge.core.SecretBox.open(stored) else stored
        key?.let { Pair(id, o.str("name") ?: "", Base64.getDecoder().decode(it)) }
    }.orEmpty()

    fun find(id: String?): Pair? = all().firstOrNull { it.id == id }

    fun save(id: String, name: String, key: ByteArray) {
        val plain = Base64.getEncoder().encodeToString(key)
        val entry = buildJsonObject { put("name", name); put("key", com.mohamedt.streamforge.core.SecretBox.seal(plain) ?: plain) }
        write(raw() + (id to entry))
    }

    fun remove(id: String) = write(raw() - id)

    private fun raw(): Map<String, kotlinx.serialization.json.JsonElement> = parseJson(prefs.getString(pref, null) ?: "").obj().orEmpty()
    private fun write(map: Map<String, kotlinx.serialization.json.JsonElement>) = prefs.edit().putString(pref, JsonObject(map).toString()).apply()

    companion object {
        /** A random name for this install. */
        fun myId(): String = com.mohamedt.streamforge.core.Store.prefs.run {
            getString("remote.id", null) ?: java.util.UUID.randomUUID().toString().also { edit().putString("remote.id", it).apply() }
        }
    }
}
