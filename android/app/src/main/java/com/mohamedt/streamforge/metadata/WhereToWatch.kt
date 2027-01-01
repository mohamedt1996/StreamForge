package com.mohamedt.streamforge.metadata

import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.core.child
import com.mohamedt.streamforge.core.int
import com.mohamedt.streamforge.core.objects
import com.mohamedt.streamforge.core.str
import kotlinx.serialization.json.JsonObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** How a service offers a title. The order is the order on the page. */
enum class WatchKind(val field: String, val label: String) {
    SUBSCRIPTION("flatrate", "Subscription"), FREE("free", "Free"), ADS("ads", "Free with ads"), RENT("rent", "Rent"), BUY("buy", "Buy")
}

data class WatchOffer(val providerId: Int, val name: String, val logo: String?, val kinds: List<WatchKind>) {
    val app: StreamingApp? get() = StreamingApp.of(providerId, name)
}

/** What one country gets. [page] is TMDB's page of the title, with links straight to it in each service. */
data class WatchListing(val page: String?, val offers: List<WatchOffer>)

/**
 * Which streaming services have a title in a country: TMDB's watch providers, whose data comes from JustWatch and
 * must be credited to it. The services play only in their own apps, so the app opens those and plays nothing itself.
 */
object WhereToWatch {
    /** The countries TMDB has this for (/watch/providers/regions). */
    val countries: List<String> = (
        "AD AE AG AL AO AR AT AU AZ BA BB BE BF BG BH BM BO BR BS BY BZ CA CD CH CI CL CM CO CR CU CV CY CZ DE DK DO DZ EC EE EG " +
        "ES FI FJ FR GB GF GH GI GP GQ GR GT GY HK HN HR HU ID IE IL IN IQ IS IT JM JO JP KE KR KW LB LC LI LT LU LV LY MA MC MD " +
        "ME MG MK ML MT MU MW MX MY MZ NE NG NI NL NO NZ OM PA PE PF PG PH PK PL PS PT PY QA RO RS RU SA SC SE SG SI SK SM SN SV " +
        "TC TD TH TN TR TT TW TZ UA UG US UY VA VE XK YE ZA ZM ZW"
    ).split(" ")

    /** Every country of the titles already looked up, so changing the country asks nothing again. */
    private val cache = ConcurrentHashMap<String, JsonObject>()

    /** The country picked in Settings, else the device's. */
    val country: String
        get() = Settings.values.streamingCountry.ifEmpty { automatic }

    val automatic: String
        get() = guess(runCatching { android.icu.util.TimeZone.getRegion(java.util.TimeZone.getDefault().id) }.getOrNull(), Locale.getDefault().country)

    /** The clock knows better where a device is than its language does: many TVs are left on "English (United States)". */
    fun guess(ofClock: String?, ofLanguage: String?): String = listOf(ofClock, ofLanguage).firstOrNull { it in countries } ?: "US"

    fun countryName(code: String): String = Locale("", code).getDisplayCountry(Locale.getDefault()).ifEmpty { code }

    /** Null when it can't be told: no TMDB key or id, or no answer. */
    suspend fun find(item: MediaItem): JsonObject? {
        val kind = when (item.type) { MediaType.MOVIE -> "movie"; MediaType.SERIES -> "tv"; else -> return null }
        val id = item.tmdbId ?: return null
        if (!Tmdb.configured) return null
        cache["$kind/$id"]?.let { return it }
        return runCatching { Tmdb.raw("$kind/$id/watch/providers").child("results") }.getOrNull()?.also { cache["$kind/$id"] = it }
    }

    fun listing(results: JsonObject, country: String): WatchListing {
        val here = results.child(country) ?: return WatchListing(null, emptyList())
        val offers = linkedMapOf<String, WatchOffer>()
        for (kind in WatchKind.entries) {
            for (p in here.objects(kind.field).sortedBy { it.int("display_priority") ?: Int.MAX_VALUE }) {
                val id = p.int("provider_id") ?: continue
                val name = p.str("provider_name") ?: continue
                // "Netflix" and "Netflix Standard with Ads" are one app.
                val key = StreamingApp.of(id, name)?.takeIf { id in it.ids }?.key ?: "id:$id"
                val before = offers[key]
                offers[key] = before?.copy(kinds = (before.kinds + kind).distinct()) ?: WatchOffer(id, name, Tmdb.image(p.str("logo_path"), "w92"), listOf(kind))
            }
        }
        return WatchListing(here.str("link")?.takeIf { it.startsWith("https://www.themoviedb.org/") }, offers.values.toList())
    }
}

/**
 * A service whose app can be opened. [packages] are tried in this order, [tvPackages] first on a TV.
 * [link] holds the title where the service has a search address; the others open on their start page. None of them
 * takes TMDB's ids.
 */
class StreamingApp(
    val key: String,
    val ids: Set<Int>,
    val packages: List<String>,
    val tvPackages: List<String> = emptyList(),
    private val address: (query: String, country: String, language: String) -> String,
) {
    fun link(title: String, country: String, language: String): String =
        address(URLEncoder.encode(title, "UTF-8").replace("+", "%20"), country.lowercase(Locale.ROOT), if (language == "ar") "ar" else "en")

    companion object {
        private val prime = StreamingApp("prime", setOf(9, 10, 119, 2100), listOf("com.amazon.avod.thirdpartyclient"), listOf("com.amazon.amazonvideo.livingroom")) { q, _, _ ->
            "https://www.primevideo.com/search?phrase=$q"
        }
        private val appleTv = appleTv("appletv", 350)
        val all = listOf(
            StreamingApp("netflix", setOf(8, 175, 1796), listOf("com.netflix.mediaclient"), listOf("com.netflix.ninja")) { q, _, _ -> "https://www.netflix.com/search?q=$q" },
            prime,
            appleTv,
            // The shop has other offers than the subscription, so it stays a service of its own.
            appleTv("applestore", 2),
            StreamingApp("disney", setOf(337), listOf("com.disney.disneyplus")) { _, _, _ -> "https://www.disneyplus.com/" },
            StreamingApp("osn", setOf(629), listOf("com.osn.go")) { _, _, _ -> "https://osnplus.com/" },
            StreamingApp("shahid", setOf(1715), listOf("net.mbc.shahid"), listOf("net.mbc.shahidTV")) { _, _, l -> "https://shahid.mbc.net/$l" },
            StreamingApp("starzplay", setOf(630), listOf("com.parsifal.starz")) { _, _, l -> "https://starzplay.com/$l" },
            StreamingApp("tod", setOf(1750), listOf("com.todtv.tod")) { _, _, l -> "https://www.tod.tv/$l" },
            StreamingApp("crunchyroll", setOf(283), listOf("com.crunchyroll.crunchyroid")) { q, _, _ -> "https://www.crunchyroll.com/search?q=$q" },
            StreamingApp("mubi", setOf(11), listOf("com.mubi")) { _, _, _ -> "https://mubi.com/showing" },
        )

        private fun appleTv(key: String, id: Int) = StreamingApp(key, setOf(id), listOf("com.apple.atve.androidtv.appletv")) { q, c, _ ->
            "https://tv.apple.com/$c/search?term=$q"
        }

        /** Channels inside Prime Video and Apple TV ("MUBI Amazon Channel") are watched in those apps. */
        fun of(id: Int, name: String): StreamingApp? = all.firstOrNull { id in it.ids }
            ?: prime.takeIf { name.endsWith("Amazon Channel", ignoreCase = true) }
            ?: appleTv.takeIf { name.endsWith("Apple TV Channel", ignoreCase = true) }
    }
}
