package com.cameraapp

import android.content.ContentValues
import android.content.Context
import android.media.ExifInterface
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Saves JPEGs to DCIM/CameraApp, where the gallery finds them. */
class PhotoStore(private val context: Context) {

    fun save(jpeg: ByteArray, exif: Map<String, String> = emptyMap()): Uri {
        val resolver = context.contentResolver
        val name = "CAM_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + ".jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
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
            resolver.update(
                uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null,
            )
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }
}
