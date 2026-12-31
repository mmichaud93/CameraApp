package com.cameraapp

import android.content.ContentValues
import android.content.Context
import android.media.ExifInterface
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Saves photos and videos to DCIM/CameraApp, where the gallery finds them. */
class PhotoStore(private val context: Context) {

    /** Makes an empty video that stays hidden until [publish]. */
    fun createVideo(): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name("VID_", ".mp4"))
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/CameraApp")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        return context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("The phone refused to create the video file")
    }

    fun openForWriting(uri: Uri): ParcelFileDescriptor =
        context.contentResolver.openFileDescriptor(uri, "rw") ?: throw IOException("Cannot write the video")

    fun publish(uri: Uri) {
        NewShots(context).add(uri)
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        context.contentResolver.update(uri, values, null, null)
    }

    fun discard(uri: Uri) {
        context.contentResolver.delete(uri, null, null)
    }

    private fun name(prefix: String, suffix: String) =
        prefix + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + suffix

    fun save(jpeg: ByteArray, exif: Map<String, String> = emptyMap()): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name("CAM_", ".jpg"))
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/CameraApp")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("The phone refused to create the photo file")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("Cannot write the photo"))
                .use { it.write(jpeg) }
            if (exif.isNotEmpty()) {
                resolver.openFileDescriptor(uri, "rw")?.use { file ->
                    ExifInterface(file.fileDescriptor).apply {
                        exif.forEach { (tag, value) -> setAttribute(tag, value) }
                        saveAttributes()
                    }
                }
            }
            publish(uri)
        } catch (e: Exception) {
            discard(uri)
            throw e
        }
        return uri
    }
}
