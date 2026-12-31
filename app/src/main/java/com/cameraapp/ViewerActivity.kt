package com.cameraapp

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import com.cameraapp.databinding.ActivityViewerBinding
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors
import kotlin.math.abs

/** Shows one photo or video at full size. Swipe for the next, pinch to zoom in. */
class ViewerActivity : Activity() {

    private lateinit var ui: ActivityViewerBinding
    private lateinit var swipe: GestureDetector
    private val library by lazy { MediaLibrary(applicationContext) }
    private val loader = Executors.newSingleThreadExecutor()
    private var shots = emptyList<Shot>()
    private var index = -1
    private var barsShown = true

    /** True while a finger that came down on a bar stays down: its moves are not swipes. */
    private var onBars = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ActivityViewerBinding.inflate(layoutInflater)
        setContentView(ui.root)
        window.fillScreen()
        // Only the bars: the picture may use the whole screen.
        ui.bar.padForBars(bottom = false)
        ui.controls.padForBars(top = false)
        ui.back.setOnClickListener { finish() }
        ui.share.setOnClickListener { share() }
        ui.delete.setOnClickListener { askToDelete() }
        ui.play.setOnClickListener {
            if (ui.video.isPlaying) ui.video.pause() else ui.video.start()
            showPlace()
        }
        ui.place.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) ui.video.seekTo(value)
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
        ui.video.setOnPreparedListener { it.isLooping = true }
        ui.video.setOnErrorListener { _, _, _ -> say(R.string.cannot_open); true }
        swipe = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(from: MotionEvent?, to: MotionEvent, speedX: Float, speedY: Float): Boolean {
                val far = 80 * resources.displayMetrics.density
                val moved = to.x - (from?.x ?: return false)
                if (ui.photo.isZoomed || abs(moved) < far || abs(speedX) < abs(speedY) * 2) return false
                show(index + if (moved < 0) 1 else -1)
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                showBars(!barsShown)
                return true
            }
        })
        val wanted = savedInstanceState?.getString("uri")?.let(Uri::parse) ?: intent.data
        loader.execute {
            val found = library.shots()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                shots = found
                val at = found.indexOfFirst { it.uri == wanted }
                if (at >= 0) show(at) else finish()
            }
        }
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        shots.getOrNull(index)?.let { state.putString("uri", it.uri.toString()) }
    }

    override fun onDestroy() {
        loader.shutdownNow()
        super.onDestroy()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            onBars = barsShown && (event.y < ui.bar.bottom || ui.controls.visibility == View.VISIBLE && event.y > ui.controls.top)
        }
        if (onBars) return super.dispatchTouchEvent(event)
        // Two fingers mean a pinch, never a swipe.
        if (event.pointerCount == 1) swipe.onTouchEvent(event)
        else swipe.onTouchEvent(MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL })
        return super.dispatchTouchEvent(event)
    }

    override fun onPause() {
        ui.root.removeCallbacks(tick)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        ui.root.post(tick)
    }

    /** Shows or hides both bars as one. Photos have only the top one. */
    private fun showBars(show: Boolean) {
        barsShown = show
        ui.bar.visibility = if (show) View.VISIBLE else View.GONE
        val isVideo = shots.getOrNull(index)?.isVideo == true
        ui.controls.visibility = if (show && isVideo) View.VISIBLE else View.GONE
        showPlace()
    }

    private val tick = object : Runnable {
        override fun run() {
            showPlace()
            ui.root.postDelayed(this, 200)
        }
    }

    private fun showPlace() {
        if (ui.controls.visibility != View.VISIBLE) return
        val playing = ui.video.isPlaying
        ui.play.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        ui.play.contentDescription = getString(if (playing) R.string.pause else R.string.play)
        val length = maxOf(0, ui.video.duration) // -1 until the video is ready.
        ui.place.max = length
        if (!ui.place.isPressed) ui.place.progress = ui.video.currentPosition
        ui.clock.text = getString(R.string.place_of, time(ui.place.progress), time(length))
    }

    private fun time(ms: Int) = getString(R.string.video_length, ms / 60_000, ms / 1000 % 60)

    private fun show(at: Int) {
        val shot = shots.getOrNull(at) ?: return
        index = at
        showBars(barsShown)
        NewShots(applicationContext).seen(listOf(shot.uri))
        ui.title.text = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(shot.takenAt * 1000))
        ui.video.stopPlayback()
        ui.photo.setImageDrawable(null)
        ui.video.visibility = if (shot.isVideo) View.VISIBLE else View.GONE
        ui.photo.visibility = if (shot.isVideo) View.GONE else View.VISIBLE
        if (shot.isVideo) {
            ui.video.setVideoURI(shot.uri)
            ui.video.start()
            return
        }
        loader.execute {
            val picture = try {
                ImageDecoder.decodeDrawable(ImageDecoder.createSource(contentResolver, shot.uri)) { decoder, info, _ ->
                    // Past this size Android will not draw a picture.
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > 4096) decoder.setTargetSampleSize((longest + 4095) / 4096)
                }
            } catch (_: IOException) {
                null
            }
            runOnUiThread {
                if (shots.getOrNull(index) != shot) return@runOnUiThread // Swiped on already.
                if (picture == null) say(R.string.cannot_open) else ui.photo.setImageDrawable(picture)
            }
        }
    }

    private fun share() {
        val shot = shots.getOrNull(index) ?: return
        val send = Intent(Intent.ACTION_SEND)
            .setType(if (shot.isVideo) "video/mp4" else "image/jpeg")
            .putExtra(Intent.EXTRA_STREAM, shot.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, null))
    }

    private fun askToDelete() {
        val shot = shots.getOrNull(index) ?: return
        AlertDialog.Builder(this)
            .setMessage(R.string.are_you_sure)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ -> delete(shot) }
            .show()
    }

    private fun delete(shot: Shot) {
        if (!library.delete(shot.uri)) return say(R.string.cannot_delete)
        shots = shots - shot
        if (shots.isEmpty()) finish() else show(index.coerceAtMost(shots.lastIndex))
    }

    private fun say(message: Int) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}
