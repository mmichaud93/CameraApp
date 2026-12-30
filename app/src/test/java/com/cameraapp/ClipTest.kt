package com.cameraapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipTest {
    private val second = 1_000_000_000L
    private val limits = SensorLimits(10_000, 8 * second, 50, 1000, 33_333_333)

    /** Plays camera frames through the clock; returns the count of video frames. */
    private fun play(clip: Clip, plan: ExposurePlan): Int {
        val clock = ClipClock(clip)
        var written = 0
        var at = 0L
        while (!clock.ended) {
            if (clock.onFrame(at, plan.intervalNs)) written++
            at += plan.intervalNs
        }
        assertTrue("ran $at of ${clip.totalNs}", kotlin.math.abs(at - clip.totalNs) <= plan.intervalNs)
        return written
    }

    @Test fun `every setting gives the promised number of video frames`() {
        for (metered in listOf(0.001 * second * 50, 0.7 * second * 50, 5.0 * second * 1000)) {
            for (total in listOf(60L, 600L, 3600L)) for (each in ShutterTimes.perVideoFrame) {
                for (buildUp in listOf(true, false)) {
                    val clip = Clip(total * second, each, buildUp)
                    val written = play(clip, clip.exposure(null, metered, limits, Blend.SMOOTH))
                    assertTrue("$clip gave $written", written in clip.videoFrames - 1..clip.videoFrames + 1)
                }
            }
        }
    }

    @Test fun `an hour of build up stays inside the frame limit`() {
        val plan = Clip(3600 * second, second, true).exposure(null, 0.001 * second * 50, limits, Blend.SMOOTH)
        assertTrue(3600 * second / plan.intervalNs <= ExposurePlan.MAX_FRAMES)
        val photo = ExposurePlan.create(3600 * second, null, 0.001 * second * 50, limits, Blend.SMOOTH)
        assertTrue(3600 * second / photo.intervalNs <= ExposurePlan.MAX_FRAMES)
        assertTrue(photo.isCovered((photo.frames - 1) * photo.intervalNs))
    }

    @Test fun `ten minutes at a second each is a 20 second video`() {
        assertEquals(20 * second, Clip(600 * second, second, false).lengthNs)
    }
}
