package com.mohamedt.streamforge.core

import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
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
 * Optional Control D DNS for the app's own traffic: every OkHttp client resolves through [Dns] below,
 * and the video player goes through [DnsProxy], because libmpv can only use the system resolver.
 * There is no silent fallback to the system DNS: that would bypass the user's rules.
 */
object ControlD : Dns {
    private const val KEY = "controld.resolver"
    private const val CACHE_MS = 60_000L

    private class Active(val resolver: ControlDResolver, val dns: Dns)

    @Volatile private var active: Active? = null
    private val cache = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()
    private val proxy by lazy { DnsProxy(::lookup) }

    /** The saved resolver as the user can type it, or "". Stays on this device (not synced). */
    val current: String get() = active?.resolver?.url ?: ""

    /** For mpv's `http-proxy`; "" when Control D is off. */
    val playerProxy: String get() = if (active == null) "" else proxy.url

    fun init() {
        active = ControlDResolver.parse(Store.secret(KEY))?.let { Active(it, dns(it)) }
    }

    /** Checks the resolver answers before switching to it, so a typo can't cut the app off. Blocking. */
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
        Store.setSecret(KEY, next?.resolver?.url ?: "")
        cache.clear()
        // Open connections still point at addresses from the previous DNS.
        Http.client.connectionPool.evictAll()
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
