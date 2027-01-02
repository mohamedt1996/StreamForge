package com.mohamedt.streamforge.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.sync.RemoteSync
import kotlinx.serialization.Serializable

@Serializable
data class SettingsValues(
    // Torrents
    val torrentEmbedded: Boolean = true,
    val remoteTorrServer: String = "",
    val torrServerUser: String = "",
    val torrCacheMb: Int = 256,
    // Metadata
    val metadataLanguage: String = java.util.Locale.getDefault().language.ifEmpty { "en" },
    val hideAdult: Boolean = true,
    // Player
    val hwdec: String = "mediacodec",
    val audioLanguage: String = java.util.Locale.getDefault().language.ifEmpty { "en" },
    val subtitleLanguage: String = java.util.Locale.getDefault().language.ifEmpty { "en" },
    val autoSubtitles: Boolean = false,
    /** Put subtitles from addons on the voices. */
    val subtitleSync: Boolean = true,
    val subtitleScale: Float = 1.0f,
    val subtitleColor: String = "#FFFFFFFF",
    val subtitleBackground: Boolean = false,
    val subtitleBold: Boolean = false,
    val subtitlePosition: Int = 100,
    val seekStep: Int = 10,
    val autoplayNext: Boolean = true,
    val skipIntros: Boolean = true,
    val autoSkip: Boolean = false,
    val nightMode: Boolean = false,
    val cacheMb: Int = 150,
    val liveBufferSeconds: Int = 4,
    /** Playlist channels with several qualities: "auto" fits the connection, "best" always takes the highest. Not synced. */
    val liveQuality: String = "auto",
    val timeshiftMinutes: Int = 30,
    val userAgent: String = "",
    // Streams
    val maxResolution: Int = 2160,
    val excludeCam: Boolean = true,
    /** Play the next source by itself when a movie or episode source fails. Not synced. */
    val autoSwitchSource: Boolean = true,
    // Live TV
    val showChannelNumbers: Boolean = true,
    val guideDays: Int = 3,
    // Detail pages
    val trailerAutoplay: Boolean = true,
    /** TV only: match the display's refresh rate to films and series. */
    val matchFrameRate: Boolean = true,
    /** Pictures while seeking: "off", "auto" or "all" (also from the own server). */
    val seekPreviews: String = "auto",
    val updateAlerts: Boolean = true,
    /** Phones: wait for Wi-Fi before downloading films and episodes. */
    val downloadWifiOnly: Boolean = true,
    /** Next episodes to keep of series that download by themselves. */
    val autoDownloadCount: Int = 2,
    /** Largest file to take by itself; 0 is no limit. */
    val autoDownloadMaxGb: Int = 4,
    val autoDeleteWatched: Boolean = true,
    // Interface: "auto" (detect TV / remote), "tv" (10-foot, remote) or "touch". Device-local, not synced.
    val interfaceMode: String = "auto",
    /** TV only: text size, 1 is normal. Device-local, not synced. */
    val tvTextScale: Float = 1f,
    /** TV only: minutes without a key press until artwork fills the screen, 0 for never. Device-local, not synced. */
    val tvArtworkMinutes: Int = 5,
)

object Settings {
    var values by mutableStateOf(Store.load(SettingsValues.serializer(), "settings.json") ?: SettingsValues())
        private set

    fun update(transform: (SettingsValues) -> SettingsValues) {
        values = transform(values)
        Store.save(SettingsValues.serializer(), values, "settings.json")
        RemoteSync.changed()
    }

    var tmdbKey: String
        get() = Store.secret("tmdb")
        set(v) {
            Store.setSecret("tmdb", v.trim())
            RemoteSync.changed()
        }

    var omdbKey: String
        get() = Store.secret("omdb")
        set(v) {
            Store.setSecret("omdb", v.trim())
            RemoteSync.changed()
        }

    /** Google's data service, only to find the channel behind a name like @nasa. */
    var youtubeKey: String
        get() = Store.secret("youtube")
        set(v) {
            Store.setSecret("youtube", v.trim())
            RemoteSync.changed()
        }

    /** Keys typed in Settings win; otherwise the ones built into the app by CI (never synced). */
    val effectiveTmdbKey: String get() = tmdbKey.ifEmpty { com.mohamedt.streamforge.BuildConfig.TMDB_KEY }
    val effectiveOmdbKey: String get() = omdbKey.ifEmpty { com.mohamedt.streamforge.BuildConfig.OMDB_KEY }
    val hasBuiltInKeys: Boolean
        get() = com.mohamedt.streamforge.BuildConfig.TMDB_KEY.isNotEmpty() || com.mohamedt.streamforge.BuildConfig.OMDB_KEY.isNotEmpty()

    var torrServerPassword: String
        get() = Store.secret("torrserver.password")
        set(v) = Store.setSecret("torrserver.password", v)
}
