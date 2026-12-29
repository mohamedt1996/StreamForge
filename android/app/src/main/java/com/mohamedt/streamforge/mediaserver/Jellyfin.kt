package com.mohamedt.streamforge.mediaserver

import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.buildUrl
import com.mohamedt.streamforge.core.child
import com.mohamedt.streamforge.core.dbl
import com.mohamedt.streamforge.core.int
import com.mohamedt.streamforge.core.long
import com.mohamedt.streamforge.core.obj
import com.mohamedt.streamforge.core.objects
import com.mohamedt.streamforge.core.str
import com.mohamedt.streamforge.core.strings
import java.io.IOException
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The parts of the Jellyfin API the app needs. */
object Jellyfin {
    class Login(val token: String, val userId: String, val serverName: String)

    fun headers(token: String) = mapOf("Authorization" to "MediaBrowser Token=\"$token\"")

    suspend fun signIn(base: String, username: String, password: String, deviceId: String): Login {
        val auth = "MediaBrowser Client=\"StreamForge\", Device=\"Android\", DeviceId=\"$deviceId\", Version=\"1.0\""
        val body = buildJsonObject { put("Username", username); put("Pw", password) }.toString()
        val o = Http.json(buildUrl(base, "Users/AuthenticateByName"), mapOf("Authorization" to auth), "POST", body, 20).obj()
        val token = o?.str("AccessToken")
        val user = o?.child("User")?.str("Id")
        if (token == null || user == null) throw IOException("That address isn't a Jellyfin server")
        val name = runCatching { Http.json(buildUrl(base, "System/Info/Public"), timeoutSeconds = 10).obj()?.str("ServerName") }.getOrNull()
        return Login(token, user, name ?: "Jellyfin")
    }

    suspend fun signOut(base: String, token: String) {
        Http.text(buildUrl(base, "Sessions/Logout"), headers(token), "POST", "", 10)
    }

    suspend fun library(base: String, token: String, userId: String): List<LibraryTitle> {
        val out = ArrayList<LibraryTitle>()
        var start = 0
        while (true) {
            val page = Http.json(buildUrl(base, "Items", mapOf(
                "userId" to userId, "recursive" to "true", "includeItemTypes" to "Movie,Series",
                "fields" to "ProviderIds,DateCreated,Overview,Genres", "sortBy" to "DateCreated,SortName", "sortOrder" to "Descending",
                "startIndex" to "$start", "limit" to "$PAGE",
            )), headers(token)).obj() ?: throw IOException("Unexpected response from Jellyfin")
            val items = page.objects("Items")
            items.mapNotNullTo(out) { title(base, it) }
            start += items.size
            if (items.isEmpty() || start >= (page.int("TotalRecordCount") ?: 0)) return out
        }
    }

    private fun title(base: String, o: JsonObject): LibraryTitle? {
        val id = o.str("Id") ?: return null
        val ids = o.child("ProviderIds")
        return LibraryTitle(
            key = id, type = if (o.str("Type") == "Series") MediaType.SERIES else MediaType.MOVIE, title = o.str("Name") ?: return null,
            year = o.int("ProductionYear"), imdbId = ids?.str("Imdb")?.takeIf { it.startsWith("tt") }, tmdbId = ids?.int("Tmdb")?.takeIf { it > 0 },
            overview = o.str("Overview"), rating = o.dbl("CommunityRating"), genres = o.strings("Genres"),
            added = o.str("DateCreated")?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() } ?: 0,
            runtimeMinutes = o.long("RunTimeTicks")?.let { (it / 600_000_000).toInt() }?.takeIf { it > 0 },
            poster = o.child("ImageTags")?.str("Primary")?.let { buildUrl(base, "Items/$id/Images/Primary", mapOf("maxWidth" to "400", "tag" to it)) },
        )
    }

    suspend fun files(base: String, token: String, userId: String, key: String, season: Int?, episode: Int?): List<ServerFile> {
        val items = if (season != null && episode != null) {
            Http.json(buildUrl(base, "Shows/$key/Episodes", mapOf("userId" to userId, "season" to "$season", "fields" to "MediaSources")), headers(token))
                .obj()?.objects("Items").orEmpty().filter { e ->
                    // A double episode is one file that covers both numbers.
                    val first = e.int("IndexNumber") ?: return@filter false
                    e.int("ParentIndexNumber") == season && episode in first..(e.int("IndexNumberEnd") ?: first)
                }
        } else {
            Http.json(buildUrl(base, "Items", mapOf("userId" to userId, "ids" to key, "fields" to "MediaSources")), headers(token))
                .obj()?.objects("Items").orEmpty()
        }
        return items.flatMap { item ->
            val id = item.str("Id") ?: return@flatMap emptyList()
            item.objects("MediaSources").mapNotNull { m -> file(base, id, m) }
        }
    }

    private fun file(base: String, itemId: String, m: JsonObject): ServerFile? {
        val id = m.str("Id") ?: return null
        val video = m.objects("MediaStreams").firstOrNull { it.str("Type") == "Video" }
        val range = video?.str("VideoRangeType").orEmpty()
        val tags = buildList {
            if ("DOVI" in range) add("DV")
            if ("HDR10Plus" in range) add("HDR10+") else if ("HDR" in range || video?.str("VideoRange") == "HDR") add("HDR")
            if (video?.str("Codec") == "hevc") add("HEVC")
            if (video?.str("Codec") == "av1") add("AV1")
        }
        return ServerFile(id, buildUrl(base, "Videos/$itemId/stream", mapOf("static" to "true", "mediaSourceId" to id)),
            m.str("Name"), m.str("Container"), m.long("Size"), resolutionOf(video?.int("Width"), video?.int("Height")), tags)
    }

    private const val PAGE = 500
}
