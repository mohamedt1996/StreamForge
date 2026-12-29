package com.mohamedt.streamforge.player

private val noise = Regex("""(?i)\[[^\]]*]|⚡️?|\b(?:2160p?|1440p?|1080p?|720p?|576p?|480p?|360p?|4k|uhd|hdr10\+|hdr10|hdr|dv|dolby vision|bdremux|remux|cam|sd)\b|[|+]""")
private val site = Regex("""(?:⚙️?|🔗|🌐)\s*([^\n·👤💾🇦-🇿]+)""")
private val flag = Regex("[\\x{1F1E6}-\\x{1F1FF}]{2}")

/** The addon or server a source comes from, without the quality some addons put in their name ("Torrentio 4k HDR"). */
val PlaybackSource.addonLabel: String
    get() = ((kind as? SourceKind.Torrent)?.source?.addonName ?: provider).let { name ->
        name.replace(noise, " ").replace(Regex("\\s+"), " ").trim(' ', '-', '·', ':').ifEmpty { name }
    }

/** The torrent site behind the addon, when it says so. */
val PlaybackSource.siteLabel: String?
    get() = detail?.let { site.find(it)?.groupValues?.get(1)?.trim() }?.takeIf { it.isNotEmpty() && !it.equals(addonLabel, ignoreCase = true) }

/** Flags of the languages the addon lists. */
val PlaybackSource.flags: List<String>
    get() = flag.findAll("$title ${detail.orEmpty()}").map { it.value }.distinct().take(4).toList()

/** The picture format, shown under the resolution. */
val PlaybackSource.pictureLabel: String? get() = listOf("DV", "HDR10+", "HDR").firstOrNull { it in tags }

/** Everything in [PlaybackSource.tags] that isn't already shown with the resolution. */
val PlaybackSource.extraTags: List<String> get() = tags.filter { it !in setOf("DV", "HDR10+", "HDR", "CAM") }

private val languageOfFlag = mapOf("GB" to "en", "US" to "en", "FR" to "fr", "ES" to "es", "MX" to "es", "SA" to "ar", "EG" to "ar", "AE" to "ar", "DE" to "de", "IT" to "it",
    "PT" to "pt", "BR" to "pt", "IN" to "hi", "RU" to "ru", "JP" to "ja", "KR" to "ko", "TR" to "tr", "PL" to "pl", "NL" to "nl", "CN" to "zh", "TW" to "zh")
private val languageOfWord = mapOf("english" to "en", "eng" to "en", "french" to "fr", "truefrench" to "fr", "vff" to "fr", "vf" to "fr", "spanish" to "es", "castellano" to "es",
    "latino" to "es", "arabic" to "ar", "german" to "de", "italian" to "it", "ita" to "it", "portuguese" to "pt", "dublado" to "pt", "hindi" to "hi", "russian" to "ru",
    "rus" to "ru", "japanese" to "ja", "korean" to "ko", "turkish" to "tr", "polish" to "pl", "dutch" to "nl", "chinese" to "zh")

/** Languages that can be chosen as a preference. */
val sourceLanguages = listOf("en", "ar", "fr", "es", "de", "it", "pt", "hi", "tr", "ru", "ja", "ko")

/** Language codes the source says it has; empty when it says nothing. */
val PlaybackSource.languages: List<String>
    get() {
        val fromFlags = flag.findAll("$title ${detail.orEmpty()}").mapNotNull { m ->
            languageOfFlag[m.value.codePoints().toArray().joinToString("") { ('A' + (it - 0x1F1E6)).toString() }]
        }
        // Words count after the year or quality only, so "The French Dispatch" isn't French.
        val release = "${filename ?: title} "
        val tail = release.substring(Regex("""(?i)\b(?:19|20)\d\d\b|\b\d{3,4}p\b""").find(release)?.range?.last ?: release.length)
        val fromWords = Regex("[A-Za-z]+").findAll(tail).mapNotNull { languageOfWord[it.value.lowercase()] }
        return (fromFlags + fromWords).distinct().toList()
    }

/** Releases that name no language are nearly always in English. */
fun PlaybackSource.speaks(code: String): Boolean = languages.let { if (it.isEmpty()) code == "en" else code in it }

private fun firstMatch(text: String, table: List<Pair<String, String>>) = table.firstOrNull { Regex(it.first, RegexOption.IGNORE_CASE).containsMatchIn(text) }?.second

/** Sound format and channels, as far as the release name tells. */
val PlaybackSource.soundLabel: String?
    get() {
        val text = "${filename.orEmpty()} $title"
        val format = firstMatch(text, listOf("truehd" to "TrueHD", "dts[-. ]?hd|dts[-. ]?x" to "DTS-HD", "\\bdts\\b" to "DTS", "ddp|dd\\+|e-?ac-?3" to "Dolby Digital+",
            "\\bdd\\d|\\bac-?3\\b" to "Dolby Digital", "\\baac" to "AAC", "\\bflac" to "FLAC", "\\bopus\\b" to "Opus"))
        val channels = Regex("""(?<!\d)([257]\.1|2\.0)(?!\d)""").find(text)?.value
        return listOfNotNull(format, "Atmos".takeIf { it in tags }, channels).joinToString(" ").ifEmpty { null }
    }

/** Where the release was made from. */
val PlaybackSource.originLabel: String?
    get() = firstMatch("${filename.orEmpty()} $title", listOf("remux" to "Blu-ray REMUX", "blu-?ray|bdrip|brrip" to "Blu-ray", "web-?dl" to "WEB-DL", "web-?rip" to "WEBRip", "\\bweb\\b" to "WEB",
        "hdtv" to "HDTV", "dvd" to "DVD", "camrip|hdcam|telesync|\\bcam\\b" to "CAM"))

/** Video compression. */
val PlaybackSource.codecLabel: String?
    get() = when { "HEVC" in tags -> "HEVC"; "AV1" in tags -> "AV1"; else -> firstMatch("${filename.orEmpty()} $title", listOf("[xh]\\.?264|avc" to "H.264")) }
