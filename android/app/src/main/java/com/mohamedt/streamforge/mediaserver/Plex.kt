package com.mohamedt.streamforge.mediaserver

import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.arr
import com.mohamedt.streamforge.core.bool
import com.mohamedt.streamforge.core.buildUrl
import com.mohamedt.streamforge.core.child
import com.mohamedt.streamforge.core.dbl
import com.mohamedt.streamforge.core.int
import com.mohamedt.streamforge.core.long
import com.mohamedt.streamforge.core.obj
import com.mohamedt.streamforge.core.objects
import com.mohamedt.streamforge.core.str
import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonObject

/** The parts of the Plex account and server APIs the app needs. */
object Plex {
    private const val ACCOUNT = "https://plex.tv/api/v2"
    private const val PAGE = 500

    class Pin(val id: Long, val code: String, val expiresInSeconds: Int)
    class Server(val id: String, val name: String, val token: String, val addresses: List<String>)

    private fun identity(clientId: String) = mapOf("Accept" to "application/json", "X-Plex-Client-Identifier" to clientId,
        "X-Plex-Product" to "StreamForge", "X-Plex-Platform" to "Android")

    private fun api(token: String) = mapOf("Accept" to "application/json", "X-Plex-Token" to token)

    /** For the player: only what a file request needs. */
    fun headers(token: String) = mapOf("X-Plex-Token" to token)

    /** A short code the user types at plex.tv/link. */
    suspend fun requestPin(clientId: String): Pin {
        val o = Http.json("$ACCOUNT/pins", identity(clientId), "POST", "", 20).obj()
        return Pin(o?.long("id") ?: throw IOException("Plex didn't return a code"), o.str("code") ?: throw IOException("Plex didn't return a code"),
            o.int("expiresIn") ?: 900)
    }

    /** The account token once the code was entered, null while it wasn't. */
    suspend fun checkPin(pin: Pin, clientId: String): String? =
        Http.json("$ACCOUNT/pins/${pin.id}", identity(clientId), timeoutSeconds = 20).obj()?.str("authToken")

    suspend fun servers(accountToken: String, clientId: String): List<Server> =
        Http.json("$ACCOUNT/resources?includeHttps=1&includeRelay=1", identity(clientId) + api(accountToken), timeoutSeconds = 20).arr().orEmpty()
            .mapNotNull { it.obj() }.mapNotNull { parseServer(it) }

    internal fun parseServer(o: JsonObject): Server? {
        if ("server" !in o.str("provides").orEmpty().split(",")) return null
        // The home network first, Plex's slow relay last.
        val addresses = o.objects("connections").sortedBy { if (it.bool("relay")) 2 else if (it.bool("local")) 0 else 1 }
            .mapNotNull { it.str("uri") }.filter { it.startsWith("https://") }
        return Server(o.str("clientIdentifier") ?: return null, o.str("name") ?: "Plex", o.str("accessToken") ?: return null, addresses)
    }

    /** The first address, in order of preference, where that very server answers. */
    suspend fun reachable(server: Server): String? = coroutineScope {
        val checks = server.addresses.map { base ->
            async {
                runCatching {
                    Http.json("$base/identity", mapOf("Accept" to "application/json"), timeoutSeconds = 6).obj()
                        ?.child("MediaContainer")?.str("machineIdentifier") == server.id
                }.getOrDefault(false)
            }
        }
        val found = server.addresses.indices.firstOrNull { checks[it].await() }?.let { server.addresses[it] }
        coroutineContext.cancelChildren()
        found
    }

    suspend fun library(base: String, token: String): List<LibraryTitle> {
        val out = ArrayList<LibraryTitle>()
        for (section in container(base, "library/sections", token).objects("Directory")) {
            val type = when (section.str("type")) { "movie" -> 1; "show" -> 2; else -> continue }
            var start = 0
            while (true) {
                val page = container(base, "library/sections/${section.str("key") ?: break}/all", token, mapOf("type" to "$type", "includeGuids" to "1",
                    "X-Plex-Container-Start" to "$start", "X-Plex-Container-Size" to "$PAGE"))
                val items = page.objects("Metadata")
                items.mapNotNullTo(out) { title(it) }
                start += items.size
                if (items.isEmpty() || start >= (page.int("totalSize") ?: 0)) break
            }
        }
        return out
    }

    private suspend fun container(base: String, path: String, token: String, query: Map<String, String?> = emptyMap()): JsonObject =
        Http.json(buildUrl(base, path, query), api(token)).obj()?.child("MediaContainer") ?: throw IOException("Unexpected response from Plex")

    internal fun title(o: JsonObject): LibraryTitle? {
        val guids = o.objects("Guid").mapNotNull { it.str("id") }
        fun guid(kind: String) = guids.firstOrNull { it.startsWith("$kind://") }?.substringAfter("://")
        return LibraryTitle(
            key = o.str("ratingKey") ?: return null, type = if (o.str("type") == "show") MediaType.SERIES else MediaType.MOVIE,
            title = o.str("title") ?: return null, year = o.int("year"), imdbId = guid("imdb")?.takeIf { it.startsWith("tt") }, tmdbId = guid("tmdb")?.toIntOrNull(),
            overview = o.str("summary"), rating = o.dbl("audienceRating") ?: o.dbl("rating"), genres = o.objects("Genre").mapNotNull { it.str("tag") },
            added = (o.long("addedAt") ?: 0) * 1000, runtimeMinutes = o.long("duration")?.let { (it / 60_000).toInt() }?.takeIf { it > 0 },
            // Plex artwork needs the token in its address, which must not end up in saved or synced items.
            poster = null,
        )
    }

    suspend fun files(base: String, token: String, key: String, season: Int?, episode: Int?): List<ServerFile> {
        val items = if (season != null && episode != null) {
            container(base, "library/metadata/$key/allLeaves", token).objects("Metadata").filter { it.int("parentIndex") == season && it.int("index") == episode }
        } else {
            container(base, "library/metadata/$key", token).objects("Metadata")
        }
        return items.flatMap { files(base, it) }
    }

    internal fun files(base: String, item: JsonObject): List<ServerFile> = item.objects("Media").mapNotNull { m ->
        // A film split over several files can't be played as one, so it isn't offered.
        val part = m.objects("Part").singleOrNull() ?: return@mapNotNull null
        val path = part.str("key") ?: return@mapNotNull null
        val video = part.objects("Stream").firstOrNull { it.int("streamType") == 1 }
        val tags = buildList {
            if (video?.bool("DOVIPresent") == true) add("DV")
            if (video?.str("colorTrc") == "smpte2084" || video?.str("colorTrc") == "arib-std-b67") add("HDR")
            if (m.str("videoCodec") == "hevc") add("HEVC")
            if (m.str("videoCodec") == "av1") add("AV1")
        }
        ServerFile(part.str("id") ?: path, base.trimEnd('/') + path, part.str("file")?.substringAfterLast('/')?.substringAfterLast('\\'),
            part.str("container") ?: m.str("container"), part.long("size"), resolutionOf(m.int("width"), m.int("height")), tags)
    }
}
