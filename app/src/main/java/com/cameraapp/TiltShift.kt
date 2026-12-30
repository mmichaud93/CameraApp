package com.cameraapp

import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class TiltWidth(val label: String, val half: Float) {
    OFF("Tilt: off", 0f), NARROW("Tilt: narrow", 0.05f), MEDIUM("Tilt: medium", 0.11f), WIDE("Tilt: wide", 0.2f)
}

/**
 * Makes a scene look like a small model: a level band stays sharp, the rest blurs more with
 * distance from it, and colours grow stronger.
 *
 * [centre] and [half] are shares of the picture's height as the viewer sees it, from the top.
 */
class TiltShift(private val centre: Float, private val half: Float) {

    /** Changes an NV21 picture that must turn [rotation] degrees clockwise to stand upright. */
    fun apply(nv21: ByteArray, width: Int, height: Int, rotation: Int) {
        val sideways = rotation % 180 != 0
        val flipped = rotation == 180 || rotation == 270
        blur(nv21, 0, 1, width, width, height, radii(if (sideways) width else height, flipped), sideways)
        val start = width * height
        val chroma = radii((if (sideways) width else height) / 2, flipped)
        blur(nv21, start, 2, width, width / 2, height / 2, chroma, sideways)
        blur(nv21, start + 1, 2, width, width / 2, height / 2, chroma, sideways)
        for (i in start until nv21.size) nv21[i] = VIVID[nv21[i].toInt() and 0xFF]
    }

    /** The blur for each line across the band. */
    private fun radii(length: Int, flipped: Boolean) = IntArray(length) { i ->
        val at = (i + 0.5f) / length
        val away = abs((if (flipped) 1 - at else at) - centre) - half
        val ramp = (away / RAMP).coerceIn(0f, 1f)
        (ramp * ramp * (3 - 2 * ramp) * length * STRONGEST).roundToInt()
    }

    /**
     * Two rounds of box blur each way, close to the soft blur of a lens. Running totals make the
     * cost the same for any radius. [radii] runs along x if [alongX], else along y.
     */
    private fun blur(
        data: ByteArray, offset: Int, step: Int, stride: Int, w: Int, h: Int, radii: IntArray, alongX: Boolean,
    ) = repeat(2) {
        inParallel(h) { y ->
            if (!alongX && radii[y] == 0) return@inParallel
            val sums = IntArray(w + 1)
            val row = offset + y * stride
            for (x in 0 until w) sums[x + 1] = sums[x] + (data[row + x * step].toInt() and 0xFF)
            for (x in 0 until w) {
                val r = if (alongX) radii[x] else radii[y]
                if (r == 0) continue
                val from = max(0, x - r)
                val to = min(w, x + r + 1)
                data[row + x * step] = ((sums[to] - sums[from] + (to - from) / 2) / (to - from)).toByte()
            }
        }
        // Down the columns in strips, which keeps the memory in use small and close together.
        inParallel((w + STRIP - 1) / STRIP) { strip ->
            val first = strip * STRIP
            val columns = min(STRIP, w - first)
            if (alongX && (first until first + columns).all { radii[it] == 0 }) return@inParallel
            val sums = IntArray((h + 1) * columns)
            for (y in 0 until h) for (c in 0 until columns) {
                val value = data[offset + y * stride + (first + c) * step].toInt() and 0xFF
                sums[(y + 1) * columns + c] = sums[y * columns + c] + value
            }
            for (y in 0 until h) for (c in 0 until columns) {
                val r = if (alongX) radii[first + c] else radii[y]
                if (r == 0) continue
                val from = max(0, y - r)
                val to = min(h, y + r + 1)
                val sum = sums[to * columns + c] - sums[from * columns + c]
                data[offset + y * stride + (first + c) * step] = ((sum + (to - from) / 2) / (to - from)).toByte()
            }
        }
    }

    private fun inParallel(count: Int, work: (Int) -> Unit) = IntStream.range(0, count).parallel().forEach(work)

    companion object {
        /** How far past the band the blur takes to reach full strength. */
        const val RAMP = 0.35f
        private const val STRONGEST = 0.012f
        private const val STRIP = 64
        private val VIVID = ByteArray(256) { ((it - 128) * 1.3f + 128).roundToInt().coerceIn(0, 255).toByte() }
    }
}
