package com.cameraapp

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.BaseAdapter
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import com.cameraapp.databinding.ActivityGalleryBinding
import com.cameraapp.databinding.ItemShotBinding
import java.util.concurrent.Executors

/** A grid of everything taken with this app. Hold a shot to start picking several. */
class GalleryActivity : Activity() {

    private lateinit var ui: ActivityGalleryBinding
    private val library by lazy { MediaLibrary(applicationContext) }
    private val newShots by lazy { NewShots(applicationContext) }
    private val loader = Executors.newFixedThreadPool(3)
    private val thumbnails = LruCache<String, Bitmap>(200)
    private var shots = emptyList<Shot>()

    /** The picked shots; null when not picking. */
    private var picked: Set<Uri>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ActivityGalleryBinding.inflate(layoutInflater)
        setContentView(ui.root)
        window.fillScreen()
        ui.root.padForBars()
        ui.back.setOnClickListener { if (picked == null) finish() else pick(null) }
        ui.delete.setOnClickListener { askToDelete() }
        ui.grid.adapter = adapter
        ui.grid.emptyView = ui.empty
        ui.grid.setOnItemClickListener { _, _, position, _ ->
            val uri = shots[position].uri
            val now = picked
            when {
                now == null -> startActivity(Intent(this, ViewerActivity::class.java).setData(uri))
                uri in now -> pick((now - uri).ifEmpty { null })
                else -> pick(now + uri)
            }
        }
        ui.grid.setOnItemLongClickListener { _, _, position, _ ->
            pick(picked.orEmpty() + shots[position].uri)
            true
        }
        pick(null)
    }

    /** Back first stops picking, then leaves. Android 16 calls [stopPicking] instead of this. */
    @SuppressLint("GestureBackNavigation")
    @Deprecated("Kept for Android 15 and older")
    override fun onBackPressed() {
        if (picked != null) pick(null) else @Suppress("DEPRECATION") super.onBackPressed()
    }

    private val stopPicking: Any? =
        if (Build.VERSION.SDK_INT >= 33) android.window.OnBackInvokedCallback { pick(null) } else null

    private fun pick(next: Set<Uri>?) {
        if (Build.VERSION.SDK_INT >= 33 && (picked == null) != (next == null)) {
            val callback = stopPicking as android.window.OnBackInvokedCallback
            if (next == null) onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback)
            else onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        }
        picked = next
        ui.back.setImageResource(if (next == null) R.drawable.ic_back else R.drawable.ic_close)
        ui.back.contentDescription = getString(if (next == null) R.string.back_to_camera else android.R.string.cancel)
        ui.title.text = if (next == null) "" else getString(R.string.picked, next.size)
        ui.delete.visibility = if (next == null) View.INVISIBLE else View.VISIBLE
        adapter.notifyDataSetChanged()
    }

    private fun askToDelete() {
        val doomed = picked?.toList() ?: return
        AlertDialog.Builder(this)
            .setMessage(R.string.are_you_sure)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ -> delete(doomed) }
            .show()
    }

    private fun delete(doomed: List<Uri>) {
        pick(null)
        loader.execute {
            val gone = doomed.filter(library::delete)
            val left = library.shots()
            runOnUiThread {
                shots = left
                adapter.notifyDataSetChanged()
                if (gone.size < doomed.size) Toast.makeText(this, R.string.cannot_delete, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        loader.execute {
            val found = library.shots()
            runOnUiThread { shots = found; adapter.notifyDataSetChanged() }
        }
    }

    override fun onDestroy() {
        loader.shutdownNow()
        super.onDestroy()
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = shots.size
        override fun getItem(position: Int) = shots[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, old: View?, parent: ViewGroup): View {
            val cell = old?.let(ItemShotBinding::bind) ?: ItemShotBinding.inflate(layoutInflater, parent, false)
            val shot = shots[position]
            val key = shot.uri.toString()
            val isPicked = picked?.contains(shot.uri) == true
            cell.check.visibility = if (isPicked) View.VISIBLE else View.GONE
            cell.picture.alpha = if (isPicked) 0.5f else 1f
            cell.dot.visibility = if (newShots.contains(shot.uri)) View.VISIBLE else View.GONE
            cell.duration.visibility = if (shot.isVideo) View.VISIBLE else View.GONE
            val seconds = (shot.durationMs + 999) / 1000 // Rounded up, so a short clip is not 0:00.
            cell.duration.text = getString(R.string.video_length, seconds / 60, seconds % 60)
            cell.root.contentDescription = getString(if (shot.isVideo) R.string.video else R.string.photo)
            cell.root.tag = key
            cell.picture.setImageBitmap(thumbnails[key])
            if (thumbnails[key] == null && !loader.isShutdown) loader.execute {
                val picture = library.thumbnail(shot) ?: return@execute
                thumbnails.put(key, picture)
                // The cell may show another shot by now.
                runOnUiThread { if (cell.root.tag == key) cell.picture.setImageBitmap(picture) }
            }
            return cell.root
        }
    }
}

/** Hides the status and navigation bars; a swipe from the edge shows them for a moment. */
fun Window.fillScreen() {
    setDecorFitsSystemWindows(false)
    insetsController?.apply {
        hide(WindowInsets.Type.systemBars())
        systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
}

/** Keeps content clear of the system bars and the camera cut-out, but for an edge it does not touch. */
fun View.padForBars(top: Boolean = true, bottom: Boolean = true) = setOnApplyWindowInsetsListener { view, insets ->
    val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
    view.setPadding(safe.left, if (top) safe.top else 0, safe.right, if (bottom) safe.bottom else 0)
    WindowInsets.CONSUMED
}
