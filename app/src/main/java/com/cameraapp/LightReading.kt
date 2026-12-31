package com.cameraapp

import kotlin.math.pow

/** Exposure time (ns) times ISO that the scene needs. [sure] is false if it is an estimate. */
data class LightReading(val needed: Double, val sure: Boolean) {
    companion object {
        /**
         * The preview must keep moving, so in the dark the camera runs out of time and ISO, and its
         * reading stops short of what the scene needs. The preview then comes out dark. How dark
         * says roughly how much is missing.
         *
         * [struggling]: the camera says there is too little light. [brightness]: the mean of the
         * preview, 0 to 255.
         */
        fun of(metered: Double, struggling: Boolean, brightness: Int): LightReading {
            if (!struggling || brightness >= DARK) return LightReading(metered, true)
            val missing = (MIDDLE / brightness.coerceAtLeast(1).toDouble()).pow(2.2)
            return LightReading(metered * missing.coerceAtMost(MOST), false)
        }

        private const val DARK = 40
        private const val MIDDLE = 118
        private const val MOST = 64.0
    }
}
