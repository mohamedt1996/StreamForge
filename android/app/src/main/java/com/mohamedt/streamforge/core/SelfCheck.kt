package com.mohamedt.streamforge.core

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.dispatcharr.ChannelAddresses
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.metadata.Tmdb
import com.mohamedt.streamforge.stremio.Addons
import com.mohamedt.streamforge.sync.ServerSync
import com.mohamedt.streamforge.torrent.StartEstimator
import com.mohamedt.streamforge.torrent.TorrServer
import com.mohamedt.streamforge.torrent.TorrentSource
import com.mohamedt.streamforge.torrent.TorrentStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URI
import kotlin.coroutines.resume

enum class CheckState { RUNNING, GOOD, WEAK, BAD, UNUSED }

/** One line of the check: what was found, and what to do about it. */
data class CheckLine(val id: String, val title: String, val state: CheckState = CheckState.RUNNING, val found: String? = null, val fix: String? = null)

/** What a torrent that won't play looks like after a few seconds of trying. */
data class TorrentLook(val hasFiles: Boolean, val peers: Int, val seeders: Int, val bytesPerSecond: Double, val neededPerSecond: Double?)

/** "Is everything working?": looks at each part StreamForge needs, and says what to do about the ones that don't answer. */
class SelfCheck(private val context: Context, private val torrent: TorrentSource? = null, private val minutes: Int? = null) {
    val lines = mutableStateListOf<CheckLine>()
    var running by mutableStateOf(false)
        private set
    /** The speed test downloads 27 MB: on mobile data only when asked. */
    var speedSkipped by mutableStateOf(false)
        private set

    val problems get() = lines.count { it.state == CheckState.BAD || it.state == CheckState.WEAK }

    private fun set(line: CheckLine) {
        val i = lines.indexOfFirst { it.id == line.id }
        if (i >= 0) lines[i] = line else lines += line
    }

    suspend fun run() {
        running = true
        speedSkipped = false
        lines.clear()
        // The torrent that stopped comes first: that is the question being asked.
        if (torrent != null) lines += CheckLine("torrent", "This torrent")
        listOf("internet" to "Internet", "server" to "Your Dispatcharr server", "away" to "Channels without your server", "addons" to "Addons", "engine" to "Torrent engine", "tmdb" to "Artwork and details", "sync" to "Sync server", "space" to "Free space", "speed" to "Connection speed")
            .forEach { (id, title) -> lines += CheckLine(id, title) }
        try {
            coroutineScope {
                launch { check("internet") { internet() } }
                launch { check("server") { server() } }
                launch { check("away") { away() } }
                launch { check("addons") { addons() } }
                launch { check("tmdb") { tmdb() } }
                launch { check("sync") { sync() } }
                launch { check("space") { space() } }
                launch {
                    check("engine") { engine() }
                    if (torrent != null) check("torrent") { torrent(torrent) }
                }
            }
            // On its own at the end: it would slow the others down.
            val internet = lines.first { it.id == "internet" }.state
            when {
                internet == CheckState.BAD -> set(CheckLine("speed", "Connection speed", CheckState.UNUSED, "Not tested, because the internet didn't answer."))
                metered() -> { speedSkipped = true; set(CheckLine("speed", "Connection speed", CheckState.UNUSED, "Not tested on mobile data. The test downloads about 27 MB.")) }
                else -> speed()
            }
        } finally {
            running = false
        }
    }

    suspend fun speed() {
        speedSkipped = false
        set(CheckLine("speed", "Connection speed"))
        check("speed") { speedLine(StartEstimator.runSpeedTest()) }
    }

    private suspend fun check(id: String, look: suspend () -> CheckLine) {
        val title = lines.first { it.id == id }.title
        set(try {
            look()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CheckLine(id, title, CheckState.BAD, e.message)
        }.copy(title = title))
    }

    private suspend fun internet(): CheckLine {
        val began = System.currentTimeMillis()
        val ok = runCatching { Http.text("https://speed.cloudflare.com/__down?bytes=1000", timeoutSeconds = 8) }.isSuccess
        val ms = System.currentTimeMillis() - began
        return if (ok) CheckLine("internet", "", CheckState.GOOD, tr("Answers in %s ms", ms))
        else CheckLine("internet", "", CheckState.BAD, tr("No answer"), "Check the Wi-Fi or cable of this device, and restart the router if other devices have no internet either.")
    }

    private suspend fun server(): CheckLine {
        val client = DispatcharrRepo.client ?: return CheckLine("server", "", CheckState.UNUSED, tr("Not set up"))
        val host = host(client.server.baseUrl)
        val began = System.currentTimeMillis()
        val failure = runCatching { client.liveCategories() }.exceptionOrNull()
        if (failure is CancellationException) throw failure
        val ms = System.currentTimeMillis() - began
        if (failure == null) return if (DispatcharrRepo.channels.isEmpty() && DispatcharrRepo.movieItems.isEmpty()) {
            CheckLine("server", "", CheckState.WEAK, tr("It answers, but this account has no channels or movies."), "Give your user a channel profile in Dispatcharr, or refresh the playlist there.")
        } else CheckLine("server", "", CheckState.GOOD, tr("%s channels, %s movies, %s series", DispatcharrRepo.channels.size, DispatcharrRepo.movieItems.size, DispatcharrRepo.seriesItems.size) + " · $ms ms")
        return serverProblem(failure, host, isLocal(host))
    }

    /** Whether channels play while the home server can't be reached. */
    private fun away(): CheckLine {
        val server = DispatcharrRepo.client?.server ?: return CheckLine("away", "", CheckState.UNUSED, tr("Not set up"))
        if (!ChannelAddresses.isPlaylist(server)) return CheckLine("away", "", CheckState.UNUSED, tr("These channels come through Dispatcharr, so they need your server."))
        val saved = ChannelAddresses.count(server.id)
        return if (saved > 0) CheckLine("away", "", CheckState.GOOD, tr("%s channels saved on this device", saved))
        else CheckLine("away", "", CheckState.WEAK, tr("No channels are saved on this device."),
            "Update your sync server, then open StreamForge once at home or with Tailscale connected. Channels with an address on your home network always need the server.")
    }

    private suspend fun addons(): CheckLine = coroutineScope {
        val on = Addons.addons.filter { it.enabled }
        if (on.isEmpty()) return@coroutineScope CheckLine("addons", "", CheckState.WEAK, tr("No addons are on"), "Add or turn on an addon in Settings > Addons to find streams.")
        val silent = on.map { a -> async { a.name.takeIf { runCatching { Http.text(Addons.manifestUrl(a), timeoutSeconds = 12) }.isFailure } } }.awaitAll().filterNotNull()
        if (silent.isEmpty()) CheckLine("addons", "", CheckState.GOOD, tr("All %s answer", on.size))
        else CheckLine("addons", "", if (silent.size == on.size) CheckState.BAD else CheckState.WEAK, tr("No answer from %s", silent.joinToString(", ")),
            "Addons run on other people's servers and are sometimes down for a while. If it stays silent, install it again from its own page.")
    }

    private suspend fun engine(): CheckLine {
        if (!TorrServer.configured) return CheckLine("engine", "", CheckState.UNUSED, tr("Not set up"), if (torrent != null) "Set a TorrServer address in Settings > Torrents and downloads." else null)
        val health = TorrServer.ensureRunning()
        if (health.reachable) return CheckLine("engine", "", CheckState.GOOD, listOfNotNull(tr(if (health.restarted) "It had stopped and was started again" else "Running"), TorrServer.version()?.take(30)).joinToString(" · "))
        return CheckLine("engine", "", CheckState.BAD, TorrServer.lastError ?: tr("No answer"),
            if (TorrServer.embedded) "Close StreamForge completely and open it again. If that doesn't help, restart the device." else "Check that your TorrServer is on, and its address in Settings > Torrents and downloads.")
    }

    private suspend fun torrent(source: TorrentSource): CheckLine {
        if (lines.first { it.id == "engine" }.state != CheckState.GOOD) return CheckLine("torrent", "", CheckState.BAD, tr("The torrent engine isn't running, so nothing can be downloaded."), "See \"Torrent engine\" below.")
        var status: TorrentStatus = TorrServer.add(source)
        val hash = status.hash.ifEmpty { source.infoHash }
        var best = status.downloadSpeed
        // Peers need a moment to be found.
        withTimeoutOrNull(15_000) {
            while (!status.hasMetadata) {
                delay(1_000)
                status = TorrServer.status(hash)
                set(CheckLine("torrent", "This torrent", CheckState.RUNNING, tr("%s peers", status.activePeers)))
            }
        }
        if (status.hasMetadata) coroutineScope {
            // The engine only downloads what somebody reads, so read a little of it.
            val reader = launch(Dispatchers.IO) { runCatching { drain(TorrServer.resolve(source) {}.first) } }
            var good = 0
            for (second in 1..14) {
                delay(1_000)
                status = TorrServer.status(hash)
                best = maxOf(best, status.downloadSpeed)
                set(CheckLine("torrent", "This torrent", CheckState.RUNNING, tr("%s peers", status.activePeers) + " · " + rate(best)))
                if (best > 3_000_000 && ++good >= 2) break
            }
            reader.cancel()
        }
        val file = source.fileIdx?.let { i -> status.files.firstOrNull { it.id == i + 1 } } ?: status.videoFiles.maxByOrNull { it.length }
        val needed = if (file != null && file.length > 0) file.length / ((minutes?.takeIf { it > 0 } ?: 100) * 60.0) else null
        return torrentLine(TorrentLook(status.hasMetadata, status.activePeers, status.seeders, best, needed))
    }

    private suspend fun drain(url: String) = suspendCancellableCoroutine<Unit> { done ->
        val call = Http.client.newCall(Request.Builder().url(url).apply { TorrServer.authHeaders.forEach { (k, v) -> header(k, v) } }.build())
        done.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (done.isActive) done.resume(Unit) }
            override fun onResponse(call: Call, response: Response) {
                val buffer = ByteArray(64 * 1024)
                runCatching { response.use { r -> r.body.byteStream().use { input -> while (done.isActive && input.read(buffer) >= 0) Unit } } }
                if (done.isActive) done.resume(Unit)
            }
        })
    }

    private suspend fun tmdb(): CheckLine {
        if (!Tmdb.configured) return CheckLine("tmdb", "", CheckState.UNUSED, tr("No TMDB key"), "With a free TMDB key you get better artwork, trailers and the release calendar.")
        return try {
            Tmdb.raw("configuration")
            CheckLine("tmdb", "", CheckState.GOOD, tr("TMDB answers"))
        } catch (e: HttpException) {
            if (e.code == 401) CheckLine("tmdb", "", CheckState.BAD, tr("TMDB refused the key"), "Check the TMDB key in Settings > Artwork and Trakt.")
            else CheckLine("tmdb", "", CheckState.WEAK, tr("TMDB has a problem right now"), "Nothing to do here. Artwork comes back by itself.")
        }
    }

    private suspend fun sync(): CheckLine {
        if (!ServerSync.signedIn) return CheckLine("sync", "", CheckState.UNUSED, tr("Not set up"))
        val ok = runCatching { Http.text(ServerSync.serverUrl.trimEnd('/') + "/healthz", timeoutSeconds = 8) }.let { it.isSuccess || it.exceptionOrNull() is HttpException }
        return if (ok) CheckLine("sync", "", CheckState.GOOD, ServerSync.status)
        else CheckLine("sync", "", CheckState.BAD, tr("Can't reach %s", host(ServerSync.serverUrl)), if (com.mohamedt.streamforge.sync.HomeServer.isHome(ServerSync.serverUrl)) ServerSync.HOME_HELP else "Check that your sync server is on. Changes made here are kept and sent when it is back.")
    }

    private fun space(): CheckLine {
        val free = context.filesDir.usableSpace
        val text = tr("%s free", if (free >= 1_000_000_000) "%.1f GB".format(free / 1e9) else "${free / 1_000_000} MB")
        return if (free > 700_000_000) CheckLine("space", "", CheckState.GOOD, text)
        else CheckLine("space", "", if (free < 200_000_000) CheckState.BAD else CheckState.WEAK, text, "Delete downloads or apps you don't use. Android slows down and stops apps when it runs out of space.")
    }

    private fun metered() = context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true

    companion object {
        fun rate(bytesPerSecond: Double): String = if (bytesPerSecond >= 1_000_000) "%.1f MB/s".format(bytesPerSecond / 1e6) else "${(bytesPerSecond / 1000).toInt()} KB/s"

        private fun host(url: String) = runCatching { URI(url).host }.getOrNull() ?: url

        fun isLocal(host: String) = host.endsWith(".local") || host.startsWith("127.") || !host.contains('.') || host.startsWith("192.168.") || host.startsWith("10.") ||
            Regex("^172\\.(1[6-9]|2\\d|3[01])\\.").containsMatchIn(host)

        fun serverProblem(e: Throwable, host: String, local: Boolean): CheckLine = when {
            e is HttpException && (e.code == 401 || e.code == 403) || e.message?.contains("password", ignoreCase = true) == true ->
                CheckLine("server", "", CheckState.BAD, tr("It refused the username or password"), "Sign in again in Settings > Server and Live TV.")
            e is HttpException -> CheckLine("server", "", CheckState.BAD, tr("It answered with error %s", e.code), "The server is on but has a problem. Restart Dispatcharr, or ask whoever runs it.")
            local -> CheckLine("server", "", CheckState.BAD, tr("Can't reach %s", host), "This address only works on your home network. Check that this device is on the same Wi-Fi and that the server is on.")
            else -> CheckLine("server", "", CheckState.BAD, tr("Can't reach %s", host), "Check that the server is on and that its address is right.")
        }

        fun torrentLine(t: TorrentLook): CheckLine {
            fun line(state: CheckState, found: String, fix: String?) = CheckLine("torrent", "", state, found, fix)
            val speed = tr("%s peers", t.peers) + " · " + rate(t.bytesPerSecond)
            return when {
                t.peers == 0 -> line(CheckState.BAD, tr("Nobody is sharing it right now"), "Choose another source, one with more seeders.")
                !t.hasFiles -> line(CheckState.BAD, tr("The others sharing it don't answer") + " · " + tr("%s peers", t.peers), "Choose another source, one with more seeders.")
                t.bytesPerSecond < 30_000 -> line(CheckState.BAD, tr("Nothing arrives") + " · " + speed, "Choose another source. If no torrent downloads, your network or DNS may be blocking torrents.")
                t.neededPerSecond != null && t.bytesPerSecond < t.neededPerSecond * 1.1 -> line(CheckState.WEAK, tr("Too slow for this file") + " · " + speed + " · " + tr("needs %s", rate(t.neededPerSecond)), "Choose a smaller file, such as 1080p instead of 4K, or one with more seeders.")
                else -> line(CheckState.GOOD, tr("It downloads fine now") + " · " + speed, "Close this and press Try again.")
            }
        }

        fun speedLine(bytesPerSecond: Double?): CheckLine {
            if (bytesPerSecond == null) return CheckLine("speed", "", CheckState.WEAK, tr("The test didn't finish"), "Try again in a minute.")
            val mbit = bytesPerSecond * 8 / 1e6
            val text = "%.0f Mbit/s".format(mbit)
            return when {
                mbit >= 25 -> CheckLine("speed", "", CheckState.GOOD, text + " · " + tr("enough for 4K"))
                mbit >= 8 -> CheckLine("speed", "", CheckState.GOOD, text + " · " + tr("enough for HD, tight for 4K"))
                else -> CheckLine("speed", "", CheckState.WEAK, text + " · " + tr("slow for HD"), "Move closer to the router, use a cable, or choose 720p sources.")
            }
        }
    }
}
