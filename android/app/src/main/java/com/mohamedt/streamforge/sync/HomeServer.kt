package com.mohamedt.streamforge.sync

import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.core.normalizedBase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * The home sync server answers on two addresses. The app uses whichever one works, and away from
 * home both are reached through Tailscale. Change the addresses here and in HomeServer.swift.
 */
object HomeServer {
    val ADDRESSES = listOf("http://192.168.8.208:8484", "http://192.168.8.209:8484")

    /** The address that answered last. */
    @Volatile var current: String = ADDRESSES.first()

    fun isHome(url: String): Boolean = normalizedBase(url)?.lowercase() in ADDRESSES

    /** On the home network: the sync server itself, or something next to it such as Dispatcharr. */
    fun isNear(url: String): Boolean {
        val host = url.substringAfter("://").substringBefore('/').substringAfter('@').substringBefore(':')
        return host.count { it == '.' } == 3 && ADDRESSES.any { host.startsWith(it.substringAfter("://").substringBeforeLast('.') + ".") }
    }

    /** Only reachable from inside a home network (or through Tailscale). */
    fun isPrivate(url: String): Boolean {
        val host = url.substringAfter("://").substringBefore('/').substringAfterLast('@').substringBefore(':')
        val n = host.split('.').mapNotNull { it.toIntOrNull() }
        if (n.size != 4) return '.' !in host || host.endsWith(".local") || host.endsWith(".lan")
        return n[0] == 10 || n[0] == 127 || (n[0] == 192 && n[1] == 168) || (n[0] == 172 && n[1] in 16..31) || (n[0] == 100 && n[1] in 64..127)
    }

    /** The server's playlists carry the address they were made with: point them at the one that works. */
    fun live(url: String?): String? {
        if (url == null) return null
        val address = ADDRESSES.firstOrNull { url == it || url.startsWith("$it/") } ?: return url
        return current + url.removePrefix(address)
    }

    /** The addresses where a sync server answers now, both asked at once. */
    suspend fun answering(): List<String> = coroutineScope {
        ADDRESSES.map { address ->
            async {
                try {
                    // The body too: a hotel's sign-in page answers everything.
                    address.takeIf { Http.text("$it/healthz", timeoutSeconds = 5).trim() == "ok" }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        }.awaitAll().filterNotNull()
    }
}
