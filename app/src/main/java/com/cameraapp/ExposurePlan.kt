package com.cameraapp

import kotlin.math.ceil
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class Blend(val label: String) {
    /** Mean of all frames: blurs moving water, crowds and clouds. */
    SMOOTH("Smooth"),

    /** Brightest value at each point: car lights, stars, light painting. */
    TRAILS("Trails"),

    /** Sum of all frames: the light one unbroken exposure would gather. */
    ADD("Add light"),
}

data class SensorLimits(
    val minExposureNs: Long,
    val maxExposureNs: Long,
    val minIso: Int,
    val maxIso: Int,
    val minFrameNs: Long,
) {
    /** Tightened to the range one lens reports; a null bound, or one that leaves nothing, changes nothing. */
    fun within(minNs: Long?, maxNs: Long?, isoFrom: Int?, isoTo: Int?): SensorLimits {
        val low = max(minExposureNs, minNs ?: minExposureNs)
        val high = min(maxExposureNs, maxNs ?: maxExposureNs)
        val isoLow = max(minIso, isoFrom ?: minIso)
        val isoHigh = min(maxIso, isoTo ?: maxIso)
        if (low > high || isoLow > isoHigh) return this
        return SensorLimits(low, high, isoLow, isoHigh, minFrameNs)
    }
}

/** How to reach [totalNs]: one sensor exposure, or many short ones back to back. */
data class ExposurePlan(
    val totalNs: Long,
    val frameNs: Long,
    val iso: Int,
    val frames: Int,
    /** Stops brighter (+) or darker (-) than the light meter asks for; null with no reading. */
    val evOffset: Double?,
    /** Time from the start of one frame to the start of the next. */
    val intervalNs: Long = frameNs,
) {
    val stacked get() = frames > 1

    /** True once frames of [actualNs], the last begun [sinceFirstNs] after the first, cover the time asked for. */
    fun isCovered(sinceFirstNs: Long, actualNs: Long = frameNs): Boolean {
        val span = intervalNs - frameNs + actualNs
        return !stacked || sinceFirstNs + span >= totalNs - span / 2
    }

    companion object {
        /**
         * [metered] is exposure time (ns) times ISO, as the light meter last set them.
         * [manualIso] null means pick the ISO from the meter.
         */
        fun create(
            totalNs: Long,
            manualIso: Int?,
            metered: Double?,
            limits: SensorLimits,
            blend: Blend,
        ): ExposurePlan {
            // Split evenly, so 20 s on a 16 s sensor becomes 2 x 10 s.
            val pieces = max(1, ceil(totalNs.toDouble() / limits.maxExposureNs).toInt())
            var frameNs = max(limits.minExposureNs, split(totalNs, pieces.toLong()))
            var iso: Int
            if (manualIso != null || metered == null) {
                iso = (manualIso ?: 100).coerceIn(limits.minIso, limits.maxIso)
            } else {
                val target = if (blend == Blend.ADD) metered / pieces else metered
                val wanted = target / frameNs
                iso = wanted.roundToInt().coerceIn(limits.minIso, limits.maxIso)
                // Too bright for one long frame: take many short ones over the same time.
                if (wanted < limits.minIso && blend != Blend.ADD) {
                    frameNs = (target / limits.minIso).toLong()
                        .coerceIn(limits.minExposureNs, frameNs)
                    if (frameNs > limits.minFrameNs) {
                        // Fit whole frames into the time, and raise the ISO to make up for the trim.
                        frameNs = split(totalNs, ceil(totalNs.toDouble() / frameNs).toLong())
                        iso = (target / frameNs).roundToInt().coerceIn(limits.minIso, limits.maxIso)
                    }
                }
            }
            // Space the frames out if the shot is so long that it would pass MAX_FRAMES.
            val interval = max(max(frameNs, limits.minFrameNs), totalNs / MAX_FRAMES)
            val frames = if (frameNs * 100 >= totalNs * 99) {
                1
            } else {
                min(MAX_FRAMES, max(1, ceil(totalNs.toDouble() / interval).toInt()))
            }
            val light = frameNs.toDouble() * iso * if (blend == Blend.ADD) frames else 1
            return ExposurePlan(totalNs, frameNs, iso, frames, metered?.let { log2(light / it) }, interval)
        }

        /** Rounds up, so that a lost nanosecond never calls for one more frame. */
        private fun split(totalNs: Long, parts: Long) = (totalNs + parts - 1) / parts

        /** Keeps the sums in [FrameStacker] inside an Int. */
        const val MAX_FRAMES = 30_000
    }
}
