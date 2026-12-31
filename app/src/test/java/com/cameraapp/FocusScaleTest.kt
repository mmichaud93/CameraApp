package com.cameraapp

import org.junit.Assert.assertEquals
import org.junit.Test

class FocusScaleTest {
    private val scale = FocusScale(10f)

    @Test fun `left is near and right is far`() {
        assertEquals(10f, scale.distanceAt(0), 0f)
        assertEquals(0f, scale.distanceAt(FocusScale.STEPS), 0f)
    }

    @Test fun `slider and distance agree`() {
        for (step in 0..FocusScale.STEPS) assertEquals(step, scale.stepFor(scale.distanceAt(step)))
    }

    @Test fun `a distance past the lens stays on the slider`() {
        assertEquals(0, scale.stepFor(15f))
        assertEquals(FocusScale.STEPS, FocusScale(0f).stepFor(3f))
    }

    @Test fun `labels read as lengths`() {
        assertEquals("Far", FocusScale.label(0f))
        assertEquals("20m", FocusScale.label(0.05f))
        assertEquals("2.0m", FocusScale.label(0.5f))
        assertEquals("10cm", FocusScale.label(10f))
    }
}
