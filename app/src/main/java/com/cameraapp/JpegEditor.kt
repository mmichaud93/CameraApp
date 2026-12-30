package com.cameraapp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Applies tilt-shift to a finished JPEG. */
object JpegEditor {

    /** The new JPEG, and the details to write back into it. */
    fun tilt(jpeg: ByteArray, effect: TiltShift): Pair<ByteArray, Map<String, String>> {
        val old = ExifInterface(ByteArrayInputStream(jpeg))
        val details = KEPT.mapNotNull { tag -> old.getAttribute(tag)?.let { tag to it } }.toMap()
        val rotation = when (old.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: throw IOException("Cannot read the photo")
        val width = bitmap.width and 1.inv()
        val height = bitmap.height and 1.inv()
        val nv21 = toNv21(bitmap, width, height)
        bitmap.recycle()
        effect.apply(nv21, width, height, rotation)
        return encode(nv21, width, height) to details
    }

    fun encode(nv21: ByteArray, width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream(nv21.size / 4)
        YuvImage(nv21, ImageFormat.NV21, width, height, null).compressToJpeg(Rect(0, 0, width, height), 97, out)
        return out.toByteArray()
    }

    private fun toNv21(bitmap: Bitmap, width: Int, height: Int): ByteArray {
        val out = ByteArray(width * height * 3 / 2)
        val rows = IntArray(width * 2)
        for (y in 0 until height step 2) {
            bitmap.getPixels(rows, 0, width, 0, y, width, 2)
            for (i in rows.indices) {
                val c = rows[i]
                out[y * width + i] =
                    ((19595 * (c shr 16 and 0xFF) + 38470 * (c shr 8 and 0xFF) + 7471 * (c and 0xFF) + 32768) shr 16).toByte()
            }
            for (x in 0 until width step 2) {
                var r = 0
                var g = 0
                var b = 0
                for (c in intArrayOf(rows[x], rows[x + 1], rows[width + x], rows[width + x + 1])) {
                    r += c shr 16 and 0xFF
                    g += c shr 8 and 0xFF
                    b += c and 0xFF
                }
                val at = width * height + y / 2 * width + x
                out[at] = (128 + ((32768 * r - 27439 * g - 5329 * b) shr 18)).coerceIn(0, 255).toByte()
                out[at + 1] = (128 + ((-11059 * r - 21709 * g + 32768 * b) shr 18)).coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    private val KEPT = listOf(
        ExifInterface.TAG_ORIENTATION, ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
        ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_ISO_SPEED_RATINGS, ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
    )
}
