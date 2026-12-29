package com.cameraapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExposurePlanTest {
    private val second = 1_000_000_000L
    private val limits = SensorLimits(10_000, 16 * second, 50, 3200, 33_000_000)

    private fun plan(total: Long, iso: Int?, metered: Double?, blend: Blend = Blend.SMOOTH) =
        ExposurePlan.create(total, iso, metered, limits, blend)

    @Test fun `one frame when the sensor can hold it`() {
        val p = plan(8 * second, 100, 8.0 * second * 100)
        assertEquals(1, p.frames)
        assertEquals(8 * second, p.frameNs)
        assertEquals(0.0, p.evOffset!!, 0.01)
        assertTrue(p.isCovered(0))
    }

    @Test fun `splits evenly past the sensor limit`() {
        val p = plan(20 * second, 100, null)
        assertEquals(2, p.frames)
        assertEquals(10 * second, p.frameNs)
        assertFalse(p.isCovered(0))
        assertTrue(p.isCovered(10 * second))
    }

    @Test fun `daylight uses short frames for the whole time`() {
        // Bright sun: 1/1000 s at ISO 50.
        val p = plan(4 * second, null, 1_000_000.0 * 50)
        assertEquals(50, p.iso)
        assertEquals(1_000_000L, p.frameNs)
        assertTrue(p.frames in 121..122)
        assertEquals(0.0, p.evOffset!!, 0.01)
    }

    @Test fun `whole frames fill the time when one would be too bright`() {
        // The meter allows 3.1 s at ISO 50, so 4 s must become 2 x 2 s, not one frame of 3.1 s.
        val p = plan(4 * second, null, 3.1 * second * 50)
        assertEquals(2, p.frames)
        assertEquals(2 * second, p.frameNs)
        assertFalse(p.isCovered(0))
        assertTrue(p.isCovered(2 * second))
        assertEquals(0.0, p.evOffset!!, 0.02)
        for (tenths in 1..79) {
            val q = plan(10 * second, null, tenths * 0.1 * second * 50)
            assertEquals(10.0 * second, q.frames.toDouble() * q.frameNs, 1000.0)
            assertEquals(0.0, q.evOffset!!, 0.02)
        }
    }

    @Test fun `auto iso drops as time grows`() {
        val dim = 0.1 * second * 3200
        assertEquals(320, plan(second, null, dim).iso)
        assertEquals(80, plan(4 * second, null, dim).iso)
    }

    @Test fun `add light counts every frame`() {
        val p = plan(32 * second, 100, 16.0 * second * 100, Blend.ADD)
        assertEquals(2, p.frames)
        assertEquals(1.0, p.evOffset!!, 0.01)
        assertEquals(50, plan(32 * second, null, 16.0 * second * 100, Blend.ADD).iso)
    }

    @Test fun `a lens with a shorter limit gets more frames`() {
        val wide = limits.within(20_000, second, 40, 800)
        assertEquals(SensorLimits(20_000, second, 50, 800, 33_000_000), wide)
        assertEquals(4, ExposurePlan.create(4 * second, 100, null, wide, Blend.SMOOTH).frames)
        assertEquals(limits, limits.within(null, null, null, null))
        assertEquals(limits, limits.within(null, null, 5000, 6000))
    }

    @Test fun `coverage follows the time the camera really used`() {
        val p = plan(20 * second, 100, null)
        assertFalse(p.isCovered(10 * second, 2 * second))
        assertTrue(p.isCovered(18 * second, 2 * second))
    }

    @Test fun `iso stays in range`() {
        assertEquals(3200, plan(second, 9999, null).iso)
        assertEquals(3200, plan(second, null, 1e18).iso)
    }
}
