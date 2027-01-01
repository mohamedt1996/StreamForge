package com.mohamedt.streamforge.core

import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps

/** One Control D DNS-over-HTTPS endpoint: the user's own resolver, or one of the free ones. */
data class ControlDResolver(val host: String, val path: String) {
    val url: String get() = "https://$host/$path"

    companion object {
        const val PERSONAL = "dns.controld.com"
        const val FREE = "freedns.controld.com"
        private val freeNames = setOf("p0", "p1", "p2", "p3", "family", "uncensored")
        private val part = Regex("[A-Za-z0-9-]+")

        /**
         * Accepts what Control D shows: a resolver ID ("abcd1234"), a DoH link
         * ("https://dns.controld.com/abcd1234/living-room"), a DoT name ("abcd1234-living-room.dns.controld.com")
         * or a free filter ("p2", "x-hagezi-pro"). Null for anything else.
         */
        fun parse(raw: String): ControlDResolver? {
            val s = raw.trim().replace(Regex("^(https|tls|quic)://", RegexOption.IGNORE_CASE), "").trimEnd('/')
            if (s.isEmpty()) return null
            val pieces = s.split('/')
            val host = pieces[0].lowercase()
            if (!host.contains('.')) {
                // A bare ID, optionally with a client name.
                val free = host in freeNames || host.startsWith("x-")
                return make(if (free) FREE else PERSONAL, if (free) listOf(host) + pieces.drop(1) else pieces)
            }
            for (known in listOf(PERSONAL, FREE)) {
                if (host == known) return make(known, pieces.drop(1))
                if (host.endsWith(".$known") && pieces.size == 1) {
                    val label = s.dropLast(known.length + 1)
                    // DoT joins the ID and the client name with a dash; free names contain dashes themselves.
                    return make(known, if (known == PERSONAL) label.split('-', limit = 2) else listOf(label.lowercase()))
                }
            }
            return null
        }

        private fun make(host: String, path: List<String>): ControlDResolver? =
            if (path.size in 1..2 && path.all { part.matches(it) }) ControlDResolver(host, path.joinToString("/")) else null
    }
}

/**
 * Optional Control D DNS, for live TV only: channels, their previews and recordings, catch-up, and what the app
 * asks a channel itself. [Http.live] resolves through [Dns] below, and the video player goes through [DnsProxy] when
 * it plays a channel, because libmpv can only use the system resolver. Torrents, films, addons, artwork and downloads
 * keep the device's own DNS. For channels there is no silent fallback to that: it would bypass the user's rules.
 */
object ControlD : Dns {
    private const val KEY = "controld.resolver"
    private const val CACHE_MS = 60_000L

    private class Active(val resolver: ControlDResolver, val dns: Dns)

    @Volatile private var active: Active? = null
    private val cache = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()
    private val proxy by lazy { DnsProxy(::lookup) }

    /** The saved resolver as the user can type it, or "". Stays on this device (not synced). */
    val current: String get() = (active ?: paused)?.resolver?.url ?: ""

    /** "Play without Control D": off until the app starts again or it is turned back on in Settings. */
    @Volatile private var paused: Active? = null
    val isPaused: Boolean get() = paused != null
    val isOn: Boolean get() = active != null

    fun pause() { active?.let { paused = it; active = null; forget() } }
    fun resume() { paused?.let { active = it; paused = null; forget() } }

    /** Open connections and saved answers still point at addresses from the previous DNS. */
    private fun forget() {
        cache.clear()
        Http.client.connectionPool.evictAll()
    }

    /** For mpv's `http-proxy` when it plays live TV; "" when Control D is off. */
    val playerProxy: String get() = if (active == null) "" else proxy.url

    fun init() {
        active = ControlDResolver.parse(Store.secret(KEY))?.let { Active(it, dns(it)) }
    }

    /** Checks the resolver answers before switching to it, so a typo can't cut the channels off. Blocking. */
    fun enable(raw: String) {
        val resolver = ControlDResolver.parse(raw)
            ?: throw IllegalArgumentException("That isn't a Control D resolver ID or link")
        val dns = dns(resolver)
        try {
            // Unknown IDs still resolve controld.com itself, so ask for another name.
            if (usable(dns.lookup("example.com")).isEmpty()) throw UnknownHostException("example.com")
        } catch (e: Exception) {
            throw IllegalStateException("Control D didn't answer for this resolver. Check the ID and your connection.", e)
        }
        switchTo(Active(resolver, dns))
    }

    fun disable() = switchTo(null)

    private fun switchTo(next: Active?) {
        active = next
        paused = null
        Store.setSecret(KEY, next?.resolver?.url ?: "")
        forget()
    }

    /**
     * Why a channel doesn't play while Control D is on: follows [url] like the player does (redirects, then
     * an HLS playlist to its first stream and segment) and compares each answer with Control D's unfiltered
     * resolver. Null when nothing can be said. Blocking.
     */
    fun diagnose(url: String, headers: Map<String, String> = emptyMap()): Finding? {
        val a = active ?: return null
        val plain = dns(ControlDResolver.parse("p0")!!)
        val client = Http.live.newBuilder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(6, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build()
        var next = url.toHttpUrlOrNull() ?: return null
        val seen = HashSet<String>()
        repeat(8) {
            val host = next.host
            if (!isLocal(host) && seen.add("$host:${next.port}")) {
                val own = try { a.dns.lookup(host) } catch (_: UnknownHostException) { emptyList() }
                val others = try { usable(plain.lookup(host)) } catch (_: Exception) { emptyList() }
                val mine = usable(own)
                // Without any answer the resolver may just be out of reach, or the name exists for nobody.
                if (mine.isEmpty()) return if (own.isEmpty() && others.isEmpty()) null else Finding("Your Control D profile blocks $host. Add it there as a Bypass rule, or play without Control D.")
                if (others.isNotEmpty() && mine.none { it in others } && !answers(mine, next.port) && answers(others, next.port)) {
                    return Finding("Your Control D profile sends $host to an address that doesn't answer. Add it there as a Bypass rule, or play without Control D.")
                }
            }
            val step = try {
                client.newCall(okhttp3.Request.Builder().url(next).apply { headers.forEach { (k, v) -> header(k, v) } }.build()).execute().use { r ->
                    when {
                        r.isRedirect -> r.header("Location")?.let { next.resolve(it) } ?: return null
                        r.code in listOf(401, 403, 451) -> return Finding("$host refused this device (error ${r.code}).", host, r.code)
                        !r.isSuccessful -> null
                        else -> {
                            val source = r.body.source()
                            if (!source.request(7) || source.peek().readUtf8(7) != "#EXTM3U") null else {
                                source.request(64 * 1024)
                                source.buffer.readUtf8().lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }?.let { next.resolve(it) }
                            }
                        }
                    }
                }
            } catch (_: java.io.IOException) {
                return null
            }
            next = step ?: return CLEAN
        }
        return CLEAN
    }

    /** [host] and [code]: who refused this device, and how. */
    class Finding(val text: String, val host: String? = null, val code: Int? = null) { val isClean: Boolean get() = this === CLEAN }
    private val CLEAN = Finding("Control D doesn't block this address, so the problem is likely elsewhere.")

    private fun answers(list: List<InetAddress>, port: Int) = list.take(3).any { address ->
        runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress(address, port), 3_000) } }.isSuccess
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val a = active
        if (a == null || isLocal(hostname)) return Dns.SYSTEM.lookup(hostname)
        val key = "${a.resolver.url} ${hostname.lowercase()}"
        val now = System.currentTimeMillis()
        cache[key]?.let { (at, list) -> if (now - at in 0 until CACHE_MS) return list }
        val list = usable(a.dns.lookup(hostname))
        if (list.isEmpty()) throw UnknownHostException(hostname)
        if (cache.size > 500) cache.clear()
        cache[key] = now to list
        return list
    }

    /** Control D answers 0.0.0.0 for blocked names, which would connect to this device. */
    private fun usable(list: List<InetAddress>) = list.filterNot { it.isAnyLocalAddress }

    /** Names only the home network knows ("nas", "tv.local"), and plain addresses. */
    internal fun isLocal(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        return !h.contains('.') || h.contains(':') || h.all { it.isDigit() || it == '.' } ||
            listOf(".local", ".lan", ".home", ".internal", ".localdomain", ".home.arpa").any { h.endsWith(it) }
    }

    private fun dns(r: ControlDResolver): Dns {
        // Control D's published bootstrap addresses, so finding the resolver doesn't need the system DNS.
        val n = if (r.host == ControlDResolver.FREE) "11" else "22"
        val hosts = listOf("76.76.2.$n", "76.76.10.$n", "2606:1a40::$n", "2606:1a40:1::$n").map { InetAddress.getByName(it) }
        return DnsOverHttps.Builder()
            .client(OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build())
            .url(r.url.toHttpUrl())
            .bootstrapDnsHosts(hosts)
            // Custom rules may point a name at a private address.
            .resolvePrivateAddresses(true)
            .build()
    }
}
