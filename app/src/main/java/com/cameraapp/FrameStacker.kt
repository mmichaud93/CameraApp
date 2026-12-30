package com.cameraapp

import java.nio.ByteBuffer
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** One plane of a YUV_420_888 frame. */
class Plane(val data: ByteBuffer, val rowStride: Int, val pixelStride: Int)

/**
 * Merges frames into one picture. Brightness is undone to linear light before the sum, because
 * light adds up that way and stored pixel values do not.
 */
class FrameStacker(private val width: Int, private val height: Int, private val blend: Blend) :
    AutoCloseable {

    private val chromaWidth = width / 2
    private val chromaHeight = height / 2
    private val luma = IntArray(width * height)
    private val u = IntArray(chromaWidth * chromaHeight)
    private val v = IntArray(chromaWidth * chromaHeight)
    private val brightest =
        if (blend == Blend.TRAILS) IntArray(chromaWidth * chromaHeight) { -1 } else null
    private val workers = min(4, Runtime.getRuntime().availableProcessors())
    private val pool = Executors.newFixedThreadPool(workers)

    var frames = 0
        private set

    fun add(yPlane: Plane, uPlane: Plane, vPlane: Plane) {
        check(frames < ExposurePlan.MAX_FRAMES) { "Too many frames" }
        inBands { from, to -> addBand(yPlane, uPlane, vPlane, from, to) }
        frames++
    }

    /** Runs [work] over bands of chroma rows; each chroma row covers two luma rows. */
    private fun inBands(work: (Int, Int) -> Unit) {
        val tasks = (0 until workers).map { i ->
            Callable { work(chromaHeight * i / workers, chromaHeight * (i + 1) / workers) }
        }
        pool.invokeAll(tasks).forEach { it.get() }
    }

    private fun addBand(yPlane: Plane, uPlane: Plane, vPlane: Plane, from: Int, to: Int) {
        val yData = yPlane.data.duplicate()
        val uData = uPlane.data.duplicate()
        val vData = vPlane.data.duplicate()
        val rows = Array(2) { ByteArray(width) }
        val uRow = ByteArray((chromaWidth - 1) * uPlane.pixelStride + 1)
        val vRow = ByteArray((chromaWidth - 1) * vPlane.pixelStride + 1)
        for (cy in from until to) {
            for (k in 0..1) {
                val row = rows[k]
                yData.position((cy * 2 + k) * yPlane.rowStride)
                yData.get(row)
                addLumaRow(row, (cy * 2 + k) * width)
            }
            uData.position(cy * uPlane.rowStride)
            uData.get(uRow)
            vData.position(cy * vPlane.rowStride)
            vData.get(vRow)
            addChromaRow(rows, uRow, uPlane.pixelStride, vRow, vPlane.pixelStride, cy * chromaWidth)
        }
    }

    private fun addLumaRow(row: ByteArray, offset: Int) {
        when (blend) {
            Blend.SMOOTH -> for (x in 0 until width) {
                luma[offset + x] += LINEAR[row[x].toInt() and 0xFF]
            }
            Blend.TRAILS -> for (x in 0 until width) {
                luma[offset + x] = max(luma[offset + x], LINEAR[row[x].toInt() and 0xFF])
            }
            Blend.ADD -> for (x in 0 until width) {
                luma[offset + x] = min(WHITE, luma[offset + x] + LINEAR[row[x].toInt() and 0xFF])
            }
        }
    }

    private fun addChromaRow(
        lumaRows: Array<ByteArray>, uRow: ByteArray, uStep: Int, vRow: ByteArray, vStep: Int, offset: Int,
    ) {
        val best = brightest
        for (x in 0 until chromaWidth) {
            val newU = uRow[x * uStep].toInt() and 0xFF
            val newV = vRow[x * vStep].toInt() and 0xFF
            if (best == null) {
                u[offset + x] += newU
                v[offset + x] += newV
            } else {
                // Take the colour from the frame that was brightest here.
                val light = (lumaRows[0][x * 2].toInt() and 0xFF) + (lumaRows[0][x * 2 + 1].toInt() and 0xFF) +
                    (lumaRows[1][x * 2].toInt() and 0xFF) + (lumaRows[1][x * 2 + 1].toInt() and 0xFF)
                if (light > best[offset + x]) {
                    best[offset + x] = light
                    u[offset + x] = newU
                    v[offset + x] = newV
                }
            }
        }
    }

    /** Forgets all frames, to start the next picture. */
    fun reset() {
        luma.fill(0)
        u.fill(0)
        v.fill(0)
        brightest?.fill(-1)
        frames = 0
    }

    /** The merged picture as NV21 bytes, ready for a JPEG encoder. */
    fun toNv21(): ByteArray {
        check(frames > 0) { "No frames" }
        val out = ByteArray(width * height + 2 * chromaWidth * chromaHeight)
        val lumaCount = if (blend == Blend.SMOOTH) frames else 1
        val chromaCount = if (blend == Blend.TRAILS) 1 else frames
        inBands { from, to ->
            for (i in from * 2 * width until to * 2 * width) {
                out[i] = GAMMA[(luma[i] + lumaCount / 2) / lumaCount]
            }
            for (i in from * chromaWidth until to * chromaWidth) {
                val at = width * height + i * 2
                out[at] = ((v[i] + chromaCount / 2) / chromaCount).toByte()
                out[at + 1] = ((u[i] + chromaCount / 2) / chromaCount).toByte()
            }
        }
        return out
    }

    override fun close() {
        pool.shutdown()
    }

    private companion object {
        const val WHITE = 65_535
        val LINEAR = IntArray(256) { ((it / 255.0).pow(2.2) * WHITE).toInt() }
        val GAMMA = ByteArray(WHITE + 1) {
            ((it / WHITE.toDouble()).pow(1 / 2.2) * 255 + 0.5).toInt().toByte()
        }
    }
}
