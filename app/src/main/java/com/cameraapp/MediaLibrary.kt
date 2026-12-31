package com.cameraapp

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import java.io.IOException

data class Shot(val uri: Uri, val isVideo: Boolean, val takenAt: Long, val durationMs: Long)

/** Finds the photos and videos this app saved. Android lets an app read its own files unasked. */
class MediaLibrary(private val context: Context) {

    /** Newest first. */
    fun shots(): List<Shot> =
        (query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false) +
            query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true))
            .sortedWith(compareByDescending<Shot> { it.takenAt }.thenByDescending { ContentUris.parseId(it.uri) })

    private fun query(source: Uri, video: Boolean): List<Shot> {
        val columns = mutableListOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED)
        if (video) columns += MediaStore.Video.Media.DURATION
        val where = "${MediaStore.MediaColumns.RELATIVE_PATH} = ?"
        return context.contentResolver
            .query(source, columns.toTypedArray(), where, arrayOf("DCIM/CameraApp/"), null)
            ?.use { rows ->
                List(rows.count) {
                    rows.moveToPosition(it)
                    Shot(
                        ContentUris.withAppendedId(source, rows.getLong(0)), video,
                        rows.getLong(1), if (video) rows.getLong(2) else 0,
                    )
                }
            }.orEmpty()
    }

    /** False if Android refused. */
    fun delete(uri: Uri): Boolean = try {
        context.contentResolver.delete(uri, null, null)
        NewShots(context).seen(listOf(uri))
        true
    } catch (_: SecurityException) {
        false
    }

    fun thumbnail(shot: Shot): Bitmap? = try {
        context.contentResolver.loadThumbnail(shot.uri, Size(384, 384), null)
    } catch (_: IOException) {
        null // Deleted, or the file cannot be read.
    }
}
