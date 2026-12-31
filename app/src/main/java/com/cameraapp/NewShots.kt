package com.cameraapp

import android.content.ContentUris
import android.content.Context
import android.net.Uri

/** Remembers which shots the user has not looked at yet. Safe to use from any thread. */
class NewShots(context: Context) {
    private val prefs = context.getSharedPreferences("new_shots", Context.MODE_PRIVATE)

    fun add(uri: Uri) = change { it + key(uri) }

    fun seen(uris: List<Uri>) = change { it - uris.map(::key).toSet() }

    fun contains(uri: Uri) = key(uri) in all()

    private fun all(): Set<String> = prefs.getStringSet(IDS, null).orEmpty()

    private fun change(next: (Set<String>) -> Set<String>) = synchronized(LOCK) {
        prefs.edit().putStringSet(IDS, next(all()).toSet()).apply()
    }

    private fun key(uri: Uri) = ContentUris.parseId(uri).toString()

    private companion object {
        const val IDS = "ids"
        val LOCK = Any()
    }
}
