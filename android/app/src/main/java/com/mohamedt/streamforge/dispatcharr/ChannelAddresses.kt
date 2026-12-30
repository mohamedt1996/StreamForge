package com.mohamedt.streamforge.dispatcharr

import com.mohamedt.streamforge.core.AppJson
import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.core.HttpException
import com.mohamedt.streamforge.core.SecretBox
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.core.child
import com.mohamedt.streamforge.core.obj
import com.mohamedt.streamforge.core.str
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/**
 * Where the channels of the sync server's playlists really are. The server only ever sends the player on to
 * these addresses, so with them at hand a channel starts without a trip home, and away from home without Tailscale.
 * They can hold a provider's sign-in: they are kept encrypted, only for playlists this device has the password
 * of, and for a week at most without word from the server.
 */
object ChannelAddresses {
    @Serializable
    private data class Saved(val at: Long, val addresses: Map<String, String>)

    private const val KEEP_MS = 7 * 24 * 3_600_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loaded = ConcurrentHashMap<String, Saved>()
    private val none = Saved(0, emptyMap())
    private val asking: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun file(server: String) = Store.file("addresses-$server.enc")

    /** Fetched along with the channels. Never holds them up, and older servers don't know the question. */
    fun refresh(server: Server, url: String) = renew(server, url, 0)

    /** The same, when what is saved is older than `age`: a playlist that isn't open now still has to play later. */
    fun renew(server: Server, url: String, age: Long) {
        if (!server.isPlaylist) return
        scope.launch {
            if (age > 0 && System.currentTimeMillis() - saved(server.id).at < age) return@launch
            // One question at a time.
            if (!asking.add(server.id)) return@launch
            try { ask(server.id, url) } finally { asking.remove(server.id) }
        }
    }

    private suspend fun ask(server: String, url: String) {
        val list = try {
            Http.json(url, timeoutSeconds = 60).obj()?.child("addresses") ?: return
        } catch (e: HttpException) {
            if (e.code == 401) forget(server)
            return
        } catch (_: Exception) {
            return
        }
        val saved = Saved(System.currentTimeMillis(), list.keys.mapNotNull { k -> list.str(k)?.let { k to it } }.toMap())
        loaded[server] = saved
        // Without a working keystore they are only kept while the app runs.
        val sealed = SecretBox.seal(AppJson.encodeToString(Saved.serializer(), saved))
        val target = file(server)
        if (sealed == null) { target.delete(); return }
        runCatching {
            val tmp = File(target.parentFile, target.name + ".tmp")
            tmp.writeText(sealed)
            tmp.renameTo(target)
        }
    }

    private fun saved(server: String): Saved = loaded.getOrPut(server) {
        runCatching { SecretBox.open(file(server).readText())?.let { AppJson.decodeFromString(Saved.serializer(), it) } }.getOrNull() ?: none
    }

    /** Reads a file the first time: call it off the main thread. */
    fun of(server: Server, channel: Long): String? {
        if (!server.isPlaylist) return null
        val saved = saved(server.id)
        return saved.addresses[channel.toString()].takeIf { System.currentTimeMillis() - saved.at in 0..KEEP_MS }
    }

    fun forget(server: String) {
        loaded.remove(server)
        file(server).delete()
    }
}
