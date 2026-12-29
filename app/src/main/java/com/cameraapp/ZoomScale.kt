package com.cameraapp

import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** Maps a slider to a zoom ratio so that each step feels the same size at 1x and at 20x. */
class ZoomScale(val min: Float, val max: Float) {
    fun ratioAt(step: Int): Float =
        (min * (max / min).toDouble().pow(step / STEPS.toDouble())).toFloat().coerceIn(min, max)

    fun stepFor(ratio: Float): Int {
        if (max <= min) return 0
        return (STEPS * ln(clamp(ratio) / min) / ln(max / min)).roundToInt()
    }

    fun clamp(ratio: Float) = ratio.coerceIn(min, max)

    companion object {
        const val STEPS = 1000
    }
}
