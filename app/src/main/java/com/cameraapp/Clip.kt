package com.cameraapp

import kotlin.math.max

/** What a long exposure turns into. */
enum class Output(val label: String) {
    PHOTO("Photo"),

    /** Each video frame is its own long exposure: a sped-up clip with blur in it. */
    BLUR_VIDEO("Blur video"),

    /** Each video frame adds to the last: one exposure, shown as it grows. */
    BUILD_UP("Build-up"),
}

/** A clip that covers [totalNs] of real time, with [eachNs] of it behind every video frame. */
data class Clip(val totalNs: Long, val eachNs: Long, val buildUp: Boolean) {
    val videoFrames get() = (totalNs / eachNs).toInt()
    val lengthNs get() = videoFrames * 1_000_000_000L / FPS

    /** The camera settings for this clip. */
    fun exposure(manualIso: Int?, metered: Double?, limits: SensorLimits, blend: Blend): ExposurePlan {
        // A build-up adds light over the whole clip, so each step may only bring its share.
        val share = if (buildUp && blend == Blend.ADD) eachNs.toDouble() / totalNs else 1.0
        val spacing = if (buildUp) totalNs / ExposurePlan.MAX_FRAMES + 1 else 0
        val spaced = limits.copy(minFrameNs = max(limits.minFrameNs, spacing))
        return ExposurePlan.create(eachNs, manualIso, metered?.times(share), spaced, blend)
    }

    companion object {
        const val FPS = 30
        const val MIN_FRAMES = 10
    }
}

/** A time-lapse: one normal shot every [everyNs], for [totalNs], or until stopped if that is null. */
data class Lapse(val everyNs: Long, val totalNs: Long?) {
    val clip get() = Clip(totalNs ?: Long.MAX_VALUE, everyNs, false)

    /** How many times faster than life it plays. */
    val speed get() = everyNs * Clip.FPS / 1e9

    companion object {
        /** The camera and encoder need this long for each shot. */
        const val SHORTEST_NS = 200_000_000L
    }
}

/**
 * Says when to write a video frame. It works from the time since the clip began, not from the last
 * video frame, so small errors do not add up over an hour.
 */
class ClipClock(private val clip: Clip) {
    private var written = 0L

    var ended = false
        private set

    /** A camera frame began [sinceStartNs] into the clip and fills [spanNs]. True: write a video frame. */
    fun onFrame(sinceStartNs: Long, spanNs: Long): Boolean {
        val covered = sinceStartNs + spanNs + spanNs / 2 // Half a frame of slack for uneven timing.
        if (covered >= clip.totalNs) ended = true
        val due = covered / clip.eachNs
        if (due <= written) return false
        written = due
        return true
    }
}
