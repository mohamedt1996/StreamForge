package com.mohamedt.streamforge.youtube

import androidx.compose.runtime.mutableStateMapOf
import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.core.HttpException
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.core.buildUrl
import com.mohamedt.streamforge.core.child
import com.mohamedt.streamforge.core.obj
import com.mohamedt.streamforge.core.objects
import com.mohamedt.streamforge.core.str
import com.mohamedt.streamforge.core.tr
import java.net.URI
import java.net.URLDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable

// YouTube beside Live TV. What YouTube's rules allow decides how this works: videos play only in its own
// embedded player, which also tells what a channel has; titles come from its oEmbed address. Its pages and
// its RSS feed (barred to apps in robots.txt) are never read, so a name like @nasa can be looked up only
// with a Google data key of one's own.

/** Something followed on YouTube. The id says what it is, and is the same on every device. */
@Serializable
data class YouTubeFollow(val id: String, val name: String = "") {
    enum class Kind { CHANNEL, PLAYLIST, VIDEO }

    val kind: Kind get() = when {
        YouTubeLink.isChannel(id) -> Kind.CHANNEL
        YouTubeLink.isVideo(id) -> Kind.VIDEO
        else -> Kind.PLAYLIST
    }

    /** The list that the player opens: a channel's uploads are a playlist of their own. */
    val list: String? get() = when (kind) {
        Kind.CHANNEL -> "UU" + id.drop(2)
        Kind.PLAYLIST -> id
        Kind.VIDEO -> null
    }

    /** A channel's live streams, the newest first. */
    val liveList: String? get() = if (kind == Kind.CHANNEL) "UULV" + id.drop(2) else null

    /** Its page on YouTube. */
    val page: String get() = when (kind) {
        Kind.CHANNEL -> "https://www.youtube.com/channel/$id"
        Kind.PLAYLIST -> "https://www.youtube.com/playlist?list=$id"
        Kind.VIDEO -> "https://www.youtube.com/watch?v=$id"
    }
}

/** What someone pasted or typed. */
sealed interface YouTubeLink {
    data class Direct(val id: String) : YouTubeLink
    /** A name that only Google's data service turns into a channel: [field] is forHandle or forUsername. */
    data class Named(val field: String, val name: String) : YouTubeLink

    companion object {
        private val channel = Regex("UC[A-Za-z0-9_-]{22}")
        private val video = Regex("[A-Za-z0-9_-]{11}")
        private val playlist = Regex("(PL|UU|FL|OL)[A-Za-z0-9_-]{10,62}")
        private val handle = Regex("@[\\p{L}\\p{N}._·-]{3,60}")
        private val hosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "www.youtube-nocookie.com")

        fun isChannel(id: String) = channel.matches(id)
        fun isVideo(id: String) = video.matches(id)
        fun isPlaylist(id: String) = playlist.matches(id)
        /** Ids from other devices end up in a web page: nothing but the three known shapes gets in. */
        fun isId(id: String) = isChannel(id) || isVideo(id) || isPlaylist(id)

        fun parse(raw: String): YouTubeLink? {
            val text = raw.trim()
            if (channel.matches(text)) return Direct(text)
            if (handle.matches(text)) return Named("forHandle", text)
            val uri = runCatching { URI(if ("://" in text) text else "https://$text") }.getOrNull() ?: return null
            if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.userInfo != null) return null
            val host = uri.host?.lowercase() ?: return null
            val path = (uri.path ?: "").split('/').filter { it.isNotEmpty() }
            if (host == "youtu.be") return path.firstOrNull()?.takeIf(::isVideo)?.let(::Direct)
            if (host !in hosts) return null
            fun query(name: String) = uri.rawQuery?.split('&')?.firstOrNull { it.startsWith("$name=") }
                ?.let { URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            val second = path.getOrNull(1)
            val first = path.firstOrNull() ?: return null
            return when {
                first == "channel" -> second?.takeIf(::isChannel)?.let(::Direct)
                handle.matches(first) -> Named("forHandle", first)
                first == "user" -> second?.takeIf { it.length in 1..60 }?.let { Named("forUsername", it) }
                first == "playlist" || (first == "embed" && second == "videoseries") -> query("list")?.let(::list)
                first == "watch" -> query("v")?.takeIf(::isVideo)?.let(::Direct)
                first in setOf("live", "shorts", "embed", "v") -> second?.takeIf(::isVideo)?.let(::Direct)
                else -> null
            }
        }

        /** A channel's own list of uploads is the channel. Mixes and private lists (RD…, WL, LL) belong to one person. */
        private fun list(id: String): YouTubeLink? = when {
            id.startsWith("UU") && isChannel("UC" + id.drop(2)) -> Direct("UC" + id.drop(2))
            isPlaylist(id) -> Direct(id)
            else -> null
        }
    }
}

/** Names and titles, from the addresses that YouTube offers for that. Nothing of it is kept on the device. */
object YouTubeInfo {
    /** [elsewhere]: its owner lets it play on YouTube only. */
    data class Info(val title: String, val author: String, val thumbnail: String? = null, val elsewhere: Boolean = false)

    private val known = mutableStateMapOf<String, Info>()
    private val few = Semaphore(4)

    fun of(id: String): Info? = known[id]

    fun thumbnail(video: String) = "https://i.ytimg.com/vi/$video/mqdefault.jpg"

    internal fun address(id: String): String {
        val list = YouTubeFollow(id).list
        val page = if (list != null) "https://www.youtube.com/playlist?list=$list" else "https://www.youtube.com/watch?v=$id"
        return buildUrl("https://www.youtube.com", "oembed", linkedMapOf("format" to "json", "url" to page))
    }

    /** For a row on screen: quiet when it fails. */
    suspend fun load(id: String) {
        if (id in known || !YouTubeLink.isId(id)) return
        few.withPermit {
            if (id in known) return
            try {
                fetch(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                // YouTube names no title for some, such as streams that haven't begun.
                if (e.code in 400..499 && e.code != 429) known[id] = Info("", "", elsewhere = e.code == 401 || e.code == 403)
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun fetch(id: String): Info {
        val o = Http.json(address(id), timeoutSeconds = 15).obj() ?: throw java.io.IOException("YouTube didn't answer")
        return Info(o.str("title") ?: "", o.str("author_name") ?: "", o.str("thumbnail_url")).also { known[id] = it }
    }

    /** What the link or name stands for, checked with YouTube. Throws an [IllegalArgumentException] with words for the person. */
    suspend fun find(raw: String): YouTubeFollow {
        val link = YouTubeLink.parse(raw)
            ?: throw IllegalArgumentException(tr("That isn't a link to a YouTube channel, playlist or video."))
        if (link is YouTubeLink.Named) return named(link)
        val id = (link as YouTubeLink.Direct).id
        val info = try {
            fetch(id)
        } catch (e: HttpException) {
            throw IllegalArgumentException(tr(if (e.code == 401 || e.code == 403) "Its owner lets it play on YouTube only." else "YouTube has nothing at this link."))
        }
        return YouTubeFollow(id, if (YouTubeLink.isChannel(id)) info.author else info.title)
    }

    private suspend fun named(link: YouTubeLink.Named): YouTubeFollow {
        val key = Settings.youtubeKey
        if (key.isEmpty()) throw IllegalArgumentException(tr("YouTube tells apps which channel has this name only with a Google data key. Paste the channel's ID instead, or a link to one of its playlists or live streams."))
        val answer = try {
            // The key goes in a header: addresses end up in logs.
            Http.json(buildUrl("https://www.googleapis.com", "youtube/v3/channels", linkedMapOf("part" to "snippet", link.field to link.name)),
                mapOf("X-Goog-Api-Key" to key), timeoutSeconds = 15).obj()
        } catch (e: HttpException) {
            throw IllegalArgumentException(tr("Google didn't accept the YouTube data key (%s). Check it in Settings.", e.code))
        }
        val channel = answer?.objects("items")?.firstOrNull() ?: throw IllegalArgumentException(tr("YouTube has no channel with this name."))
        val id = channel.str("id")?.takeIf(YouTubeLink::isChannel) ?: throw IllegalArgumentException(tr("YouTube has no channel with this name."))
        return YouTubeFollow(id, channel.child("snippet")?.str("title") ?: link.name)
    }
}
