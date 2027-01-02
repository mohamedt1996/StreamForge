package com.mohamedt.streamforge.radio

import com.mohamedt.streamforge.core.int
import com.mohamedt.streamforge.core.str
import com.mohamedt.streamforge.dispatcharr.Channel
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** One radio station: from the public directory ([RadioDirectory]) or from one of the person's own playlists. */
@Serializable
data class RadioStation(
    /** The directory's id of it, or "channel:<id>" for a playlist's. */
    val id: String,
    val name: String,
    val address: String,
    val picture: String? = null,
    /** Two letters, as in "EG". */
    val country: String? = null,
    val tags: List<String> = emptyList(),
    val codec: String? = null,
    val bitrate: Int? = null,
    /** When it became a favorite (ms since 1970). */
    val addedAt: Long? = null,
) {
    /** The playlist's channel this is, if it is one. */
    val channelId: Long? get() = if (id.startsWith(CHANNEL)) id.removePrefix(CHANNEL).toLongOrNull() else null

    /** "Egypt · quran, religious · 128 kbps" */
    val detail: String
        get() = listOfNotNull(country?.let(::countryName), tags.take(3).joinToString(", ").ifEmpty { null }, bitrate?.let { "$it kbps" }).joinToString(" · ")

    /** For a station without a picture. Apart, or Arabic letters would join. */
    val initials: String get() = name.split(" ").filter { it.isNotEmpty() }.take(2).map { it.take(1).uppercase() }.let { l -> l.joinToString(if (l.any { it > "\u024F" }) " " else "") }

    companion object {
        private const val CHANNEL = "channel:"
        private val SCHEMES = setOf("http", "https", "rtsp", "rtmp", "mms", "mmsh")

        fun playable(address: String): Boolean = address.substringBefore("://", "").lowercase() in SCHEMES

        fun countryName(code: String): String = Locale.Builder().runCatching { setRegion(code).build().displayCountry }.getOrNull()?.ifEmpty { null } ?: code

        fun of(channel: Channel) = RadioStation(CHANNEL + channel.id, channel.name, "", channel.icon, channel.country)

        /** As the directory writes it. Null for one without an address that can be opened. */
        fun of(o: JsonObject): RadioStation? {
            val address = o.str("url_resolved") ?: o.str("url") ?: return null
            if (!playable(address)) return null
            val codec = o.str("codec")
            // "AAC,H.264": a television channel that somebody entered as radio.
            if (codec != null && ',' in codec) return null
            return RadioStation(
                id = o.str("stationuuid") ?: return null,
                name = o.str("name")?.split(Regex("\\s+"))?.joinToString(" ") ?: return null,
                address = address,
                picture = o.str("favicon")?.takeIf { it.startsWith("http", ignoreCase = true) },
                country = o.str("countrycode")?.uppercase(),
                tags = o.str("tags")?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.take(6).orEmpty(),
                codec = codec?.takeIf { it != "UNKNOWN" },
                bitrate = o.int("bitrate")?.takeIf { it > 0 },
            )
        }

        private val ARABIC = setOf("EG", "SA", "AE", "KW", "QA", "BH", "OM", "YE", "JO", "LB", "SY", "IQ", "PS", "LY", "TN", "DZ", "MA", "SD")
        private val IDEOGRAPHIC = setOf("CN", "JP", "KR", "TW", "HK", "MO", "SG", "MY", "ZZ")

        /** What a station says is on, cleaned: null when it says nothing, only its own name, or something unreadable. */
        fun song(raw: String?, on: RadioStation?): String? {
            // Some add fields of their own after the title: Artist - Title";StreamUrl="…
            val text = raw?.let { arabic(it, on?.country) }?.substringBefore("\";")?.trim { it.isWhitespace() || it in "-–|" } ?: return null
            if (text.length < 2 || text.equals(on?.name, ignoreCase = true) || text.startsWith("http", ignoreCase = true)) return null
            return text.take(200).takeIf { readable(it, on?.country) }
        }

        /**
         * Older Arab stations send titles in the Arabic alphabet of Windows, which the player takes for the western one:
         * "ÚãÑæ" for "عمرو". Only for words without a single plain letter, so that "Beyoncé" stays.
         */
        private fun arabic(text: String, country: String?): String {
            if (country !in ARABIC || text.any { it in '\u0600'..'\u06FF' }) return text
            if (text.split(Regex("[^\\p{L}]+")).none { w -> w.length > 2 && w.all { it > '\u007F' } }) return text
            val western = charset("windows-1252")
            val encoder = western.newEncoder()
            if (text.any { it > '\u00FF' && !encoder.canEncode(it) }) return text
            val bytes = ByteArray(text.length) { i -> if (text[i] <= '\u00FF') text[i].code.toByte() else text[i].toString().toByteArray(western)[0] }
            return String(bytes, charset("windows-1256"))
        }

        /** Titles in another old alphabet can arrive as nonsense. */
        private fun readable(text: String, country: String?): Boolean {
            if (text.any { it == '\uFFFD' || it.isISOControl() || it in '\uE000'..'\uF8FF' }) return false
            if (country in ARABIC) {
                if (text.any { it in '\u0600'..'\u06FF' }) return true
                return text.none { it in '\u0180'..'\u05FF' || it in '\u0700'..'\u1DFF' || it in '\u2E80'..'\uDFFF' }
            }
            return country == null || country in IDEOGRAPHIC || text.none { it in '\u2E80'..'\uD7FF' }
        }
    }
}

/** What next and previous go through. */
internal object RadioList {
    /** From a favorite, next and previous go through the favorites: that is what someone driving can count on. */
    fun around(next: RadioStation, from: List<RadioStation>, before: List<RadioStation>, favorites: List<RadioStation>): List<RadioStation> = when {
        favorites.size > 1 && favorites.any { it.id == next.id } -> favorites
        from.isNotEmpty() -> from
        before.any { it.id == next.id } -> before
        else -> listOf(next) + favorites
    }

    fun neighbour(station: RadioStation, list: List<RadioStation>, by: Int): RadioStation? {
        if (list.size < 2) return null
        val i = list.indexOfFirst { it.id == station.id }
        return if (i < 0) list.first() else list[Math.floorMod(i + by, list.size)]
    }
}
