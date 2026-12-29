package com.mohamedt.streamforge.core

import java.util.Locale
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * The app's texts in the device's language, from assets/i18n (made by Localization/generate.py).
 * A text without a translation, and every language without a file, stays in English.
 */
object I18n {
    private val serializer = MapSerializer(String.serializer(), String.serializer())
    @Volatile private var loaded: Pair<String, Map<String, String>> = "en" to emptyMap()

    fun table(): Map<String, String> {
        val language = Locale.getDefault().language
        loaded.let { if (it.first == language) return it.second }
        val map = if (language == "en") emptyMap() else runCatching {
            Store.context.assets.open("i18n/$language.json").bufferedReader().use { AppJson.decodeFromString(serializer, it.readText()) }
        }.getOrDefault(emptyMap())
        loaded = language to map
        return map
    }

    /** Fills each %s in turn. Not String.format: a text may hold a percent sign of its own. */
    fun fill(text: String, args: Array<out Any?>): String {
        if (args.isEmpty()) return text
        val parts = text.split("%s")
        return buildString {
            parts.forEachIndexed { i, part ->
                append(part)
                if (i < parts.lastIndex) append(args.getOrNull(i) ?: "")
            }
        }
    }
}

fun tr(text: String, vararg args: Any?): String = I18n.fill(I18n.table()[text.lowercase(Locale.ROOT)] ?: text, args)
