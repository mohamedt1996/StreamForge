package com.mohamedt.streamforge.remote

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.core.Store
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Shakes this phone with the big moments of the film on the TV. Android only lets the app in front do that, so the
 * screen stays awake meanwhile, and goes dark when nobody touches it ([dark]).
 */
object FilmShaker {
    enum class Strength(val title: String, val gain: Double) { OFF("Off", 0.0), LIGHT("Light", 0.5), MEDIUM("Medium", 0.75), STRONG("Strong", 1.0) }

    /** Tablets and TVs often have no motor. */
    var possible by mutableStateOf(false); private set
    var strength by mutableStateOf(Strength.OFF); private set
    /** The TV tells this phone about the big moments of what it plays. */
    var on by mutableStateOf(false); private set
    /** The screen must not go to sleep. */
    var awake by mutableStateOf(false); private set
    /** Nobody has touched the screen for a while: show it black. */
    var dark by mutableStateOf(false); private set

    private const val PREF = "remote.shake"
    private const val DARK_AFTER_MS = 20_000L
    private const val LONG_BREAK_MS = 10 * 60_000L

    private val main = Handler(Looper.getMainLooper())
    private var motor: Vibrator? = null
    private var pausedSince = 0L
    private var touchedAt = 0L

    fun init(context: Context) {
        motor = (if (Build.VERSION.SDK_INT >= 31) (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            else @Suppress("DEPRECATION") (context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator))?.takeIf { it.hasVibrator() }
        possible = motor != null
        strength = Strength.entries.getOrNull(Store.prefs.getInt(PREF, 0)) ?: Strength.OFF
    }

    fun choose(to: Strength) {
        if (to == strength) return
        strength = to
        Store.prefs.edit().putInt(PREF, to.ordinal).apply()
        stop()
        update()
        // How it feels.
        if (to != Strength.OFF) shake(FilmShake(0, 0.0, 0.08, listOf(1.0, 0.9, 0.75, 0.6, 0.45, 0.3, 0.2), true), 1.0)
    }

    /** Called whenever the TV, its film or the setting may have changed. Main thread, like everything here. */
    fun update() {
        val film = if (RemotePhone.active) RemotePhone.state.player else null
        // In the background Android ignores it.
        val want = possible && RemotePhone.foreground && strength != Strength.OFF && RemotePhone.state.shake && film?.live == false
        if (want != on) {
            on = want
            touched()
            RemotePhone.followFilm(want)
            RemotePhone.askForShakes(want)
            if (want) watch() else stop()
        }
        val now = SystemClock.elapsedRealtime()
        if (film?.paused != true) pausedSince = 0 else if (pausedSince == 0L) pausedSince = now
        // A long break: the phone may sleep like any other.
        awake = on && (pausedSince == 0L || now - pausedSince < LONG_BREAK_MS)
        dark = awake && now - touchedAt > DARK_AFTER_MS
    }

    private fun watch() {
        if (!on) return
        update()
        main.postDelayed(::watch, 1000)
    }

    fun touched() { touchedAt = SystemClock.elapsedRealtime(); dark = false }

    fun take(shake: FilmShake) {
        val clock = RemotePhone.clock
        if (!on || shake.film != clock.film || !clock.isReady) return
        val now = SystemClock.elapsedRealtimeNanos() / 1e9
        val wait = (clock.moment(shake.at) ?: return) - now
        // Nothing is planned that far ahead: the clock must be wrong.
        if (wait > 5) return
        val rest = shake.after(-wait * clock.rate) ?: return
        val begin = (clock.moment(rest.at) ?: return) - now
        main.postAtTime({ shake(rest, clock.rate) }, PLANNED, SystemClock.uptimeMillis() + max(0L, (begin * 1000).roundToLong()))
    }

    /** The film stopped or jumped: what was planned no longer fits. */
    fun turned() = stop()

    private fun stop() {
        main.removeCallbacksAndMessages(PLANNED)
        motor?.cancel()
    }

    private val PLANNED = Any()

    private fun shake(s: FilmShake, rate: Double) {
        val motor = motor ?: return
        val step = max(1L, (s.step / rate * 1000).roundToLong())
        // The next piece replaces this one: a little longer, so there is no gap between them.
        val timings = LongArray(s.power.size) { i -> if (i == s.power.lastIndex) step + 60 else step }
        val effect = if (motor.hasAmplitudeControl()) VibrationEffect.createWaveform(timings, amplitudes(s, strength.gain), -1)
            // Only on and off: on for what is big enough at this strength.
            else if (s.power.average() * strength.gain >= 0.3) VibrationEffect.createOneShot(timings.sum(), VibrationEffect.DEFAULT_AMPLITUDE) else return
        // As media: Android's own setting for that can turn it off.
        if (Build.VERSION.SDK_INT >= 33) motor.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA))
        else @Suppress("DEPRECATION") motor.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
    }

    /** Little can be felt below a third of the motor's strength. */
    internal fun amplitudes(s: FilmShake, gain: Double) = IntArray(s.power.size) { i ->
        val p = if (i == 0 && s.hit) max(s.power[i], 0.9) else s.power[i]
        if (p <= 0.01) 0 else ((0.3 + 0.7 * p) * gain * 255).roundToInt().coerceIn(1, 255)
    }
}
