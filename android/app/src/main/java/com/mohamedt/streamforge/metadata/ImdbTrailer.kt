package com.mohamedt.streamforge.metadata

import com.mohamedt.streamforge.core.Http
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import kotlin.coroutines.cancellation.CancellationException

/**
 * Best-effort trailer lookup in the public structured data (JSON-LD) of a title's IMDb page, the backup
 * when YouTube won't play. Blocks, consent pages and missing links just mean "none".
 */
object ImdbTrailer {
    private val script = Regex("""<script\b[^>]*\btype\s*=\s*["']application/ld\+json["'][^>]*>(.*?)</script>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    suspend fun videoId(titleId: String): String? = try {
        find(Http.text("https://www.imdb.com/title/$titleId/", mapOf("Accept" to "text/html"), timeoutSeconds = 5))
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    internal fun find(html: String): String? = script.findAll(html).firstNotNullOfOrNull { m ->
        runCatching { Json.parseToJsonElement(m.groupValues[1]) }.getOrNull()?.let { trailer(it) }
    }

    private fun trailer(e: JsonElement): String? = when (e) {
        is JsonArray -> e.firstNotNullOfOrNull { trailer(it) }
        is JsonObject -> e["@graph"]?.let { trailer(it) } ?: when (val t = e["trailer"]) {
            is JsonArray -> t.firstNotNullOfOrNull { link(it) }
            null -> null
            else -> link(t)
        }
        else -> null
    }

    private fun link(e: JsonElement): String? = when (e) {
        is JsonPrimitive -> fromUrl(e.content)
        is JsonObject -> listOf("embedUrl", "url").firstNotNullOfOrNull { k -> (e[k] as? JsonPrimitive)?.let { fromUrl(it.content) } }
        else -> null
    }

    internal fun fromUrl(raw: String): String? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (uri.scheme != "https" || uri.host?.lowercase() !in setOf("imdb.com", "www.imdb.com", "m.imdb.com")) return null
        return uri.path.orEmpty().split('/').firstOrNull { it.length > 2 && it.startsWith("vi") && it.drop(2).all { c -> c in '0'..'9' } }
    }
}
