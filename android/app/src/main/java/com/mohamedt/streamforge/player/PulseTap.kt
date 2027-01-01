package com.mohamedt.streamforge.player

import android.os.ParcelFileDescriptor
import kotlin.concurrent.thread
import kotlin.math.log10
import kotlin.math.pow

/**
 * How loud 20 ms of a film are, in dB: [low] below 70 Hz and the subwoofer's own channel together, [bass] 80 to 250 Hz
 * and [mid] 400 Hz to 3 kHz, where voices are. [time]: film seconds.
 */
class PulseFrame(val time: Double, val low: Double, val bass: Double, val mid: Double)

/**
 * Lets mpv measure the sound it is about to play. A side branch of its sound filters splits a copy into bands and writes
 * their levels into a pipe; what is heard goes through untouched. No second download, no second decoding.
 * Needs the sound filters of scripts/build-libavfilter-android.sh: without them mpv refuses [filter] and plays on.
 */
internal class PulseTap(onFrame: (PulseFrame) -> Unit) {
    private val pipe = ParcelFileDescriptor.createPipe()

    /** For mpv's `af`. */
    val filter = filter("pipe\\\\:${pipe[1].fd}")

    init {
        val reader = PulseReader(onFrame)
        thread(name = "film-pulse", isDaemon = true) {
            runCatching { ParcelFileDescriptor.AutoCloseInputStream(pipe[0]).bufferedReader().forEachLine(reader::line) }
        }
    }

    /** Only once mpv has let go of [filter]. */
    fun close() { runCatching { pipe[1].close() } }

    companion object {
        private const val ALL = "0.5*FL+0.5*FR+0.7*FC+0.35*BL+0.35*BR"

        fun filter(to: String) = "@pulse:lavfi=[" +
            // Before the split: behind it the branch would fall further and further behind the sound.
            "asetnsamples=n=960:p=0,asplit[o][s];" +
            // All of the film in one, next to the subwoofer's own channel. 8 kHz is enough for what is measured, and quicker.
            "[s]aformat=sample_fmts=fltp:channel_layouts=5.1,pan=stereo|FL=$ALL|FR=LFE,aresample=$RATE," +
            // Three copies in the places of three loudspeakers, each with its own band.
            "pan=4.0|FL=FL|FR=FL|FC=FL|BC=FR,lowpass=f=70:c=FL,lowpass=f=70:c=FL,highpass=f=80:c=FR,lowpass=f=250:c=FR,highpass=f=400:c=FC,lowpass=f=3000:c=FC," +
            "astats=metadata=1:reset=1:measure_perchannel=RMS_level:measure_overall=none," +
            "ametadata=mode=print:file=$to:direct=1,anullsink;[o]anull]"

        const val RATE = 8000
    }
}

/** Reads what ffmpeg's ametadata prints: `frame:5 pts:800 pts_time:0.1`, then a line for each band. */
internal class PulseReader(private val onFrame: (PulseFrame) -> Unit) {
    private var time = Double.NaN
    // The film's own sample rate decides how long a piece is, 5 to 22 ms: short ones are put together.
    private var start = Double.NaN
    private var pieces = 0
    private val sum = DoubleArray(4)

    fun line(line: String) {
        if (line.startsWith("frame:")) {
            // Not pts_time: it has six digits, too few after a quarter of an hour.
            time = line.substringAfter("pts:", "").substringBefore(' ').toLongOrNull()?.let { it.toDouble() / PulseTap.RATE } ?: Double.NaN
            if (pieces == 0) return
            val length = time - start
            if (length in 0.0185..0.1) {
                fun db(e: Double) = 10 * log10((e / pieces).coerceAtLeast(1e-12))
                onFrame(PulseFrame(start, db(sum[0] + sum[3]), db(sum[1]), db(sum[2])))
            }
            // Otherwise it goes on, or the film jumped.
            if (length !in 0.0..0.0185) pieces = 0
            return
        }
        val channel = line.substringAfter("lavfi.astats.", "").substringBefore('.').toIntOrNull() ?: return
        if (channel !in 1..4 || time.isNaN() || !line.contains(".RMS_level=")) return
        if (channel == 1) {
            if (pieces++ == 0) { start = time; sum.fill(0.0) }
        }
        val level = line.substringAfter('=').trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: return
        sum[channel - 1] += 10.0.pow(level / 10)
    }
}
