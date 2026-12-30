package com.cameraapp

import java.nio.ByteBuffer
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameStackerTest {
    private val width = 16
    private val height = 12

    /** A frame with padded rows and interleaved chroma, as phones hand them out. */
    private fun FrameStacker.addFrame(u: Int = 128, v: Int = 128, y: (Int, Int) -> Int) {
        val yStride = width + 5
        val yData = ByteBuffer.allocateDirect(yStride * (height - 1) + width)
        for (row in 0 until height) for (x in 0 until width) yData.put(row * yStride + x, y(x, row).toByte())
        val uvStride = width + 3
        fun chroma(value: Int): Plane {
            val data = ByteBuffer.allocateDirect(uvStride * (height / 2 - 1) + width - 1)
            for (row in 0 until height / 2) for (x in 0 until width / 2) {
                data.put(row * uvStride + x * 2, value.toByte())
            }
            return Plane(data, uvStride, 2)
        }
        add(Plane(yData, yStride, 1), chroma(u), chroma(v))
    }

    private fun ByteArray.at(i: Int) = this[i].toInt() and 0xFF
    private fun near(expected: Int, actual: Int) =
        assertTrue("wanted $expected, got $actual", abs(expected - actual) <= 1)

    @Test fun `equal frames come back unchanged`() {
        for (blend in listOf(Blend.SMOOTH, Blend.TRAILS)) FrameStacker(width, height, blend).use { s ->
            repeat(50) { s.addFrame(90, 200) { x, y -> x * 10 + y } }
            val out = s.toNv21()
            assertEquals(width * height * 3 / 2, out.size)
            for (y in 0 until height) for (x in 0 until width) near(x * 10 + y, out.at(y * width + x))
            assertEquals(200, out.at(width * height)) // NV21 puts V first
            assertEquals(90, out.at(width * height + 1))
        }
    }

    @Test fun `smooth averages light, not pixel values`() = FrameStacker(width, height, Blend.SMOOTH).use { s ->
        s.addFrame { _, _ -> 0 }
        s.addFrame { _, _ -> 255 }
        near(186, s.toNv21().at(0)) // half the light, not 128
    }

    @Test fun `trails keeps a moving light and its colour`() = FrameStacker(width, height, Blend.TRAILS).use { s ->
        for (step in 0 until width) s.addFrame(128, 100 + step) { x, _ -> if (x == step) 250 else 10 }
        val out = s.toNv21()
        for (x in 0 until width) near(250, out.at(x))
        assertEquals(100, out.at(width * height)) // first block peaks in frame 0
    }

    @Test fun `add sums light and stops at white`() = FrameStacker(width, height, Blend.ADD).use { s ->
        repeat(2) { s.addFrame { x, _ -> if (x == 0) 100 else 250 } }
        val out = s.toNv21()
        near(137, out.at(0)) // 100 * 2^(1/2.2)
        assertEquals(255, out.at(1))
    }

    @Test fun `reset leaves nothing behind`() {
        for (blend in Blend.entries) FrameStacker(width, height, blend).use { s ->
            s.addFrame(40, 40) { _, _ -> 240 }
            s.reset()
            s.addFrame(90, 200) { _, _ -> 60 }
            val out = s.toNv21()
            near(60, out.at(0))
            assertEquals(200, out.at(width * height))
        }
    }
}
