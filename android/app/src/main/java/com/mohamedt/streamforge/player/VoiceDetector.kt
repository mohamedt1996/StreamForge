package com.mohamedt.streamforge.player

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Says how likely somebody is speaking, [HeardVoices.PER_SECOND] times a second, also through music.
 * A very small network looks at the loudness of 20 bands over about a second; [VoiceNet] holds what it learned.
 */
object VoiceDetector {
    /** Samples a second it listens to. */
    const val RATE = 8000
    private const val FRAME = 256
    private const val HOP = RATE / HeardVoices.PER_SECOND
    private const val BANDS = 20

    private val window = FloatArray(FRAME) { (0.5 - 0.5 * cos(2 * PI * it / FRAME)).toFloat() }
    private val cosine = FloatArray(FRAME / 2) { cos(2 * PI * it / FRAME).toFloat() }
    private val sine = FloatArray(FRAME / 2) { -sin(2 * PI * it / FRAME).toFloat() }
    private val reversed = IntArray(FRAME) { Integer.reverse(it) ushr 24 }

    /** What each frequency adds to each band, 100 to 3900 Hz, evenly spread to the ear. */
    private val bank: Array<FloatArray> = run {
        fun mel(f: Double) = 2595 * log10(1 + f / 700)
        val edges = DoubleArray(BANDS + 2) { 700 * (10.0.pow((mel(100.0) + (mel(3900.0) - mel(100.0)) * it / (BANDS + 1)) / 2595) - 1) }
        Array(BANDS) { b ->
            val w = DoubleArray(FRAME / 2 + 1) { k ->
                val f = k * RATE.toDouble() / FRAME
                max(0.0, min((f - edges[b]) / (edges[b + 1] - edges[b]), (edges[b + 2] - f) / (edges[b + 2] - edges[b + 1])))
            }
            if (w.sum() == 0.0) w[(edges[b + 1] * FRAME / RATE).roundToInt()] = 1.0
            val sum = w.sum()
            FloatArray(w.size) { (w[it] / sum).toFloat() }
        }
    }

    /** [sound]: one channel, -1 to 1. The first value is for the first [FRAME] samples, each next one [HOP] later. */
    fun listen(sound: FloatArray): FloatArray {
        val frames = 1 + (sound.size - FRAME) / HOP
        if (sound.size < FRAME || frames < 50) return FloatArray(0)
        return VoiceNet.run(bands(sound, frames))
    }

    /** One channel, -1 to 1: in surround sound the middle one, where films put the voices. */
    fun voiceChannel(wav: ByteArray): FloatArray? {
        val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        if (wav.size < 68 || b.getInt(0) != 0x46464952) return null
        var at = 12; var channels = 0; var mask = 0
        while (at + 8 <= wav.size) {
            val name = b.getInt(at); val size = b.getInt(at + 4)
            if (name == 0x20746d66) { channels = b.getShort(at + 10).toInt(); if (size >= 24) mask = b.getInt(at + 28) }
            if (name == 0x61746164) { at += 8; break }
            at += 8 + size
        }
        if (channels !in 1..16) return null
        val n = (wav.size - at) / 2 / channels
        fun sample(i: Int, c: Int) = b.getShort(at + 2 * (i * channels + c)) / 32768f
        val middle = if (channels >= 3 && mask and 4 != 0) Integer.bitCount(mask and 3) else -1
        if (middle >= 0) {
            var inMiddle = 0.0; var inFront = 0.0
            for (i in 0 until n step 7) { val m = sample(i, middle); val l = sample(i, 0); inMiddle += m * m; inFront += l * l }
            // Some films leave it empty.
            if (inMiddle > inFront / 100) return FloatArray(n) { sample(it, middle) }
        }
        return FloatArray(n) { i -> var s = 0f; for (c in 0 until channels) s += sample(i, c); s / channels }
    }

    internal fun bands(sound: FloatArray, frames: Int): Array<FloatArray> {
        val out = Array(BANDS) { FloatArray(frames) }
        val re = FloatArray(FRAME); val im = FloatArray(FRAME)
        // Two frames at a time, one as the real and one as the imaginary part.
        for (f in 0 until frames step 2) {
            val a = f * HOP; val b = if (f + 1 < frames) a + HOP else a
            for (i in 0 until FRAME) { val r = reversed[i]; re[r] = sound[a + i] * window[i]; im[r] = sound[b + i] * window[i] }
            transform(re, im)
            for (band in 0 until BANDS) {
                val w = bank[band]; var first = 0f; var second = 0f
                for (k in w.indices) {
                    if (w[k] == 0f) continue
                    val m = (FRAME - k) and (FRAME - 1)
                    val ar = (re[k] + re[m]) / 2; val ai = (im[k] - im[m]) / 2
                    val br = (im[k] + im[m]) / 2; val bi = (re[m] - re[k]) / 2
                    first += w[k] * (ar * ar + ai * ai); second += w[k] * (br * br + bi * bi)
                }
                out[band][f] = ln(first + 1e-7f)
                if (f + 1 < frames) out[band][f + 1] = ln(second + 1e-7f)
            }
        }
        return out
    }

    /** Fast Fourier transform in place; the input is in bit-reversed order. */
    private fun transform(re: FloatArray, im: FloatArray) {
        var half = 1
        while (half < FRAME) {
            val step = FRAME / 2 / half
            var at = 0
            while (at < FRAME) {
                for (j in 0 until half) {
                    val c = cosine[j * step]; val s = sine[j * step]
                    val p = at + j; val q = p + half
                    val x = re[q] * c - im[q] * s; val y = re[q] * s + im[q] * c
                    re[q] = re[p] - x; im[q] = im[p] - y
                    re[p] += x; im[p] += y
                }
                at += 2 * half
            }
            half *= 2
        }
    }
}

/** Puts pieces that follow each other together: the detector needs to hear about half a minute to know what is usual. */
class Hearing {
    private var start = 0.0
    private var sound = FloatArray(0)

    /** [piece] starts at [at] seconds. Returns how likely somebody speaks, and the second from which. */
    fun hear(at: Double, piece: FloatArray): Pair<Double, FloatArray> {
        var before = ((at - start) * VoiceDetector.RATE).roundToInt()
        if (sound.isEmpty() || before <= 0 || before > sound.size + VoiceDetector.RATE) before = 0
        val from = max(0, before + piece.size - LONGEST * VoiceDetector.RATE).coerceAtMost(before)
        val old = sound; val kept = before - from
        // A moment between two pieces sounds like the one before it.
        sound = FloatArray(kept + piece.size) { i -> if (i >= kept) piece[i - kept] else (from + i).let { if (it < old.size) old[it] else old[max(0, 2 * old.size - 1 - it)] } }
        start = at - kept.toDouble() / VoiceDetector.RATE
        return start to VoiceDetector.listen(sound)
    }

    private companion object { const val LONGEST = 30 }
}

/** Layers of weighted sums over neighbouring moments, wider with each layer. Learned by scripts/subsync, see there. */
internal object VoiceNet {
    private class Layer(val inputs: Int, val outputs: Int, val width: Int, val gap: Int, val weights: FloatArray, val offsets: FloatArray)

    private val layers: List<Layer> by lazy {
        val bytes = VoiceWeights.DATA.let { java.util.Base64.getDecoder().decode(it) }
        var at = 0; var part = 0
        fun take(n: Int): FloatArray { val s = VoiceWeights.SCALES[part++]; return FloatArray(n) { bytes[at++] * s } }
        val c = VoiceWeights.CHANNELS
        VoiceWeights.GAPS.mapIndexed { i, gap -> val from = if (i == 0) 20 else c; Layer(from, c, 5, gap, take(c * from * 5), take(c)) } +
            Layer(c, 1, 1, 1, take(c), take(1))
    }

    /** [bands]: loudness of each band over time. Returns 0 to 1 for each moment. */
    fun run(bands: Array<FloatArray>): FloatArray {
        val n = bands[0].size
        // Only changes count, not how loud the film is or how it sounds as a whole.
        var x = Array(bands.size) { b -> val mean = bands[b].average().toFloat(); FloatArray(n) { (bands[b][it] - mean) / 3f } }
        for ((l, layer) in layers.withIndex()) {
            val last = l == layers.lastIndex
            x = Array(layer.outputs) { o ->
                val y = FloatArray(n) { layer.offsets[o] }
                var w = o * layer.inputs * layer.width
                for (i in 0 until layer.inputs) {
                    val from = x[i]
                    for (k in 0 until layer.width) {
                        val g = layer.weights[w++]
                        val move = (k - layer.width / 2) * layer.gap
                        for (t in max(0, -move) until min(n, n - move)) y[t] += g * from[t + move]
                    }
                }
                if (!last) for (t in 0 until n) if (y[t] < 0f) y[t] = 0f
                y
            }
        }
        return FloatArray(n) { 1f / (1f + exp(-x[0][it])) }
    }
}
