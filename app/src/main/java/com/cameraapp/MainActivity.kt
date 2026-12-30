package com.cameraapp

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.ScaleGestureDetector
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.SeekBar
import com.cameraapp.databinding.ActivityMainBinding
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : Activity(), CameraController.Events {

    private lateinit var ui: ActivityMainBinding
    private lateinit var camera: CameraController
    private val prefs by lazy { getPreferences(MODE_PRIVATE) }
    private val clock = Handler(Looper.getMainLooper())

    private val loader = Executors.newSingleThreadExecutor()
    private var lenses = emptyList<Lens>()
    private var lensIndex = 0
    private var mode = Mode.PHOTO
    private var zoom = 1f
    private var zoomLocked = false
    private var stabilise = false
    private var focus = Focus.AUTO
    private var blend = Blend.SMOOTH
    private var output = Output.PHOTO
    private var eachNs = 1_000_000_000L
    private var timerSeconds = 2
    private var timeNs = 4_000_000_000L
    private var manualIso: Int? = null
    private var metered: Double? = null
    private var activeLimits: SensorLimits? = null

    private var resumed = false
    private var opened = false
    private var ready = false
    private var phase = Phase.IDLE

    /** How far the phone is turned clockwise. Read from the screen, so a photo saves the way it looked. */
    @Suppress("DEPRECATION")
    private val deviceRotation get() = (360 - windowManager.defaultDisplay.rotation * 90) % 360

    private enum class Phase { IDLE, COUNTDOWN, EXPOSING, SAVING }

    private val lens get() = lenses.getOrNull(lensIndex)
    private val isoStops: List<Int?>
        get() {
            val limits = lens?.limits ?: return listOf(null)
            val stops = generateSequence(50) { it * 2 }.takeWhile { it < limits.maxIso }.filter { it > limits.minIso }
            return listOf(null, limits.minIso) + stops + limits.maxIso
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setDecorFitsSystemWindows(false)
        window.insetsController?.apply {
            hide(WindowInsets.Type.statusBars())
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        ui.root.setOnApplyWindowInsetsListener { view, insets ->
            val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            // Lift the controls over the keyboard, and leave the preview alone.
            val keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom
            val upright = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
            ui.panel.translationY = if (upright) -maxOf(0, keyboard - safe.bottom).toFloat() else 0f
            WindowInsets.CONSUMED
        }
        camera = CameraController(applicationContext, this)
        // Turning from one landscape side to the other changes no size, so only this reports it.
        getSystemService(DisplayManager::class.java).registerDisplayListener(turned, clock)
        ui.root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> ui.root.post(::arrange) }
        load()
        connectControls()
        render()
    }

    private val turned = object : DisplayManager.DisplayListener {
        override fun onDisplayChanged(id: Int) = arrange()
        override fun onDisplayAdded(id: Int) = Unit
        override fun onDisplayRemoved(id: Int) = Unit
    }

    override fun onDestroy() {
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(turned)
        loader.shutdown()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        arrange()
    }

    /** Upright, the controls sit under the preview; on its side, they sit to the right of it. */
    private fun arrange() {
        val sideways = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        if (sideways) {
            val room = ui.root.width - ui.root.paddingLeft - ui.root.paddingRight - ui.preview.width
            val least = (300 * resources.displayMetrics.density).toInt()
            ui.preview.place(match, match, Gravity.START or Gravity.CENTER_VERTICAL)
            ui.panel.place(maxOf(room, least), match, Gravity.END)
            ui.status.place(maxOf(ui.preview.width, least), wrap, Gravity.TOP or Gravity.START)
        } else {
            ui.preview.place(match, wrap, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            ui.panel.place(match, wrap, Gravity.BOTTOM)
            ui.status.place(match, wrap, Gravity.TOP)
        }
        @Suppress("DEPRECATION")
        ui.preview.turn(windowManager.defaultDisplay.rotation)
    }

    private fun View.place(width: Int, height: Int, gravity: Int) {
        val now = layoutParams as FrameLayout.LayoutParams
        if (now.width == width && now.height == height && now.gravity == gravity) return
        layoutParams = FrameLayout.LayoutParams(width, height, gravity)
    }

    private fun load() {
        mode = if (prefs.getBoolean("long", false)) Mode.LONG else Mode.PHOTO
        stabilise = prefs.getBoolean("stabilise", false)
        blend = Blend.entries.getOrElse(prefs.getInt("blend", 0)) { Blend.SMOOTH }
        output = Output.entries.getOrElse(prefs.getInt("output", 0)) { Output.PHOTO }
        eachNs = prefs.getLong("each", eachNs)
        timerSeconds = prefs.getInt("timer", 2)
        timeNs = prefs.getLong("time", timeNs)
        manualIso = prefs.getInt("iso", 0).takeIf { it > 0 }
    }

    private fun store() = prefs.edit()
        .putBoolean("long", mode == Mode.LONG)
        .putBoolean("stabilise", stabilise)
        .putInt("blend", blend.ordinal)
        .putInt("output", output.ordinal)
        .putLong("each", eachNs)
        .putInt("timer", timerSeconds)
        .putLong("time", timeNs)
        .putInt("iso", manualIso ?: 0)
        .apply()

    private fun connectControls() {
        ui.preview.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) = openCamera()
            override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) {
                camera.previewSize?.let { t.setDefaultBufferSize(it.width, it.height) }
            }
            override fun onSurfaceTextureUpdated(t: SurfaceTexture) = Unit
            override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean {
                closeCamera()
                return true
            }
        }
        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                changeZoom(zoom * detector.scaleFactor)
                return true
            }
        })
        ui.preview.setOnTouchListener { view, event ->
            if (event.action == android.view.MotionEvent.ACTION_DOWN) endTyping()
            if (event.action == android.view.MotionEvent.ACTION_UP) view.performClick()
            pinch.onTouchEvent(event)
        }

        ui.zoomBar.max = ZoomScale.STEPS
        ui.zoomBar.onSlide { step -> lens?.let { changeZoom(it.zoom.ratioAt(step)) } }
        ui.zoomLock.setOnClickListener { zoomLocked = !zoomLocked; render() }
        ui.stabiliser.setOnClickListener {
            stabilise = !stabilise
            camera.setStabilise(stabilise)
            render()
        }
        ui.focus.setOnClickListener {
            focus = Focus.entries[(focus.ordinal + 1) % Focus.entries.size]
            camera.setFocus(focus)
            render()
        }
        ui.lens.setOnClickListener {
            lensIndex = (lensIndex + 1) % lenses.size
            zoom = lens!!.zoom.clamp(1f)
            focus = Focus.AUTO
            zoomLocked = false
            metered = null
            activeLimits = null
            closeCamera()
            openCamera()
        }
        for (box in listOf(ui.minutes, ui.seconds)) {
            box.addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable) {
                    if (!box.hasFocus()) return
                    val typed = ShutterTimes.parse(ui.minutes.text.toString(), ui.seconds.text.toString()) ?: return
                    timeNs = typed
                    renderPlan()
                }
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = Unit
            })
        }
        ui.seconds.setOnEditorActionListener { _, _, _ -> endTyping(); true }
        ui.isoBar.onSlide { manualIso = isoStops.getOrNull(it); render() }
        ui.blend.setOnClickListener { blend = Blend.entries[(blend.ordinal + 1) % Blend.entries.size]; render() }
        ui.eachBar.max = ShutterTimes.perVideoFrame.lastIndex
        ui.eachBar.onSlide { eachNs = ShutterTimes.perVideoFrame[it]; render() }
        ui.output.setOnClickListener {
            val wasVideo = output != Output.PHOTO
            output = Output.entries[(output.ordinal + 1) % Output.entries.size]
            if (wasVideo != (output != Output.PHOTO)) {
                ready = false
                camera.setMode(mode, output != Output.PHOTO)
            }
            render()
        }
        ui.timer.setOnClickListener {
            timerSeconds = when (timerSeconds) { 0 -> 2; 2 -> 10; else -> 0 }
            render()
        }
        ui.modePhoto.setOnClickListener { changeMode(Mode.PHOTO) }
        ui.modeLong.setOnClickListener { changeMode(Mode.LONG) }
        ui.gallery.setOnClickListener { startActivity(Intent(this, GalleryActivity::class.java)) }
        ui.shutter.setOnClickListener { pressShutter() }
    }

    /** Closes the keyboard and tidies the boxes, so 90 seconds shows as 1 min 30 sec. */
    private fun endTyping() {
        if (!ui.minutes.hasFocus() && !ui.seconds.hasFocus()) return
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(ui.root.windowToken, 0)
        ui.root.requestFocus()
        render()
    }

    private fun SeekBar.onSlide(change: (Int) -> Unit) =
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) change(value)
            }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })

    private fun changeZoom(value: Float) {
        val current = lens ?: return
        if (zoomLocked || phase != Phase.IDLE) return render()
        zoom = current.zoom.clamp(value)
        camera.setZoom(zoom)
        render()
    }

    private fun changeMode(value: Mode) {
        if (mode == value || phase != Phase.IDLE) return
        if (value == Mode.LONG && lens?.limits == null) return say("This lens gives apps no control of the shutter")
        mode = value
        ready = false
        camera.setMode(value, output != Output.PHOTO)
        render()
    }

    // Shutter

    private fun pressShutter() {
        endTyping()
        when (phase) {
            Phase.COUNTDOWN -> { clock.removeCallbacksAndMessages(null); finish("Cancelled") }
            Phase.EXPOSING -> { ui.shutter.isEnabled = false; camera.stopLong() }
            Phase.SAVING -> Unit
            Phase.IDLE -> when {
                !ready -> Unit
                mode == Mode.PHOTO -> { phase = Phase.SAVING; camera.takePhoto(deviceRotation); render() }
                tooShort() -> say("Too short for a video. Raise Time or lower Each.")
                else -> { phase = Phase.COUNTDOWN; countDown(timerSeconds); render() }
            }
        }
    }

    private fun countDown(left: Int) {
        if (left > 0) {
            say("$left")
            clock.postDelayed({ countDown(left - 1) }, 1000)
            return
        }
        val plan = plan() ?: return finish("This lens gives apps no control of the shutter")
        phase = Phase.SAVING // Until the camera says the shutter is open.
        say("Hold still")
        camera.startLong(plan, blend, clip(), deviceRotation)
    }

    private fun plan() = (activeLimits ?: lens?.limits)?.let {
        clip()?.exposure(manualIso, metered, it, blend) ?: ExposurePlan.create(timeNs, manualIso, metered, it, blend)
    }

    private fun clip() =
        if (output == Output.PHOTO) null else Clip(timeNs, minOf(eachNs, timeNs), output == Output.BUILD_UP)

    private fun tooShort() = (clip()?.videoFrames ?: Clip.MIN_FRAMES) < Clip.MIN_FRAMES

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_DOWN && keyCode != KeyEvent.KEYCODE_VOLUME_UP) {
            return super.onKeyDown(keyCode, event)
        }
        if (event.repeatCount == 0) pressShutter()
        return true
    }

    // Camera events

    override fun onPreview() {
        ready = true
        // A photo cut off by leaving the app never reports back.
        if (phase == Phase.SAVING && mode == Mode.PHOTO) phase = Phase.IDLE
        render()
    }

    override fun onMeter(metered: Double, limits: SensorLimits?) {
        if (phase == Phase.EXPOSING) return
        activeLimits = limits
        this.metered = metered
        renderPlan()
    }

    override fun onExposing(totalNs: Long) {
        if (!resumed) return
        phase = Phase.EXPOSING
        frames = 0
        tick(totalNs, SystemClock.elapsedRealtime())
        render()
    }

    private var frames = 0

    private fun tick(totalNs: Long, startedAt: Long) {
        if (phase != Phase.EXPOSING) return
        val passed = minOf((SystemClock.elapsedRealtime() - startedAt) / 1000.0, totalNs / 1e9)
        val count = when {
            output != Output.PHOTO -> "  •  $frames video frames"
            frames > 0 -> "  •  $frames frames"
            else -> ""
        }
        say(String.format(Locale.US, "%.1f of %s%s", passed, ShutterTimes.label(totalNs), count))
        clock.postDelayed({ tick(totalNs, startedAt) }, 100)
    }

    override fun onFrames(count: Int) { frames = count }

    override fun onProcessing() { phase = Phase.SAVING; say("Saving"); render() }

    override fun onDone(message: String) {
        finish(message)
        showLatest()
    }

    /** Puts the newest shot on the gallery button. */
    private fun showLatest() {
        if (isDestroyed) return // A video can finish saving after the screen has gone.
        loader.execute {
            val library = MediaLibrary(applicationContext)
            val picture = library.shots().firstOrNull()?.let(library::thumbnail)
            runOnUiThread { ui.gallery.setImageBitmap(picture) }
        }
    }

    override fun onCameraError(message: String) {
        opened = false
        ready = false
        finish(message)
    }

    private fun finish(message: String) {
        phase = Phase.IDLE
        say(message)
        clock.postDelayed({
            if (phase == Phase.IDLE && ui.status.text == message) ui.status.visibility = View.GONE
        }, 5000)
        render()
    }

    private fun say(message: String) {
        ui.status.text = message
        ui.status.visibility = View.VISIBLE
    }

    // Lifecycle

    override fun onResume() {
        super.onResume()
        resumed = true
        showLatest()
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera()
        else if (!asked) { asked = true; requestPermissions(arrayOf(Manifest.permission.CAMERA), 1) }
        else say("Allow the camera in Settings to use this app")
    }

    private var asked = false

    override fun onPause() {
        resumed = false
        clock.removeCallbacksAndMessages(null)
        if (phase == Phase.COUNTDOWN) phase = Phase.IDLE
        closeCamera()
        store()
        super.onPause()
    }

    private fun openCamera() {
        val texture = ui.preview.surfaceTexture ?: return
        if (!resumed || opened) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            if (lenses.isEmpty()) lenses = camera.lenses()
        } catch (e: CameraAccessException) {
            return say("Camera error: ${e.message}")
        }
        val current = lens ?: return say("This phone has no camera this app can use")
        if (current.limits == null) mode = Mode.PHOTO
        zoom = current.zoom.clamp(zoom)
        // The held distance is lost when the camera closes, so go back to auto.
        if (focus == Focus.HOLD) focus = Focus.AUTO
        opened = true
        ui.status.visibility = View.GONE
        camera.open(current, texture, mode, output != Output.PHOTO, zoom, stabilise, focus)
        render()
    }

    private fun closeCamera() {
        if (!opened) return
        opened = false
        ready = false
        camera.close()
    }

    // Drawing

    private fun render() {
        val idle = phase == Phase.IDLE
        // Do not turn the screen mid-shot.
        requestedOrientation = if (idle) ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        else ActivityInfo.SCREEN_ORIENTATION_LOCKED
        val long = mode == Mode.LONG
        val current = lens
        ui.zoomValue.text = String.format(Locale.US, "%.2fx", zoom)
        ui.zoomBar.progress = current?.zoom?.stepFor(zoom) ?: 0
        ui.zoomBar.isEnabled = idle && !zoomLocked
        ui.zoomLock.mark(if (zoomLocked) "Zoom locked" else "Lock zoom", zoomLocked)
        ui.stabiliser.mark(if (stabilise) "Steady: on" else "Steady: off", stabilise)
        ui.stabiliser.isEnabled = idle && current?.hasStabiliser == true
        ui.focus.mark(focus.label, focus != Focus.AUTO)
        ui.focus.isEnabled = idle
        ui.lens.mark(current?.label ?: "Lens", false)
        ui.lens.isEnabled = idle && lenses.size > 1

        ui.longPanel.visibility = if (long) View.VISIBLE else View.GONE
        if (!ui.minutes.hasFocus() && !ui.seconds.hasFocus()) {
            ui.minutes.setText(ShutterTimes.minutesPart(timeNs))
            ui.seconds.setText(ShutterTimes.secondsPart(timeNs))
        }
        val stops = isoStops
        ui.isoBar.max = stops.lastIndex
        ui.isoBar.progress = manualIso?.let { iso -> stops.indices.minBy { abs((stops[it] ?: 0) - iso) } } ?: 0
        ui.isoValue.text = manualIso?.toString() ?: "Auto"
        ui.eachRow.visibility = if (output == Output.PHOTO) View.GONE else View.VISIBLE
        ui.eachBar.progress = ShutterTimes.perVideoFrame.indices.minBy { abs(ShutterTimes.perVideoFrame[it] - eachNs) }
        ui.eachValue.text = ShutterTimes.label(eachNs)
        ui.output.mark("Save: ${output.label}", output != Output.PHOTO)
        ui.blend.mark("Blend: ${blend.label}", false)
        ui.timer.mark(if (timerSeconds == 0) "Timer: off" else "Timer: $timerSeconds s", timerSeconds > 0)
        for (control in listOf(ui.minutes, ui.seconds, ui.isoBar, ui.eachBar, ui.output, ui.blend, ui.timer)) control.isEnabled = idle

        ui.gallery.isEnabled = idle
        ui.modePhoto.mark(getString(R.string.photo), !long)
        ui.modeLong.mark(getString(R.string.long_exposure), long)
        ui.shutter.isActivated = phase == Phase.EXPOSING || phase == Phase.COUNTDOWN
        ui.shutter.isEnabled = when (phase) {
            Phase.IDLE -> ready
            Phase.SAVING -> false
            else -> true
        }
        renderPlan()
    }

    private fun renderPlan() {
        if (mode != Mode.LONG) return
        val plan = plan() ?: return
        val how = if (plan.stacked) {
            "About ${plan.frames} frames of ${ShutterTimes.label(plan.frameNs)}, ISO ${plan.iso}"
        } else {
            "One exposure of ${ShutterTimes.label(plan.frameNs)}, ISO ${plan.iso}"
        }
        val ev = plan.evOffset
        val light = when {
            ev == null -> "No light reading yet"
            ev > 0.5 -> String.format(Locale.US, "%.1f stops too bright", ev)
            ev < -0.5 -> String.format(Locale.US, "%.1f stops too dark", -ev)
            else -> "Brightness matches the meter"
        }
        val clip = clip()
        ui.planText.text = when {
            clip == null -> "$how\n$light"
            tooShort() -> "Too short for a video\nRaise Time or lower Each"
            else -> String.format(Locale.US, "%.1f s video, %d video frames\nISO %d. %s",
                clip.lengthNs / 1e9, clip.videoFrames, plan.iso, light)
        }
    }

    private fun android.widget.Button.mark(label: String, on: Boolean) {
        text = label
        setTextColor(getColor(if (on) R.color.accent else android.R.color.white))
    }
}
