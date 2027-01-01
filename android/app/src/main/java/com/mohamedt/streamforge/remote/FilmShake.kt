package com.mohamedt.streamforge.remote

import com.mohamedt.streamforge.core.bool
import com.mohamedt.streamforge.core.dbl
import com.mohamedt.streamforge.core.int
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/**
 * A piece of a big moment, as the TV sends it (docs/REMOTE.md, "Feeling the film"). [film]: which one, as in the film's
 * clock. [at] and [step] in film seconds: each of [power] (0 to 1) lasts one step. [hit]: it begins with a blow.
 */
data class FilmShake(val film: Int, val at: Double, val step: Double, val power: List<Double>, val hit: Boolean) {
    fun json(): JsonObject = buildJsonObject {
        put("t", "shake")
        put("film", film)
        put("at", (at * 1000).roundToInt() / 1000.0)
        put("step", (step * 10000).roundToInt() / 10000.0)
        put("power", JsonArray(power.map { JsonPrimitive((it * 100).roundToInt()) }))
        if (hit) put("hit", true)
    }

    /** What is left of it when [late] seconds of it have passed; null when that is nothing. */
    fun after(late: Double): FilmShake? {
        if (late <= 0) return this
        val gone = ceil(late / step).toInt()
        // A blow that comes much later than its sound feels like a mistake.
        return if (gone < power.size) copy(at = at + gone * step, power = power.drop(gone), hit = hit && late < 0.06) else null
    }

    /** For Android's motors, 1 to 255 a step. Little can be felt below a third of their strength. */
    fun amplitudes(gain: Double) = IntArray(power.size) { i ->
        val p = if (i == 0 && hit) max(power[i], 0.9) else power[i]
        if (p <= 0.01) 0 else ((0.3 + 0.7 * p) * gain * 255).roundToInt().coerceIn(1, 255)
    }

    companion object {
        fun parse(o: JsonObject): FilmShake? {
            val step = o.dbl("step")?.takeIf { it > 0 } ?: return null
            val power = (o["power"] as? JsonArray)?.takeIf { it.size in 1..64 } ?: return null
            return FilmShake(o.int("film") ?: return null, o.dbl("at") ?: return null, step,
                power.map { (((it as? JsonPrimitive)?.doubleOrNull ?: 0.0) / 100).coerceIn(0.0, 1.0) }, o.bool("hit"))
        }
    }
}
