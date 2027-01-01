package com.mohamedt.streamforge

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.mohamedt.streamforge.core.Episode
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.Origin
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.library.Library
import com.mohamedt.streamforge.player.PlaybackRequest
import com.mohamedt.streamforge.player.Player
import com.mohamedt.streamforge.player.PlayerController
import com.mohamedt.streamforge.player.SourcesModel
import com.mohamedt.streamforge.remote.RemoteTv
import com.mohamedt.streamforge.stremio.Addons
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.junit.Test

/** Plays two episodes in the real app and measures the gap between them. Needs scripts/nextbench. Only on the bench branch. */
class NextEpisodeBench {
    private val site = "http://10.0.2.2:8098"
    private val test = InstrumentationRegistry.getInstrumentation()
    private val app get() = test.targetContext.applicationContext

    private fun get(address: String, body: String? = null): String = (URL(address).openConnection() as HttpURLConnection).run {
        connectTimeout = 5000; readTimeout = 15000
        if (body != null) { requestMethod = "POST"; doOutput = true; setRequestProperty("Content-Type", "application/json"); outputStream.use { it.write(body.toByteArray()) } }
        inputStream.bufferedReader().readText()
    }
    private fun log(show: String) = JSONArray(get("$site/log")).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.filter { show in it.getString("path") }
    private fun <T> main(f: suspend () -> T): T = runBlocking { withContext(Dispatchers.Main) { f() } }
    private fun until(seconds: Double, what: () -> Boolean): Long? {
        val end = System.nanoTime() + (seconds * 1e9).toLong()
        while (System.nanoTime() < end) { if (main { what() }) return System.nanoTime(); Thread.sleep(10) }
        return null
    }

    private fun run(name: String, show: String, press: Boolean = false) {
        val item = MediaItem(show, MediaType.SERIES, show, imdbId = show, origin = Origin("tmdb"))
        val episodes = (1..2).map { Episode("$show:1:$it", 1, it, "E$it") }
        val first = main { SourcesModel(item, episodes[0]).also { it.load() }.sorted.firstOrNull() } ?: return say("$name: no source")
        main { Player.play(app, PlaybackRequest(item, episodes[0], first, upcoming = listOf(episodes[1]))) }
        var c: PlayerController? = null
        until(60.0) { c = RemoteTv.player?.takeIf { it.request.item.id == show && it.started && it.positionMs > 1000 }; c != null }
            ?: return say("$name: the first one doesn't start: ${main { RemoteTv.player?.run { error ?: status } }}")
        val p = c!!
        try {
            main { p.seekTo(24_000, exact = true) }
            until(60.0) { p.positionMs in (if (press) 36_000L else 43_000L)..46_000L }
            val seen = log(show)
            val asked = seen.count { it.getString("path").endsWith("$show:1:2.json") }
            val loaded = seen.filter { "/video/$show/2/" in it.getString("path") }.sumOf { it.getLong("sent") }
            val torrents = runCatching { JSONArray(get("http://10.0.2.2:8095/torrents", """{"action":"list"}""")) }.getOrDefault(JSONArray())
            val peers = (0 until torrents.length()).joinToString { torrents.getJSONObject(it).run { "${getString("hash").take(4)} ${optLong("bytes_read_useful_data") / 1_000_000} MB" } }
            val over = if (press) { main { p.playNextEpisode() }; System.nanoTime() } else until(30.0) { p.request.episode == episodes[1] || p.durationMs > 0 && p.positionMs >= p.durationMs - 60 }
            var note = ""
            var on: Long? = null
            var pausedSince = 0L
            val began = System.nanoTime()
            while (on == null && System.nanoTime() - began < 40e9 && main { p.error } == null) {
                on = until(0.5) { p.request.episode == episodes[1] && p.started && p.positionMs in 301..20_000 }
                if (main { p.request.episode == episodes[1] && p.paused && p.durationMs > 0 && !p.started }) {
                    if (pausedSince == 0L) pausedSince = System.nanoTime()
                    if (note.isEmpty() && System.nanoTime() - pausedSince > 4e9) { note = ", STARTED PAUSED (4 s of the wait)"; main { p.setPausedByUser(false) } }
                } else pausedSince = 0
            }
            val wait = if (on != null && over != null) "%.2f s".format((on - over) / 1e9 - 0.3) else "never (${main { p.error }})"
            val at = main { p.positionMs }
            if (on == null) {
                say("$name STUCK: ${main { "episode ${p.request.episode?.number} status ${p.status} paused ${p.paused} buffering ${p.buffering} started ${p.started} at ${p.positionMs} of ${p.durationMs} cached ${p.cachedMs}" }}")
                app.filesDir.listFiles { f -> f.name.startsWith("mpvlog") }!!.maxBy { it.name }.readLines().filter { "[d]" !in it && "swscale" !in it }.takeLast(170).forEach { Log.i("NEXT", "  " + it.take(190)) }
            }
            Thread.sleep(3000)
            say("$name: wait $wait$note; before the end: looked ${asked}x, loaded ${loaded / 1_000_000} MB, torrents [$peers]; looked ${log(show).count { it.getString("path").endsWith("$show:1:2.json") }}x in all; " +
                "3 s later at ${(main { p.positionMs } - at) / 1000.0} s more, buffering ${main { p.buffering }}, saved ${main { Library.progress(item, episodes[1])?.position }}")
        } finally {
            main { RemoteTv.player?.let { } }
            test.runOnMainSync { androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).forEach { it.finish() } }
            until(10.0) { RemoteTv.player == null }
        }
    }

    private fun say(text: String) { Log.i("NEXT", text) }

    private fun prepare() = main {
        Addons.install("$site/addon/manifest.json")
        Settings.update { it.copy(torrentEmbedded = false, remoteTorrServer = "http://10.0.2.2:8095", autoplayNext = true) }
    }

    @Test fun wifi() {
        prepare()
        run("film host, plays to the end", "tt100")
        run("film host, Play Now pressed", "tt101", press = true)
        run("expired link", "tt500")
        run("torrent, same pack", "tt200")
        run("torrent, another one", "tt300")
        run("film host, then only a torrent", "tt400")
        main { Settings.update { it.copy(autoplayNext = false) } }
        run("autoplay off", "tt102", press = true)
        main { Settings.update { it.copy(autoplayNext = true) } }
    }

    /** Many times, to catch what happens rarely. */
    @Test fun often() {
        prepare()
        repeat(9) { i ->
            val off = i % 3 != 2
            main { Settings.update { it.copy(autoplayNext = !off) } }
            run("$i ${if (off) "autoplay off, Next pressed" else "to the end"}", "tt10$i", press = off)
        }
    }

    /** Run after the computer switched the phone's Wi-Fi off. */
    @Test fun mobileData() {
        prepare()
        val metered = app.getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered
        run("mobile data ($metered), film host", "tt110")
        run("mobile data ($metered), torrent", "tt310")
    }
}
