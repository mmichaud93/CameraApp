package com.cameraapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LightReadingTest {
    @Test fun `trusts the camera in fair light`() {
        assertEquals(LightReading(100.0, true), LightReading.of(100.0, false, 5))
        assertEquals(LightReading(100.0, true), LightReading.of(100.0, true, 90))
    }

    @Test fun `the darker the preview, the more light it asks for`() {
        val dim = LightReading.of(100.0, true, 39)
        val black = LightReading.of(100.0, true, 0)
        assertFalse(dim.sure)
        assertTrue(dim.needed > 1000)
        assertEquals(6400.0, black.needed, 0.1)
        assertTrue(LightReading.of(100.0, true, 20).needed in dim.needed..black.needed)
    }

    @Test fun `auto iso rises in the dark`() {
        val limits = SensorLimits(26_000, 8_300_000_000, 48, 1142, 33_333_333)
        // What a Pixel 7 Pro reports with its lens covered: far too little.
        val floor = 4e11
        fun iso(needed: Double) = ExposurePlan.create(4_000_000_000, null, needed, limits, Blend.SMOOTH).iso
        assertEquals(100, iso(LightReading.of(floor, false, 0).needed))
        assertEquals(1142, iso(LightReading.of(floor, true, 3).needed))
    }
}
