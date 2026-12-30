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
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * The channels' own addresses in the sync server's playlists, so they play while that server is out of
 * reach. An address can hold a provider's sign-in, so the files are encrypted.
 */
object ChannelAddresses {
    private const val KEY = "addresses.key"
    private const val SUFFIX = ".addresses"
    private val serializer = MapSerializer(Long.serializer(), String.serializer())
    private val maps = HashMap<String, Map<Long, String>>()
    private val writer = Executors.newSingleThreadExecutor()

    /** Only the sync server's playlists tell them. */
    fun isPlaylist(server: Server) = "/playlists/" in server.baseUrl

    /**
     * An address on the home network is no help away from it: such a channel goes on asking the server, so the
     * player can say that it can't be reached.
     */
    fun isUseful(address: String) = (address.startsWith("http://") || address.startsWith("https://")) && !HomeServer.isPrivate(address)

    @Synchronized
    fun count(server: String): Int {
        get(server, 0) // Reads the file.
        return maps[server]?.size ?: 0
    }

    @Synchronized
    fun get(server: String, channel: Long): String? = maps.getOrPut(server) {
        runCatching {
            val file = Store.file(server + SUFFIX)
            val key = Store.secret(KEY)
            if (!file.exists() || key.isEmpty()) null
            else AppJson.decodeFromString(serializer, String(open(file.readBytes(), Base64.getDecoder().decode(key))))
        }.getOrNull() ?: emptyMap()
    }[channel]

    /** Some are saved, so there is something to watch without the server. */
    fun any(): Boolean = DispatcharrRepo.servers.any { Store.file(it.id + SUFFIX).exists() }

    private fun at(server: String) = "addresses.at.$server"

    /** When this server's list was last loaded. */
    fun loadedAt(server: String): Long = Store.prefs.getLong(at(server), 0L)

    /** The addresses of a list that was just loaded, in place of the ones before. */
    fun replace(server: String, addresses: Map<Long, String>) {
        Store.prefs.edit().putLong(at(server), System.currentTimeMillis()).apply()
        synchronized(this) {
            if (maps[server] == addresses) return
            maps[server] = addresses
        }
        writer.execute {
            runCatching {
                val file = Store.file(server + SUFFIX)
                if (addresses.isEmpty()) { file.delete(); return@execute }
                val key = Store.secret(KEY).ifEmpty {
                    Base64.getEncoder().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) }).also { Store.setSecret(KEY, it) }
                }
                val tmp = Store.file("$server$SUFFIX.tmp")
                tmp.writeBytes(seal(AppJson.encodeToString(serializer, addresses).toByteArray(), Base64.getDecoder().decode(key)))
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
