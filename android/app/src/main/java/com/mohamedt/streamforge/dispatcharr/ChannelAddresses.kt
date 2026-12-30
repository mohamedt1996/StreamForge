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

    private fun file(server: String) = Store.file("addresses-$server.enc")

    /** Fetched along with the channels. Never holds them up, and older servers don't know the question. */
    fun refresh(server: Server, url: String) {
        if (!server.isPlaylist) return
        scope.launch {
            val list = try {
                Http.json(url, timeoutSeconds = 60).obj()?.child("addresses") ?: return@launch
            } catch (e: HttpException) {
                if (e.code == 401) forget(server.id)
                return@launch
            } catch (_: Exception) {
                return@launch
            }
            val saved = Saved(System.currentTimeMillis(), list.keys.mapNotNull { k -> list.str(k)?.let { k to it } }.toMap())
            loaded[server.id] = saved
            // Without a working keystore they are only kept while the app runs.
            val sealed = SecretBox.seal(AppJson.encodeToString(Saved.serializer(), saved))
            val target = file(server.id)
            if (sealed == null) { target.delete(); return@launch }
            runCatching {
                val tmp = File(target.parentFile, target.name + ".tmp")
                tmp.writeText(sealed)
                tmp.renameTo(target)
            }
        }
    }

    /** Reads a file the first time: call it off the main thread. */
    fun of(server: Server, channel: Long): String? {
        if (!server.isPlaylist) return null
        val saved = loaded.getOrPut(server.id) {
            runCatching { SecretBox.open(file(server.id).readText())?.let { AppJson.decodeFromString(Saved.serializer(), it) } }.getOrNull() ?: none
        }
        return saved.addresses[channel.toString()].takeIf { System.currentTimeMillis() - saved.at in 0..KEEP_MS }
    }

    fun forget(server: String) {
        loaded.remove(server)
        file(server).delete()
    }
}
