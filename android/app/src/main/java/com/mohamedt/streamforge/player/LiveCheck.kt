package com.mohamedt.streamforge.player

import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.core.tr
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/**
 * Why a channel doesn't start. The player has one message for everything it can't open, also when no video
 * arrived at all, so this takes the same steps and looks at what each one gives: the channel's list, the list of
 * one quality, its key, the first piece of video. Same rules as LiveCheck.swift.
 */
object LiveCheck {
    enum class Step { CHANNEL, QUALITY, KEY, VIDEO }

    sealed interface Answer {
        /** Video in a form the player knows. */
        data object Fine : Answer
        /** An error instead of an answer. */
        data class Refused(val code: Int) : Answer
        /** An answer without anything in it. */
        data object Nothing : Answer
        /** A page or a message instead of video. */
        data object Notice : Answer
        /** Copy protected. */
        data object Locked : Answer
        /** Copy protected where the player starts. Other parts aren't: an ad break, or all but the ad break. */
        data object LockedNow : Answer
        /** Something, but no video the app has heard of. */
        data object Unknown : Answer
        data object Silent : Answer
    }

    /** [host]: who gave this answer. */
    data class Finding(val step: Step, val answer: Answer, val host: String) {
        val isFine: Boolean get() = answer == Answer.Fine
        /** Waiting or trying the same again won't make a picture of it. */
        val isFinal: Boolean get() = !isFine && answer != Answer.Silent

        /** Already tells that this host refused with this code. */
        fun tells(host: String, code: Int): Boolean = answer == Answer.Refused(code) && this.host.equals(host, ignoreCase = true)

        /** Null when there is nothing wrong with what the channel sends. */
        val text: String? get() = when (answer) {
            Answer.Fine -> null
            is Answer.Refused -> when (answer.code) {
                451 -> tr("This channel isn't available in your region.")
                401, 403 -> tr("%s refused this device (error %s). The channel may not be available in your region.", host, answer.code)
                404, 410 -> tr("The channel's address doesn't work any more (error %s). Refresh the playlist, or try again later.", answer.code)
                else -> tr("The channel's server has a problem (error %s). Try again later.", answer.code)
            }
            Answer.Nothing -> tr("The channel answered, but sent no video. It may be off air, or not available in your region.")
            Answer.Notice -> tr("The channel sent a message instead of video. It may be off air, or not available in your region.")
            Answer.Locked -> tr("This channel is copy protected (DRM), so it can't play here.")
            Answer.LockedNow -> tr("What this channel shows right now is copy protected (DRM), so it can't play here. Other parts may play.")
            Answer.Unknown -> tr("The player doesn't know this channel's video format.")
            Answer.Silent -> tr("%s isn't answering.", host)
        }
    }

    /** Takes the steps of the player for the quality in [plan]. */
    suspend fun look(plan: LivePlan, agent: String): Finding = runInterruptible(Dispatchers.IO) { steps(plan, agent) }

    private fun steps(plan: LivePlan, agent: String): Finding {
        var step = if (plan.master == null) Step.CHANNEL else Step.QUALITY
        var next = plan.master?.variants?.getOrNull(plan.index)?.url ?: plan.address
        // A list can lead to a list.
        repeat(4) {
            val url = next.toHttpUrlOrNull() ?: return Finding(step, Answer.Unknown, "")
            val piece = get(url, plan.headers, agent) ?: return Finding(step, Answer.Silent, url.host)
            fun finding(answer: Answer) = Finding(step, answer, piece.url.host)
            if (piece.code !in 200..299) return finding(Answer.Refused(piece.code))
            val text = piece.bytes.decodeToString()
            if (!isList(text)) return finding(sniff(piece.bytes))
            val found = HlsMaster.parse(text, piece.url.toString())
            if (found is HlsMaster.Found.Master) {
                step = Step.QUALITY
                next = found.master.variants[found.master.choose(4_000_000.0)].url
                return@repeat
            }
            val media = Media(text)
            if (media.isLocked) return finding(if (media.hasOpen) Answer.LockedNow else Answer.Locked)
            if (!opens(text)) return finding(Answer.Unknown)
            val entry = media.entry ?: return finding(Answer.Nothing)
            val at = piece.url.resolve(entry.address) ?: return finding(Answer.Nothing)
            entry.key?.let { piece.url.resolve(it) }?.let { key ->
                val k = get(key, plan.headers, agent, 64) ?: return Finding(Step.KEY, Answer.Silent, key.host)
                if (k.code !in 200..299) return Finding(Step.KEY, Answer.Refused(k.code), k.url.host)
                if (k.bytes.size != 16) return Finding(Step.KEY, if (k.bytes.isEmpty()) Answer.Nothing else Answer.Notice, k.url.host)
            }
            entry.map?.let { piece.url.resolve(it) }?.let { map ->
                val head = get(map, plan.headers, agent, 16 * 1024, entry.mapFrom) ?: return Finding(Step.VIDEO, Answer.Silent, map.host)
                if (head.code !in 200..299) return Finding(Step.VIDEO, Answer.Refused(head.code), head.url.host)
                // A list that tells which parts are protected is right about the others: they can share this head.
                if (entry.key == null && !media.tellsLocks && isLocked(head.bytes))
                    return Finding(Step.VIDEO, if (media.parts.any { it.map != entry.map }) Answer.LockedNow else Answer.Locked, head.url.host)
            }
            val video = get(at, plan.headers, agent, 4 * 1024, entry.from) ?: return Finding(Step.VIDEO, Answer.Silent, at.host)
            if (video.code !in 200..299) return Finding(Step.VIDEO, Answer.Refused(video.code), video.url.host)
            // Behind a key it can't be told from noise.
            return Finding(Step.VIDEO, if (entry.key != null && video.bytes.isNotEmpty()) Answer.Fine else sniff(video.bytes), video.url.host)
        }
        return Finding(step, Answer.Unknown, next.toHttpUrlOrNull()?.host.orEmpty())
    }

    /** The first of these qualities that sends video, and whether every one is copy protected. */
    suspend fun firstFine(plan: LivePlan, indices: List<Int>, agent: String): Pair<Int?, Boolean> = coroutineScope {
        val looks = indices.map { i -> i to async { look(plan.at(i), agent) } }
        // The best one that is known, once all before it are.
        val index = looks.firstOrNull { it.second.await().isFine }?.first
        val locked = index == null && looks.all { it.second.await().answer == Answer.Locked }
        coroutineContext.cancelChildren()
        index to locked
    }

    // MARK: Reading

    /** What matters here of the list of one quality. */
    internal class Media(text: String) {
        /** A piece of video, with the key and the head that the list gives for it. [key]: where the key is that opens it. [isMapLocked]: the head is behind such a lock too. */
        data class Part(val address: String, val from: Long?, val key: String?, val map: String?, val mapFrom: Long?, val isLocked: Boolean, val isMapLocked: Boolean)

        val parts: List<Part>
        /** The list says itself what is copy protected. */
        val tellsLocks: Boolean

        init {
            val all = mutableListOf<Part>()
            var from: Long? = null
            var key: String? = null
            var map: String? = null
            var mapFrom: Long? = null
            var locked = false
            var mapLocked = false
            var tells = false
            var end = 0L
            for (line in text.lineSequence().map { it.trim() }) when {
                line.startsWith("#EXT-X-KEY:") -> {
                    // Several keys can be offered for the same pieces. The player takes the last one.
                    val a = HlsMaster.attributes(line.substringAfter(':'))
                    val method = a["METHOD"] ?: "NONE"
                    val uri = a["URI"].orEmpty()
                    locked = method != "NONE" && ((a["KEYFORMAT"] ?: "identity").lowercase() != "identity" || uri.startsWith("skd:", true) || method.startsWith("SAMPLE-AES-"))
                    key = if (method == "AES-128" && !locked) uri else null
                    if (locked) tells = true
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val a = HlsMaster.attributes(line.substringAfter(':'))
                    map = a["URI"]
                    mapLocked = locked
                    mapFrom = a["BYTERANGE"]?.substringAfter('@', "0")?.toLongOrNull()
                }
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val range = line.substringAfter(':').split('@')
                    val start = if (range.size > 1) range[1].toLongOrNull() ?: 0L else end
                    from = start
                    end = start + (range[0].toLongOrNull() ?: 0L)
                }
                line.isNotEmpty() && !line.startsWith("#") -> { all += Part(line, from, key, map, mapFrom, locked, mapLocked); from = null }
            }
            parts = all
            tellsLocks = tells
        }

        /** A live channel starts at the third piece from the end. The player goes on from there and leaves out what it has no key for. */
        private val ahead = parts.takeLast(3)
        val entry: Part? = ahead.firstOrNull { !it.isLocked } ?: ahead.firstOrNull()
        /** Nothing from there on can play. A head that it has no key for is no piece to leave out: the player gives up on it. */
        val isLocked: Boolean = ahead.isNotEmpty() && (ahead.all { it.isLocked } || ahead.first().isMapLocked)
        val hasOpen: Boolean = parts.any { !it.isLocked }
    }

    internal fun isList(text: String) = text.trimStart { it.isWhitespace() || it == '\uFEFF' }.startsWith("#EXTM3U")

    /** The player is strict about the first line of a quality's list. */
    internal fun opens(text: String) = text.lineSequence().first().trimEnd() == "#EXTM3U"

    /** What the first bytes are. */
    internal fun sniff(b: ByteArray): Answer {
        if (b.isEmpty()) return Answer.Nothing
        fun at(i: Int, text: String) = b.size >= i + text.length && text.indices.all { b[i + it] == text[it].code.toByte() }
        fun starts(vararg mark: Int) = b.size >= mark.size && mark.indices.all { b[it] == mark[it].toByte() }
        // A transport stream, also behind something else: a mark every 188 bytes.
        for (i in 0 until minOf(1024, b.size - 376)) if (b[i] == TS && b[i + 188] == TS && b[i + 376] == TS) return Answer.Fine
        if (listOf("ftyp", "styp", "moof", "sidx", "moov", "emsg", "mdat", "prft").any { at(4, it) }) return if (isLocked(b)) Answer.Locked else Answer.Fine
        if (listOf("ID3", "FLV", "OggS", "RIFF", "fLaC", ".RMF").any { at(0, it) }) return Answer.Fine
        if (starts(0x1A, 0x45, 0xDF, 0xA3) || starts(0x30, 0x26, 0xB2, 0x75) || starts(0, 0, 1) || starts(0, 0, 0, 1) || starts(0x0B, 0x77)) return Answer.Fine
        if (b.size > 1 && b[0] == 0xFF.toByte() && b[1].toInt() and 0xE0 == 0xE0) return Answer.Fine
        if (!isText(b)) return Answer.Unknown
        // MPEG-DASH.
        val text = b.decodeToString()
        if ("<MPD" in text) return if ("ContentProtection" in text) Answer.Locked else Answer.Fine
        return Answer.Notice
    }

    private const val TS: Byte = 0x47

    private fun isText(b: ByteArray) = (0 until minOf(200, b.size)).all { val c = b[it].toInt() and 0xFF; c == 9 || c == 10 || c == 13 || c >= 0x20 && c != 0x7F }

    /** Marks of a protected track in the head of an MP4. */
    private fun isLocked(b: ByteArray): Boolean {
        val text = String(b, Charsets.ISO_8859_1)
        return listOf("encv", "enca").any { it in text }
    }

    private class Piece(val code: Int, val url: HttpUrl, val bytes: ByteArray)

    /** Null when nothing answered in time. Of anything but a text, the first bytes do. */
    private fun get(url: HttpUrl, headers: Map<String, String>, agent: String, limit: Long = 512 * 1024, from: Long? = null): Piece? {
        val client = Http.client.newBuilder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS).build()
        val request = Request.Builder().url(url).header("User-Agent", agent)
        for ((name, value) in headers) request.header(name, value)
        if (from != null) request.header("Range", "bytes=$from-${from + limit - 1}")
        return try {
            client.newCall(request.build()).execute().use { r ->
                val source = r.body.source()
                val first = minOf(4096L, limit)
                source.request(first)
                val head = source.peek().readByteArray(minOf(first, source.buffer.size))
                if (head.size < first || !isText(head)) return Piece(r.code, r.request.url, head)
                source.request(limit)
                Piece(r.code, r.request.url, source.buffer.readByteArray(minOf(limit, source.buffer.size)))
            }
        } catch (_: IOException) {
            null
        }
    }
}
