package com.cameraapp

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.IOException

/** Encodes NV21 pictures to an MP4 in DCIM/CameraApp. Use from one thread. */
class VideoWriter(private val store: PhotoStore, private val width: Int, private val height: Int, rotation: Int) {

    private val uri: Uri = store.createVideo()
    private val file = store.openForWriting(uri)
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val muxer = MediaMuxer(file.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val info = MediaCodec.BufferInfo()
    private var track = -1

    var frames = 0
        private set

    init {
        try {
            muxer.setOrientationHint(rotation)
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
                )
                setInteger(MediaFormat.KEY_BIT_RATE, 25_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, Clip.FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT601_NTSC)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (e: Exception) {
            cancel()
            throw e
        }
    }

    fun add(nv21: ByteArray) {
        val index = nextInput()
        fill(codec.getInputImage(index) ?: throw IOException("The video encoder gave no buffer"), nv21)
        codec.queueInputBuffer(index, 0, width * height * 3 / 2, timeOf(frames), 0)
        frames++
        drain(false)
    }

    /** Completes the file and shows it in the gallery. */
    fun finish() {
        codec.queueInputBuffer(nextInput(), 0, 0, timeOf(frames), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        drain(true)
        muxer.stop()
        release()
        store.publish(uri)
    }

    /** Drops the unfinished file. */
    fun cancel() {
        release()
        store.discard(uri)
    }

    private fun release() {
        runCatching { codec.release() }
        runCatching { muxer.release() }
        runCatching { file.close() }
    }

    private fun timeOf(frame: Int) = frame * 1_000_000L / Clip.FPS

    private fun nextInput(): Int {
        repeat(MAX_TRIES) {
            val index = codec.dequeueInputBuffer(WAIT_US)
            if (index >= 0) return index
            drain(false)
        }
        throw IOException("The video encoder stalled")
    }

    private fun drain(toEnd: Boolean) {
        var idle = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (toEnd) WAIT_US else 0)
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!toEnd) return
                if (++idle > MAX_TRIES) throw IOException("The video encoder stalled")
            } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat)
                muxer.start()
            } else if (index >= 0) {
                val setup = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                val data = codec.getOutputBuffer(index)
                if (data != null && info.size > 0 && !setup) muxer.writeSampleData(track, data, info)
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            }
        }
    }

    /** Copies the picture in, squeezed from the camera's full range to the range video players expect. */
    private fun fill(image: Image, nv21: ByteArray) {
        val row = ByteArray(width)
        val luma = image.planes[0]
        for (y in 0 until height) {
            for (x in 0 until width) row[x] = LUMA[nv21[y * width + x].toInt() and 0xFF]
            luma.buffer.position(y * luma.rowStride)
            luma.buffer.put(row)
        }
        val u = image.planes[1]
        val v = image.planes[2]
        for (y in 0 until height / 2) for (x in 0 until width / 2) {
            val from = (height + y) * width + x * 2
            v.buffer.put(y * v.rowStride + x * v.pixelStride, CHROMA[nv21[from].toInt() and 0xFF])
            u.buffer.put(y * u.rowStride + x * u.pixelStride, CHROMA[nv21[from + 1].toInt() and 0xFF])
        }
    }

    private companion object {
        const val WAIT_US = 10_000L
        const val MAX_TRIES = 500
        val LUMA = ByteArray(256) { (16 + it * 219 / 255.0 + 0.5).toInt().toByte() }
        val CHROMA = ByteArray(256) { (128 + (it - 128) * 224 / 255.0 + 0.5).toInt().toByte() }
    }
}
