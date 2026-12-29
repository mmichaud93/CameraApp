package com.cameraapp

import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomScaleTest {
    private val scale = ZoomScale(0.5f, 20f)

    @Test fun `ends of the slider are the ends of the zoom`() {
        assertEquals(0.5f, scale.ratioAt(0), 0f)
        assertEquals(20f, scale.ratioAt(ZoomScale.STEPS), 0.001f)
    }

    @Test fun `slider position survives a round trip`() {
        for (step in 0..ZoomScale.STEPS) assertEquals(step, scale.stepFor(scale.ratioAt(step)))
    }

    @Test fun `camera with no zoom does not crash`() {
        val fixed = ZoomScale(1f, 1f)
        assertEquals(0, fixed.stepFor(1f))
        assertEquals(1f, fixed.ratioAt(500), 0f)
    }
}
