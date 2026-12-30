package com.cameraapp

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.BaseAdapter
import com.cameraapp.databinding.ActivityGalleryBinding
import com.cameraapp.databinding.ItemShotBinding
import java.util.concurrent.Executors

/** A grid of everything taken with this app. */
class GalleryActivity : Activity() {

    private lateinit var ui: ActivityGalleryBinding
    private val library by lazy { MediaLibrary(applicationContext) }
    private val loader = Executors.newFixedThreadPool(3)
    private val thumbnails = LruCache<String, Bitmap>(200)
    private var shots = emptyList<Shot>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ActivityGalleryBinding.inflate(layoutInflater)
        setContentView(ui.root)
        ui.root.padForBars()
        ui.back.setOnClickListener { finish() }
        ui.grid.adapter = adapter
        ui.grid.emptyView = ui.empty
        ui.grid.setOnItemClickListener { _, _, position, _ ->
            startActivity(Intent(this, ViewerActivity::class.java).setData(shots[position].uri))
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

/** Keeps content clear of the system bars and the camera cut-out. */
fun View.padForBars() = setOnApplyWindowInsetsListener { view, insets ->
    val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
    view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
    WindowInsets.CONSUMED
}
