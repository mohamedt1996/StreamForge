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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Request

/** How a live channel is opened: the address, or a list of the app's own with one quality of it. */
data class LivePlan(
    val url: String,
    /** The channel's own, also when [url] is a list of the app. */
    val address: String = url,
    /** What the channel handed out when its list was read. */
    val headers: Map<String, String> = emptyMap(),
    /** What its playlist says that it must be asked with. */
    val own: Map<String, String> = emptyMap(),
    /** [url] is a list written by [LiveTuner]. */
    val ownList: Boolean = false,
    /** Found without asking the home server. When it fails, the server may know a newer address. */
    val fromMemory: Boolean = false,
    val master: HlsMaster? = null,
    val index: Int = 0,
    val slow: Boolean = false,
    /** The playlist channel, as the app numbers it. */
    val channel: Long? = null,
    /** The second quality tried. */
    val isSecond: Boolean = false,
    /** Everything the channel offers, opened by the player itself: the app's own list didn't work. [limit]: what to take then, in bits per second. */
    val whole: Boolean = false,
    /** Copy protected in every quality that was looked at: the player can't open that by any way. */
    val isLocked: Boolean = false,
    val limit: Long? = null,
) {
    fun at(index: Int) = copy(index = index)

    /** The request headers to open it with. */
    val sent: Map<String, String> get() {
        val pass = headers["Cookie"]
        val mine = own["Cookie"]
        // The newer pass first: that one counts.
        return own + headers + if (pass != null && mine != null) mapOf("Cookie" to "$pass; $mine") else emptyMap()
    }
}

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
        val own = source.client.liveHeaders(source.id)
        val canAsk = !ServerSync.homeUnreachable
        return runInterruptible(Dispatchers.IO) {
            val began = System.nanoTime()
            if (url == home) {
                val saved = source.client.savedUrl(source.id)
                val now = ask(url, saved)
                val first = now ?: saved ?: return@runInterruptible LivePlan(url)
                return@runInterruptible read(first, own, now == null, tile, began, channelId) ?: LivePlan(first, fromMemory = now == null)
            }
            read(url, own, true, tile, began, channelId) ?: run {
                // The saved address didn't answer: the server may know a newer one.
                val newer = if (canAsk && home != null) ask(home, url)?.takeIf { it != url } else null
                if (newer == null) LivePlan(url, fromMemory = true) else read(newer, own, false, tile, began, channelId) ?: LivePlan(newer)
            }
        }.copy(channel = channelId, own = own)
    }

    private val agent: String get() = Settings.values.userAgent.ifEmpty { "StreamForge/1.0 (Android; mpv)" }

    // MARK: When it doesn't open

    /** Why the channel in [plan] doesn't start. */
    suspend fun why(plan: LivePlan): LiveCheck.Finding = LiveCheck.look(plan, agent)

    /**
     * The way to go when the app's own list didn't open: another quality that does send video, or else the channel's
     * address as it is, so that a channel never plays less than it would without the app's list.
     */
    suspend fun another(plan: LivePlan): Pair<LivePlan, LiveCheck.Finding> = coroutineScope {
        // One that sends video and still doesn't open: the list is what the player can't handle.
        val spares = if (plan.isSecond) emptyList() else plan.master?.insteadOf(plan.index).orEmpty()
        val candidate = async { LiveCheck.firstFine(plan, spares, agent) }
        val finding = LiveCheck.look(plan, agent)
        val (index, locked) = if (finding.isFine) null to false else candidate.await()
        candidate.cancel()
        val master = plan.master
        if (index != null && master != null) {
            Broken.note(plan)
            open(plan.copy(master = master.without(master.broken + plan.index), isSecond = true), index)?.let { return@coroutineScope it to finding }
        }
        whole(plan, expected(plan.slow)).copy(isLocked = locked && finding.answer == LiveCheck.Answer.Locked) to finding
    }

    private fun whole(plan: LivePlan, speed: Double?) = LivePlan(plan.address, own = plan.own, fromMemory = plan.fromMemory, slow = plan.slow, channel = plan.channel, master = plan.master, index = plan.index,
        whole = true, limit = speed?.let { (it / HlsMaster.ROOM).toLong() })

    /** The player plays what it was given: a channel that needs its whole address gets that at once next time. */
    fun worked(plan: LivePlan) { if (plan.whole) Broken.noteList(plan) }

    /** This quality showed nothing. */
    fun failed(plan: LivePlan) { if (plan.ownList) Broken.note(plan) }

    /** What didn't open in the last hour. */
    private object Broken {
        private val qualities = ConcurrentHashMap<Pair<Long, Long>, Long>()
        private val lists = ConcurrentHashMap<Long, Long>()

        fun note(plan: LivePlan) {
            qualities[(plan.channel ?: return) to (plan.master?.variants?.getOrNull(plan.index)?.bandwidth ?: return)] = System.nanoTime()
        }
        fun noteList(plan: LivePlan) { lists[plan.channel ?: return] = System.nanoTime() }
        fun list(channel: Long) = isRecent(lists[channel])
        fun mark(master: HlsMaster, channel: Long) = master.without(master.variants.indices.filter { isRecent(qualities[channel to master.variants[it].bandwidth]) }.toSet())
        private fun isRecent(at: Long?) = at != null && System.nanoTime() - at < 3_600_000_000_000L
    }

    /** Null when the address didn't answer. */
    private fun read(address: String, own: Map<String, String>, saved: Boolean, tile: Boolean, began: Long, channel: Long): LivePlan? {
        val asIs = LivePlan(address, fromMemory = saved)
        if (address in streams || !HlsMaster.mayBeList(address)) return asIs
        val page = look(address, own) ?: return null
        return when (val found = page.text?.let { HlsMaster.parse(it, page.url) }) {
            null -> asIs.also { streams += address }
            HlsMaster.Found.Single -> write(HlsMaster.wrap(page.url))?.let { LivePlan(it, address, page.headers, ownList = true, fromMemory = saved) } ?: asIs
            is HlsMaster.Found.Master -> {
                val far = System.nanoTime() - began > 600_000_000L
                val speed = if (tile) minOf(expected(far) ?: CAREFUL, CAREFUL) else expected(far)
                val master = Broken.mark(found.master, channel)
                val plan = LivePlan(address, headers = page.headers, fromMemory = saved, master = master, slow = far || speed != null && speed <= CAREFUL)
                if (Broken.list(channel)) whole(plan, speed) else open(plan, master.choose(speed)) ?: asIs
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
        return plan.copy(url = file, ownList = true, index = index)
    }

    /** Addresses that turned out to be no list, so they aren't opened twice again. */
    private val streams: MutableSet<String> = ConcurrentHashMap.newKeySet()

    // MARK: Looking

    private class Page(val url: String, val text: String?, val headers: Map<String, String>)

    /** Null when nothing usable answered. A page without text is something else than a list. */
    private fun look(url: String, own: Map<String, String>): Page? {
        val jar = Jar()
        val client = Http.live.newBuilder().cookieJar(jar).connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS).build()
        val request = runCatching { Request.Builder().url(url).header("User-Agent", agent).apply { own.forEach { (k, v) -> header(k, v) } }.build() }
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
