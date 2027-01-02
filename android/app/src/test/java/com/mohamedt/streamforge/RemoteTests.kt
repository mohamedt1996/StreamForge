package com.mohamedt.streamforge

import com.mohamedt.streamforge.core.str
import com.mohamedt.streamforge.remote.RemoteAddress
import com.mohamedt.streamforge.remote.RemoteCrypto
import com.mohamedt.streamforge.remote.RemoteLink
import com.mohamedt.streamforge.remote.RemoteSeal
import com.mohamedt.streamforge.remote.RemoteSelf
import com.mohamedt.streamforge.remote.RemoteWire
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteTests {
    private fun bytes(n: Int, from: Int) = ByteArray(n) { (it + from).toByte() }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    /** The same values are in the Apple tests (Tests/RemoteTests.swift), so both apps derive the same keys. */
    @Test fun derivesTheSameKeysAsApple() {
        val phoneKey = bytes(65, 1); val tvKey = bytes(65, 2); val phoneNonce = bytes(32, 3); val tvNonce = bytes(32, 4); val secret = bytes(32, 5)
        val pair = RemoteCrypto.pairKey(secret, phoneNonce, tvNonce, "phone", "tv")
        val (p, t) = RemoteCrypto.sessionKeys(pair, secret, phoneNonce, tvNonce)
        val seal = RemoteSeal(p)
        seal.seal("first".toByteArray())
        assertEquals(EXPECTED, listOf(RemoteCrypto.commitment(phoneKey, phoneNonce).hex(), RemoteCrypto.code(phoneKey, tvKey, phoneNonce, tvNonce),
            pair.hex(), p.hex(), t.hex(), seal.seal("second".toByteArray()).hex()).joinToString("\n"))
    }

    private fun <A, B> talk(phone: (RemoteLink) -> A, tv: (RemoteLink) -> B): Pair<A, B> {
        val pool = Executors.newFixedThreadPool(2)
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val b = pool.submit(Callable { tv(RemoteLink(server.accept())) })
            val a = pool.submit(Callable { phone(RemoteLink(Socket(InetAddress.getLoopbackAddress(), server.localPort))) })
            return try { a.get() to b.get() } finally { pool.shutdownNow() }
        }
    }

    private val phone = RemoteSelf("phone-id", "Phone")
    private val tv = RemoteSelf("tv-id", "TV")

    @Test fun pairsThenTalks() {
        val (a, b) = talk({ it.phonePair(phone) }, { it.tvPair(tv, it.read()) })
        assertEquals(a.code, b.code)
        assertTrue(a.code.length == 6)
        assertArrayEquals(a.key, b.key)
        assertEquals("TV", a.otherName)
        assertEquals("phone-id", b.otherId)

        val (fromTv, fromPhone) = talk({ link ->
            assertTrue(link.phoneHello(phone, "tv-id", a.key))
            link.send(buildJsonObject { put("t", "ping") })
            link.read().str("t")
        }, { link ->
            link.tvHello(tv, link.read(), b.key)
            link.read().str("t").also { link.send(buildJsonObject { put("t", "pong") }) }
        })
        assertEquals("pong", fromTv)
        assertEquals("ping", fromPhone)
    }

    @Test fun sendsSoundBetweenMessages() {
        val key = bytes(32, 9)
        val sound = ByteArray(70_000) { it.toByte() }
        val (got, _) = talk({ link ->
            assertTrue(link.phoneHello(phone, "tv-id", key, "sound"))
            listOf(link.readAny(), link.readAny(), link.readAny()).also { link.close() }
        }, { link ->
            val first = link.read()
            assertEquals("sound", first.str("for"))
            link.tvHello(tv, first, key)
            link.send(buildJsonObject { put("t", "sound") })
            assertTrue(link.sendData(sound))
            link.send(buildJsonObject { put("t", "pong") })
            // Until the phone has read it all.
            runCatching { link.read() }
        })
        assertEquals("sound", (got[0] as kotlinx.serialization.json.JsonObject).str("t"))
        assertArrayEquals(sound, got[1] as ByteArray)
        assertEquals("pong", (got[2] as kotlinx.serialization.json.JsonObject).str("t"))
    }

    @Test fun readsATypedAddress() {
        assertEquals("192.168.1.20" to 47180, RemoteAddress.parse(" 192.168.1.20 "))
        assertEquals("10.0.0.5" to 5000, RemoteAddress.parse("10.0.0.5:5000"))
        assertEquals("192.168.1.20" to 47180, RemoteAddress.parse("١٩٢٫١٦٨٫١٫٢٠"))
        for (bad in listOf("", "192.168.1", "192.168.1.256", "192.168.1.2:0", "192.168.1.2:x", "tv.local", "1.2.3.4.5")) assertNull(bad, RemoteAddress.parse(bad))
        assertEquals(253, RemoteAddress.neighbours("192.168.1.20").size)
    }

    @Test fun saysWhoItIs() {
        val (who, first) = talk({ it.phoneWho() }) { tv -> tv.read().also { tv.finish(buildJsonObject { put("t", "who"); put("id", "abc"); put("name", "Living room") }) } }
        assertEquals("abc" to "Living room", who)
        assertEquals("who", first.str("t"))
        // A TV app from before the question existed.
        assertEquals(null to null, talk({ it.phoneWho() }) { tv -> tv.read(); tv.finish(buildJsonObject { put("t", "bye") }) }.first)
    }

    @Test fun refusesAnotherKey() {
        val tvSide = talk({ link -> runCatching { link.phoneHello(phone, "tv-id", bytes(32, 1)); link.read() } },
            { link -> runCatching { link.tvHello(tv, link.read(), bytes(32, 2)) }.also { link.close() } })
        assertTrue(tvSide.first.isFailure)
        assertTrue(tvSide.second.isFailure)
    }

    @Test fun refusesRepeatedAndForgedFrames() {
        val key = bytes(32, 9)
        val out = RemoteSeal(key)
        val one = out.seal("a".toByteArray())
        val two = out.seal("b".toByteArray())
        assertThrows(Exception::class.java) { RemoteSeal(key).open(two) }
        val into = RemoteSeal(key)
        assertEquals("a", String(into.open(one)))
        assertThrows(Exception::class.java) { into.open(one) }
        assertEquals("b", String(into.open(two)))
    }

    @Test fun refusesPointsOffTheCurve() {
        val keys = RemoteCrypto.newKeys()
        assertThrows(Exception::class.java) { RemoteCrypto.shared(keys.private, byteArrayOf(4) + bytes(64, 1)) }
    }

    @Test fun keepsFilesOfThePhoneToItself() {
        assertTrue(RemoteWire.reachable("http://192.168.1.10:9191/live/1.ts"))
        assertTrue(RemoteWire.reachable("https://example.com/a b.mkv"))
        assertFalse(RemoteWire.reachable("file:///data/film.mkv"))
        assertFalse(RemoteWire.reachable("content://downloads/1"))
        assertFalse(RemoteWire.reachable("http://127.0.0.1:8090/stream"))
        assertFalse(RemoteWire.reachable("http://localhost:8090/stream"))
    }

    private companion object {
        const val EXPECTED = "8f0564936d67bf6590fb9c3d18ad15fa04188124e2311d2af58bee957420f7c7\n" +
            "127166\n" +
            "255f06be895307c33e0323a96fc7ce548a4596c2200b5d78323b5415408887b9\n" +
            "8cee3842967d34d7e1b6d392bbd4e843a42014eeb5c25c3f714d9592dce96411\n" +
            "696bd1b042388098c7d5d7a73557e58e376fdf61c4eeef519262cad34bb1e24e\n" +
            "4c5d6138ee084556fe992bdbcc8dcfedb5c0d6462818"
    }
}
