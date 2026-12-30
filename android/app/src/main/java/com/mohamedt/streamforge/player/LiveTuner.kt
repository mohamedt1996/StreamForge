package com.mohamedt.streamforge.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.dispatcharr.ChannelAddresses
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.sync.ServerSync
import com.mohamedt.streamforge.torrent.StartEstimator
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Request

/** How a live channel is opened: the address, or a list of the app's own with one quality of it. */
class LivePlan(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    /** [url] is a list written by [LiveTuner]. */
    val ownList: Boolean = false,
    /** Found without asking the home server. When it fails, the server may know a newer address. */
    val fromMemory: Boolean = false,
    val master: HlsMaster? = null,
    val index: Int = 0,
    val slow: Boolean = false,
)

/** Finds out what a playlist channel offers before the player opens it. See [HlsMaster] for why. */
object LiveTuner {
    /** Only for the lists the app writes itself, which are files that point to the network. */
    const val LIST_OPTIONS = "protocol_whitelist=[file,crypto,data,http,https,tcp,tls,httpproxy],http_multiple=0"
    /** Until a connection's speed is known: enough for 720p. */
    private const val CAREFUL = 4_000_000.0

    /**
     * [url] is the channel's saved address ([ChannelAddresses]), or the one on the sync server to ask for the
     * address of today. [tile]: one of several channels on screen. Dispatcharr's channels are one stream each and
     * come back unchanged.
     */
    suspend fun plan(channelId: Long?, url: String, tile: Boolean = false): LivePlan {
        val source = channelId?.let { DispatcharrRepo.liveSource(it) }
        if (source == null || !ChannelAddresses.isPlaylist(source.server)) return LivePlan(url)
        val home = source.client.liveUrl(source.id)
        val canAsk = !ServerSync.homeUnreachable
        return runInterruptible(Dispatchers.IO) {
            val began = System.nanoTime()
            if (url == home) {
                val saved = source.client.savedUrl(source.id)
                val now = ask(url, saved)
                val first = now ?: saved ?: return@runInterruptible LivePlan(url)
                return@runInterruptible read(first, now == null, tile, began) ?: LivePlan(first, fromMemory = now == null)
            }
            read(url, true, tile, began) ?: run {
                // The saved address didn't answer: the server may know a newer one.
                val newer = if (canAsk && home != null) ask(home, url)?.takeIf { it != url } else null
                if (newer == null) LivePlan(url, fromMemory = true) else read(newer, false, tile, began) ?: LivePlan(newer)
            }
        }
    }

    /** Null when the address didn't answer. */
    private fun read(address: String, saved: Boolean, tile: Boolean, began: Long): LivePlan? {
        val asIs = LivePlan(address, fromMemory = saved)
        if (address in streams || !HlsMaster.mayBeList(address)) return asIs
        val page = look(address) ?: return null
        return when (val found = page.text?.let { HlsMaster.parse(it, page.url) }) {
            null -> asIs.also { streams += address }
            HlsMaster.Found.Single -> write(HlsMaster.wrap(page.url))?.let { LivePlan(it, page.headers, ownList = true, fromMemory = saved) } ?: asIs
            is HlsMaster.Found.Master -> {
                val far = System.nanoTime() - began > 600_000_000L
                val speed = if (tile) minOf(expected(far) ?: CAREFUL, CAREFUL) else expected(far)
                val plan = LivePlan(address, page.headers, fromMemory = saved, master = found.master, slow = far || speed != null && speed <= CAREFUL)
                open(plan, found.master.choose(speed)) ?: asIs
            }
        }
    }

    /**
     * The channel's own address, from the sync server. Null when it answers something else. Without a
     * [saved] address to fall back on there is time to wait, and nothing to play when it can't be reached.
     */
    private fun ask(homeUrl: String, saved: String?): String? {
        val client = Http.client.newBuilder().followRedirects(false).followSslRedirects(false).callTimeout(if (saved == null) 20 else 5, TimeUnit.SECONDS).build()
        return try {
            client.newCall(Request.Builder().url(homeUrl).build()).execute().use { r ->
                if (r.isRedirect) r.header("Location")?.let { r.request.url.resolve(it)?.toString() ?: it } else null
            }
        } catch (e: IOException) {
            if (saved == null) throw IOException("The channel isn't responding.", e)
            null
        }
    }

    /** The same channel in another quality. */
    fun open(plan: LivePlan, index: Int): LivePlan? {
        val master = plan.master ?: return null
        val file = write(master.only(index, Settings.values.audioLanguage, plan.slow)) ?: return null
        return LivePlan(file, plan.headers, ownList = true, plan.fromMemory, master, index, plan.slow)
    }

    /** Addresses that turned out to be no list, so they aren't opened twice again. */
    private val streams: MutableSet<String> = ConcurrentHashMap.newKeySet()

    // MARK: Looking

    private class Page(val url: String, val text: String?, val headers: Map<String, String>)

    /** Null when nothing usable answered. A page without text is something else than a list. */
    private fun look(url: String): Page? {
        val jar = Jar()
        val client = Http.client.newBuilder().cookieJar(jar).connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS).build()
        val request = runCatching { Request.Builder().url(url).header("User-Agent", Settings.values.userAgent.ifEmpty { "StreamForge/1.0 (Android; mpv)" }).build() }
            .getOrNull() ?: return null
        return try {
            client.newCall(request).execute().use { r ->
                if (!r.isSuccessful) return null
                val at = r.request.url.toString()
                val type = r.header("Content-Type").orEmpty().lowercase()
                if ((type.startsWith("video/") || type.startsWith("audio/")) && "mpegurl" !in type) return Page(at, null, emptyMap())
                val source = r.body.source()
                if (!source.request(7)) return Page(at, null, emptyMap())
                val head = source.peek().readByteArray(7).decodeToString()
                if (!head.trimStart('\uFEFF').startsWith("#EXT")) return Page(at, null, emptyMap())
                val text = StringBuilder()
                while (text.length < 512 * 1024) {
                    val line = source.readUtf8Line() ?: break
                    text.append(line).append('\n')
                    // One stream's list: the player reads the rest itself.
                    if (line.startsWith("#EXTINF") || line.startsWith("#EXT-X-TARGETDURATION")) break
                }
                // Some channels hand out their pass here, as a cookie.
                val cookies = jar.sentTo(r.request.url)
                Page(at, text.toString(), if (cookies.isEmpty()) emptyMap() else mapOf("Cookie" to cookies))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            null
        }
    }

    private class Jar : CookieJar {
        private val all = mutableListOf<Cookie>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) { synchronized(all) { all.removeAll { o -> cookies.any { it.name == o.name && it.domain == o.domain } }; all += cookies } }
        override fun loadForRequest(url: HttpUrl) = synchronized(all) { all.filter { it.matches(url) } }
        fun sentTo(url: HttpUrl) = synchronized(all) { all.filter { it.domain == url.host || (!it.hostOnly && url.host.endsWith("." + it.domain)) } }.joinToString("; ") { "${it.name}=${it.value}" }
    }

    // MARK: The app's own lists

    private val folder: File get() = File(Store.context.cacheDir, "live").apply { mkdirs() }

    private fun write(text: String): String? = runCatching {
        val dir = folder
        // The player reads a list once, when it opens it.
        val old = System.currentTimeMillis() - 10 * 60_000
        dir.listFiles()?.forEach { if (it.lastModified() < old) it.delete() }
        File.createTempFile("live", ".m3u8", dir).apply { writeText(text) }.path
    }.getOrNull()

    // MARK: Speed

    private fun link(): String {
        val cm = Store.context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val vpn = cm?.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        return StartEstimator.linkType() + if (vpn) "-vpn" else ""
    }

    /** Bits per second, learned on this kind of connection within half a day; null when there's no reason for care. */
    private fun expected(far: Boolean): Double? {
        if (Settings.values.liveQuality == "best") return null
        val link = link()
        remembered(link)?.let { return it }
        return if (far || link.startsWith("cellular") || link.endsWith("-vpn")) CAREFUL else null
    }

    private fun remembered(link: String): Double? =
        Store.prefs.getFloat("live.speed.$link", 0f).toDouble().takeIf { it > 0 && System.currentTimeMillis() - Store.prefs.getLong("live.speed.at.$link", 0) in 0..12 * 3_600_000L }

    /** [isLimit]: the connection gave no more than this. Otherwise it only shows what is possible at least. */
    fun learned(speed: Double, isLimit: Boolean) {
        val link = link()
        if (!isLimit && (remembered(link) ?: 0.0) >= speed) return
        Store.prefs.edit().putFloat("live.speed.$link", speed.toFloat()).putLong("live.speed.at.$link", System.currentTimeMillis()).apply()
    }

    val adapts: Boolean get() = Settings.values.liveQuality != "best"
}
