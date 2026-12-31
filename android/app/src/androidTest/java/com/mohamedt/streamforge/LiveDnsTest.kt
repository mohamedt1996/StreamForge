package com.mohamedt.streamforge

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.mohamedt.streamforge.core.ControlD
import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.player.Mpv
import com.mohamedt.streamforge.player.MpvListener
import com.mohamedt.streamforge.torrent.TorrServer
import java.net.InetAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Channels with Control D's real "p2" filter; films and the torrent engine without. Needs scripts/dnsbench/net.py as the emulator's DNS. */
class LiveDnsTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun say(s: String) { Log.i("LIVE", "DNS $s") }

    private fun fetch(client: OkHttpClient, url: String) = runCatching {
        client.newCall(Request.Builder().url(url).build()).execute().use { "${it.code}, ${it.body.bytes().size} bytes" }
    }.getOrElse { "FAILS (${it.javaClass.simpleName})" }

    /** The app's own player, sound only: a test has no screen for it. */
    private inner class Player : MpvListener {
        val mpv = Mpv(context, this).apply { dropVideo(); set("ao", "null") }
        override fun onProperty(name: String, value: Any?) {}
        override fun onEvent(id: Int) {}
        val at get() = mpv.double("time-pos") ?: 0.0
        fun plays(seconds: Int = 25): Boolean {
            val until = System.currentTimeMillis() + seconds * 1000
            while (System.currentTimeMillis() < until) { if (at > 0.5) return true; Thread.sleep(100) }
            return false
        }
    }

    @After fun off() = ControlD.disable()

    @Test fun channelsOnly() = runBlocking {
        withContext(Dispatchers.IO) {
            ControlD.enable("p2")
            say("on: ${ControlD.current}")
            for (name in listOf("doubleclick.net", "film.sfbench.example.com")) {
                val own = runCatching { InetAddress.getByName(name).hostAddress }.getOrNull()
                val app = fetch(Http.client, "http://$name:8099/channels.txt"); val live = fetch(Http.live, "http://$name:8099/channels.txt")
                say("$name for the app: $own | request: $app | as a channel: $live")
                assertTrue(app.startsWith("200")); assertTrue(live.startsWith("FAILS"))
            }
            assertTrue(fetch(Http.live, "https://example.com/").startsWith("200"))
        }
        val channel = Player()
        channel.mpv.load("https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8", live = true)
        val on = channel.plays()
        say("channel: ${if (on) "plays" else "DOESN'T PLAY"}")
        assertTrue(on)
        val before = channel.at
        for (name in listOf("doubleclick.net", "film.sfbench.example.com")) {
            val film = Player(); val catchup = Player()
            film.mpv.load("http://$name:8099/plain.mp4")
            catchup.mpv.load("http://$name:8099/h264-ts/i.m3u8", live = false, tv = true)
            val filmOn = film.plays(); val otherOn = catchup.plays(8)
            say("$name: as a film ${if (filmOn) "plays" else "DOESN'T PLAY"}, as a channel ${if (otherOn) "PLAYS" else "is stopped"}")
            assertTrue(filmOn); assertFalse(otherOn)
        }
        // The app's own torrent engine, while the channel plays.
        TorrServer.startEmbeddedIfNeeded()
        say("torrent engine: ${if (TorrServer.embeddedRunning) "started" else "NOT STARTED ${TorrServer.lastError}"}")
        assertTrue(TorrServer.embeddedRunning)
        val trackers = listOf("http://doubleclick.net:8098/blocked-by-controld/announce", "http://tracker.sfbench.example.com:8098/unknown-to-controld/announce")
            .joinToString("") { "&tr=" + java.net.URLEncoder.encode(it, "UTF-8") }
        val added = Http.text("${TorrServer.baseUrl}/torrents", method = "POST",
            body = """{"action":"add","link":"magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=bench$trackers","save_to_db":false}""")
        say("torrent: ${added.take(120)}")
        kotlinx.coroutines.delay(25_000)
        say("the channel went on for ${(channel.at - before).toInt()} s meanwhile")
        assertTrue(channel.at - before > 20)
        say("the check says: ${withContext(Dispatchers.IO) { ControlD.diagnose("http://doubleclick.net:8099/h264-ts/i.m3u8")?.text }}")
        ControlD.pause()
        val free = Player()
        free.mpv.load("http://doubleclick.net:8099/h264-ts/i.m3u8", live = true)
        val freeOn = free.plays()
        say("Play without Control D: ${if (freeOn) "plays" else "DOESN'T PLAY"}")
        assertTrue(freeOn)
        assertEquals("", ControlD.playerProxy)
    }
}
