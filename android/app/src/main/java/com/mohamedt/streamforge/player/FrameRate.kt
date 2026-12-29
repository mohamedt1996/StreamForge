package com.mohamedt.streamforge.player

import android.app.Activity
import kotlin.math.abs
import kotlin.math.roundToInt

/** Switches the TV to a refresh rate that shows every film frame for the same time (24p without judder). */
object FrameRate {
    /**
     * The refresh rate to use for [fps], or null when none of [rates] is a multiple of it. The closest
     * match wins (23.976 over 24), then the highest (50 over 25 Hz, so the controls stay smooth).
     */
    fun best(fps: Double, rates: List<Float>): Float? {
        if (fps < 10 || fps > 121) return null
        fun error(rate: Float): Double {
            val multiple = (rate / fps).roundToInt()
            return if (multiple < 1) Double.MAX_VALUE else abs(rate / (fps * multiple) - 1)
        }
        val fits = rates.filter { error(it) < 0.002 }
        val closest = fits.minOfOrNull { error(it) } ?: return null
        return fits.filter { error(it) - closest < 0.0002 }.max()
    }

    fun apply(activity: Activity, fps: Double) {
        @Suppress("DEPRECATION") // Activity.getDisplay needs Android 11.
        val display = activity.windowManager.defaultDisplay ?: return
        val current = display.mode
        // Same resolution only: just the refresh rate changes.
        val modes = display.supportedModes.filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
        val rate = best(fps, modes.map { it.refreshRate }) ?: return
        select(activity, modes.first { it.refreshRate == rate }.modeId)
    }

    /** Back to the TV's own mode. */
    fun reset(activity: Activity) = select(activity, 0)

    private fun select(activity: Activity, modeId: Int) {
        val attributes = activity.window.attributes
        if (attributes.preferredDisplayModeId == modeId) return
        attributes.preferredDisplayModeId = modeId
        activity.window.attributes = attributes
    }
}
