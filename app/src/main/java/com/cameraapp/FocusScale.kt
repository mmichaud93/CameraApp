package com.cameraapp

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Maps a slider, near at the left and far at the right, to a focus distance. The camera counts in
 * parts of a metre: 0 is far away, 2 is half a metre. Even steps of that blur by even amounts.
 */
class FocusScale(private val nearest: Float) {
    fun distanceAt(step: Int) = nearest * (STEPS - step.coerceIn(0, STEPS)) / STEPS

    fun stepFor(distance: Float): Int {
        if (nearest <= 0f) return STEPS
        return (STEPS * (1 - distance.coerceIn(0f, nearest) / nearest)).roundToInt()
    }

    companion object {
        const val STEPS = 1000

        /** As the lens reports it, which is close but not exact. */
        fun label(distance: Float): String {
            val metres = 1 / distance
            return when {
                distance < 0.02f -> "Far"
                metres >= 10 -> String.format(Locale.US, "%.0fm", metres)
                metres >= 1 -> String.format(Locale.US, "%.1fm", metres)
                else -> String.format(Locale.US, "%.0fcm", metres * 100)
            }
        }
    }
}
