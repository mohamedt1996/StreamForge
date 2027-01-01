package com.mohamedt.streamforge.dispatcharr

import com.mohamedt.streamforge.core.AppJson
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.sync.HomeServer
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * The channels' own addresses in the sync server's playlists, so they play while that server is out of
 * reach, and the request headers that some of them only answer to. Both can hold a provider's sign-in, so the
 * files are encrypted.
 */
object ChannelAddresses {
    private const val KEY = "addresses.key"
    private const val SUFFIX = ".addresses"
    private val maps = HashMap<String, Saved>()
    private val writer = Executors.newSingleThreadExecutor()

    /** [headers]: by channel, also of those whose address isn't saved. */
    @Serializable
    internal data class Saved(val addresses: Map<Long, String> = emptyMap(), val headers: Map<Long, Map<String, String>> = emptyMap())

    /** Earlier versions saved the addresses alone. */
    internal fun read(text: String): Saved =
        if (text.startsWith("{\"addresses\":")) AppJson.decodeFromString(Saved.serializer(), text)
        else Saved(AppJson.decodeFromString(MapSerializer(Long.serializer(), String.serializer()), text))

    /** Headers that can be sent: a line break in one would start another. */
    fun usable(headers: Map<String, String>) = headers.filter { (name, value) ->
        name.isNotEmpty() && value.isNotEmpty() && name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "-_." } && value.all { it in ' '..'~' }
    }

    /** Only the sync server's playlists tell them. */
    fun isPlaylist(server: Server) = "/playlists/" in server.baseUrl

    /**
     * An address on the home network is no help away from it: such a channel goes on asking the server, so the
     * player can say that it can't be reached.
     */
    fun isUseful(address: String) = (address.startsWith("http://") || address.startsWith("https://")) && !HomeServer.isPrivate(address)

    fun count(server: String): Int = saved(server).addresses.size

    fun get(server: String, channel: Long): String? = saved(server).addresses[channel]

    fun headers(server: String, channel: Long): Map<String, String> = saved(server).headers[channel].orEmpty()

    @Synchronized
    private fun saved(server: String): Saved = maps.getOrPut(server) {
        runCatching {
            val file = Store.file(server + SUFFIX)
            val key = Store.secret(KEY)
            if (!file.exists() || key.isEmpty()) null
            else read(String(open(file.readBytes(), Base64.getDecoder().decode(key))))
        }.getOrNull() ?: Saved()
    }

    /** Some are saved, so there is something to watch without the server. */
    fun any(): Boolean = DispatcharrRepo.servers.any { Store.file(it.id + SUFFIX).exists() && count(it.id) > 0 }

    private fun at(server: String) = "addresses.at.$server"

    /** When this server's list was last loaded. */
    fun loadedAt(server: String): Long = Store.prefs.getLong(at(server), 0L)

    /** The addresses of a list that was just loaded, in place of the ones before. */
    fun replace(server: String, addresses: Map<Long, String>, headers: Map<Long, Map<String, String>> = emptyMap()) {
        val new = Saved(addresses, headers)
        Store.prefs.edit().putLong(at(server), System.currentTimeMillis()).apply()
        synchronized(this) {
            if (maps[server] == new) return
            maps[server] = new
        }
        writer.execute {
            runCatching {
                val file = Store.file(server + SUFFIX)
                if (new == Saved()) { file.delete(); return@execute }
                val key = Store.secret(KEY).ifEmpty {
                    Base64.getEncoder().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) }).also { Store.setSecret(KEY, it) }
                }
                val tmp = Store.file("$server$SUFFIX.tmp")
                tmp.writeBytes(seal(AppJson.encodeToString(Saved.serializer(), new).toByteArray(), Base64.getDecoder().decode(key)))
                tmp.renameTo(file)
            }
        }
    }

    fun forget(server: String) {
        replace(server, emptyMap())
        Store.prefs.edit().remove(at(server)).apply()
    }

    internal fun seal(plain: ByteArray, key: ByteArray): ByteArray {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        return iv + cipher(Cipher.ENCRYPT_MODE, key, iv).doFinal(plain)
    }

    internal fun open(sealed: ByteArray, key: ByteArray): ByteArray =
        cipher(Cipher.DECRYPT_MODE, key, sealed.copyOf(12)).doFinal(sealed, 12, sealed.size - 12)

    private fun cipher(mode: Int, key: ByteArray, iv: ByteArray) =
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)) }
}
