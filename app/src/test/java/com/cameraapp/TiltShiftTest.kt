package com.cameraapp

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TiltShiftTest {
    private val w = 640
    private val h = 480

    /** Fine stripes both ways, so blur shows as a loss of contrast. */
    private fun picture() = ByteArray(w * h * 3 / 2) { i ->
        if (i >= w * h) 150.toByte() else if ((i % w / 2 + i / w / 2) % 2 == 0) 40 else 200.toByte()
    }

    private fun ByteArray.contrast(x: Int, y: Int): Int {
        val near = (-4..4).map { this[y.coerceIn(4, h - 5) * w + (x.coerceIn(4, w - 5) + it)].toInt() and 0xFF }
        return near.max() - near.min()
    }

    @Test fun `the band stays sharp and the rest blurs, for each way the phone is held`() {
        // The band sits 30% down from the top as seen. Where is that in the sensor's picture?
        val places = mapOf(
            0 to (320 to 144), 180 to (320 to h - 144), 90 to (192 to 240), 270 to (w - 192 to 240),
        )
        val far = mapOf(0 to (320 to h - 1), 180 to (320 to 0), 90 to (w - 1 to 240), 270 to (0 to 240))
        for ((rotation, spot) in places) {
            val out = picture().also { TiltShift(0.3f, 0.05f).apply(it, w, h, rotation) }
            assertEquals("rotation $rotation", 160, out.contrast(spot.first, spot.second))
            val (x, y) = far.getValue(rotation)
            assertTrue("rotation $rotation: ${out.contrast(x, y)}", out.contrast(x, y) < 50)
        }
    }

    @Test fun `flat areas keep their brightness and colours grow stronger`() {
        val out = ByteArray(w * h * 3 / 2) { if (it < w * h) 90 else 150.toByte() }
        TiltShift(0.5f, 0.1f).apply(out, w, h, 90)
        for (i in 0 until w * h) assertEquals(90, out[i].toInt())
        for (i in w * h until out.size) assertTrue(abs((out[i].toInt() and 0xFF) - 157) <= 1)
    }

    @Test fun `twelve megapixels take a moment, not a minute`() {
        val big = ByteArray(4080 * 3072 * 3 / 2)
        val from = System.nanoTime()
        TiltShift(0.5f, 0.1f).apply(big, 4080, 3072, 90)
        val ms = (System.nanoTime() - from) / 1_000_000
        println("Tilt-shift at 12 MP: $ms ms")
        assertTrue("$ms ms", ms < 10_000)
    }
}
