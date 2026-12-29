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
