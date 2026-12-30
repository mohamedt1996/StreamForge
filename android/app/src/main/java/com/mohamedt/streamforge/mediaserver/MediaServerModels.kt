package com.mohamedt.streamforge.mediaserver

import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.Origin
import kotlinx.serialization.Serializable

@Serializable
enum class ServerKind(val label: String) { JELLYFIN("Jellyfin"), PLEX("Plex") }

/** A signed-in media server. Its tokens are kept apart, as secrets. */
@Serializable
data class ServerAccount(
    val id: String,
    val kind: ServerKind,
    val name: String,
    /** Jellyfin: the address the user typed. Plex: the last address that answered. */
    val base: String,
    /** Jellyfin user id. */
    val userId: String = "",
    /** Plex server identifier. */
    val serverId: String = "",
)

/** One movie or series in a server's library. */
@Serializable
data class LibraryTitle(
    val key: String,
    val type: MediaType,
    val title: String,
    val year: Int? = null,
    val imdbId: String? = null,
    val tmdbId: Int? = null,
    val overview: String? = null,
    val rating: Double? = null,
    val genres: List<String> = emptyList(),
    val added: Long = 0,
    val runtimeMinutes: Int? = null,
    val poster: String? = null,
) {
    fun matches(item: MediaItem): Boolean = type == item.type &&
        ((imdbId != null && imdbId == item.imdbId) || (tmdbId != null && tmdbId == item.tmdbId))

    /** The same title as everywhere else in the app, so progress, Trakt and other sources line up. */
    fun toItem(): MediaItem? {
        val origin = when {
            imdbId != null -> Origin("stremio", addonId = "com.linvo.cinemeta", metaId = imdbId)
            tmdbId != null -> Origin("tmdb", tmdbId.toLong())
            else -> return null
        }
        return MediaItem(
            id = imdbId ?: "tmdb:${type.name.lowercase()}:$tmdbId", type = type, title = title, year = year,
            poster = imdbId?.let { "https://images.metahub.space/poster/medium/$it/img" } ?: poster,
            overview = overview, rating = rating, genres = genres, imdbId = imdbId, tmdbId = tmdbId, origin = origin,
            runtimeMinutes = runtimeMinutes,
        )
    }
}

/** A playable file on a server. */
data class ServerFile(
    val id: String,
    val url: String,
    val name: String?,
    val container: String?,
    val size: Long?,
    val resolution: Int,
    val tags: List<String>,
)

/** Widescreen films are cropped (1920x800 is a 1080p file), so the width counts too. */
internal fun resolutionOf(width: Int?, height: Int?): Int {
    val lines = maxOf(height ?: 0, (width ?: 0) * 9 / 16)
    return when {
        lines >= 2000 -> 2160
        lines >= 1300 -> 1440
        lines >= 1000 -> 1080
        lines >= 700 -> 720
        else -> lines
    }
}
