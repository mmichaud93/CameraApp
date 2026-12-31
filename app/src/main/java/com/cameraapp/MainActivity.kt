package com.cameraapp

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.SpannableString
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.SeekBar
import com.cameraapp.databinding.ActivityMainBinding
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : Activity(), CameraController.Events {

    private lateinit var ui: ActivityMainBinding
    private lateinit var camera: CameraController
    private lateinit var presets: PresetList
    private lateinit var dialogs: PresetDialogs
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

    /** Where manual focus sits, in parts of a metre. */
    private var distance = 0f
    private var blend = Blend.SMOOTH
    private var output = Output.PHOTO
    private var eachNs = 1_000_000_000L
    private var everyNs = 2_000_000_000L
    private var lapseNs = 600_000_000_000L
    private var lapseEnds = false
    private var tilt = TiltWidth.OFF
    private var tiltCentre = 0.5f
    private val timers = mutableMapOf(Mode.PHOTO to 0, Mode.LONG to 2, Mode.LAPSE to 0)
    private var timeNs = 4_000_000_000L
    private var manualIso: Int? = null
    private var light: LightReading? = null
    private var activeLimits: SensorLimits? = null

    private var resumed = false
    private var opened = false
    private var ready = false
    private var phase = Phase.IDLE

    /** How far the phone is turned clockwise. Read from the screen, so a photo saves the way it looked. */
    @Suppress("DEPRECATION")
    private val deviceRotation get() = (360 - windowManager.defaultDisplay.rotation * 90) % 360

    private enum class Phase { IDLE, COUNTDOWN, EXPOSING, SAVING }

    private val tabs
        get() = listOf(ui.modePhoto to Mode.PHOTO, ui.modeLong to Mode.LONG, ui.modeLapse to Mode.LAPSE)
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
        presets = PresetList(prefs.getString("presets", null)) { prefs.edit().putString("presets", it).apply() }
        dialogs = PresetDialogs(this, presets, ::settings, ::use, ::render)
        if (!prefs.getBoolean("readyMade", false)) {
            presets.addReadyMade()
            prefs.edit().putBoolean("readyMade", true).apply()
        }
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
        dialogs.close()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        arrange()
    }

    /**
     * Upright: modes, picture, settings, from the top down. On its side: the picture at the left,
     * and at the right the modes with the settings under them.
     */
    private fun arrange() {
        // The settings are away while the camera works; the picture must not jump into their room.
        if (phase == Phase.EXPOSING || phase == Phase.COUNTDOWN) return
        val sideways = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val tabsHeight = ui.tabs.layoutParams.height
        arrangeLooks(sideways)
        if (sideways) {
            val room = ui.root.width - ui.root.paddingLeft - ui.root.paddingRight - ui.preview.width
            val width = room.coerceIn(dp(250), dp(290))
            ui.preview.place(match, match)
            ui.stage.place(wrap, match, Gravity.START, left = maxOf(0, (room - width) / 2))
            ui.tabs.place(width, tabsHeight, Gravity.TOP or Gravity.END)
            ui.panel.place(width, wrap, Gravity.TOP or Gravity.END, top = tabsHeight)
            ui.lensRows.place(width, wrap, Gravity.BOTTOM or Gravity.END)
        } else {
            val height = ui.root.height - ui.root.paddingTop - ui.root.paddingBottom
            val settings = if (ui.panel.visibility == View.VISIBLE) ui.panel.height else 0
            // With every setting in view the full picture may not fit, so make it smaller.
            val room = height - tabsHeight - ui.lensRows.height - settings
            val full = (ui.root.width - ui.root.paddingLeft - ui.root.paddingRight) * 4 / 3
            val picture = if (room in 1 until full) maxOf(room, full / 2) else full
            ui.preview.place(match, picture)
            ui.stage.place(wrap, wrap, Gravity.TOP or Gravity.CENTER_HORIZONTAL, top = tabsHeight)
            ui.tabs.place(match, tabsHeight, Gravity.TOP)
            ui.panel.place(match, wrap, Gravity.TOP, top = tabsHeight + picture)
            ui.lensRows.place(match, wrap, Gravity.BOTTOM)
        }
        @Suppress("DEPRECATION")
        ui.preview.turn(windowManager.defaultDisplay.rotation)
    }

    /** Blend and Save as share a row upright, to leave room for the zoom under them. */
    private fun arrangeLooks(sideways: Boolean) {
        val direction = if (sideways) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        if (ui.looks.orientation == direction) return
        ui.looks.orientation = direction
        for (i in 0 until ui.looks.childCount) ui.looks.getChildAt(i).updateParams {
            this.width = if (sideways) ViewGroup.LayoutParams.MATCH_PARENT else 0
            weight = if (sideways) 0f else 10f + 2 * i // the second has longer words
        }
        ui.outputLabel.updateParams { this.width = dp(if (sideways) 72 else 60) }
        ui.outputLabel.setPadding(if (sideways) 0 else dp(12), 0, 0, 0)
    }

    private fun View.updateParams(change: LinearLayout.LayoutParams.() -> Unit) {
        layoutParams = (layoutParams as LinearLayout.LayoutParams).apply(change)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun View.place(width: Int, height: Int, gravity: Int = Gravity.TOP, left: Int = 0, top: Int = 0) {
        val now = layoutParams as FrameLayout.LayoutParams
        if (now.width == width && now.height == height && now.gravity == gravity &&
            now.leftMargin == left && now.topMargin == top
        ) return
        layoutParams = FrameLayout.LayoutParams(width, height, gravity).apply { setMargins(left, top, 0, 0) }
    }

    private fun load() {
        mode = Mode.entries.getOrElse(prefs.getInt("mode", 0)) { Mode.PHOTO }
        everyNs = prefs.getLong("every", everyNs)
        lapseNs = prefs.getLong("lapse", 0).takeIf { it > 0 } ?: lapseNs
        lapseEnds = prefs.getBoolean("lapseEnds", false)
        tilt = TiltWidth.entries.getOrElse(prefs.getInt("tilt", 0)) { TiltWidth.OFF }
        tiltCentre = prefs.getFloat("tiltCentre", tiltCentre)
        distance = prefs.getFloat("distance", 0f)
        focus = when {
            prefs.getBoolean("focusManual", false) -> Focus.MANUAL
            prefs.getBoolean("focusFar", false) -> Focus.FAR
            else -> Focus.AUTO
        }
        stabilise = prefs.getBoolean("stabilise", false)
        blend = Blend.entries.getOrElse(prefs.getInt("blend", 0)) { Blend.SMOOTH }
        output = Output.entries.getOrElse(prefs.getInt("output", 0)) { Output.PHOTO }
        eachNs = prefs.getLong("each", eachNs)
        for (each in Mode.entries) timers[each] = prefs.getInt("timer$each", timers.getValue(each))
        timeNs = prefs.getLong("time", timeNs)
        manualIso = prefs.getInt("iso", 0).takeIf { it > 0 }
    }

    private fun store() = prefs.edit()
        .putInt("mode", mode.ordinal)
        .putLong("every", everyNs)
        .putLong("lapse", lapseNs)
        .putBoolean("lapseEnds", lapseEnds)
        .putInt("tilt", tilt.ordinal)
        .putFloat("tiltCentre", tiltCentre)
        .putBoolean("focusFar", focus == Focus.FAR)
        .putBoolean("focusManual", focus == Focus.MANUAL)
        .putFloat("distance", distance)
        .putBoolean("stabilise", stabilise)
        .putInt("blend", blend.ordinal)
        .putInt("output", output.ordinal)
        .putLong("each", eachNs)
        .putLong("time", timeNs)
        .putInt("iso", manualIso ?: 0)
        .apply { timers.forEach { (mode, seconds) -> putInt("timer$mode", seconds) } }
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
            if (event.action == MotionEvent.ACTION_DOWN) endTyping()
            if (event.action == MotionEvent.ACTION_UP) view.performClick()
            moveBand(event)
            pinch.onTouchEvent(event)
        }

        ui.zoomBar.max = ZoomScale.STEPS
        ui.zoomBar.onSlide { step -> lens?.let { changeZoom(it.zoom.ratioAt(step)) } }
        ui.zoomValue.setOnClickListener { changeZoom(1f) }
        ui.zoomLock.setOnClickListener { zoomLocked = !zoomLocked; render() }
        ui.stabiliser.setOnClickListener {
            stabilise = !stabilise
            camera.setStabilise(stabilise)
            render()
        }
        ui.focus.setOnClickListener {
            focus = Focus.entries[(focus.ordinal + 1) % Focus.entries.size]
            if (focus == Focus.MANUAL && lens?.nearest == 0f) focus = Focus.FAR
            // Start from where the autofocus had it.
            if (focus == Focus.MANUAL) distance = camera.lastDistance ?: distance
            camera.setFocus(focus, distance)
            render()
        }
        ui.focusBar.max = FocusScale.STEPS
        ui.focusBar.onSlide { step ->
            distance = FocusScale(lens?.nearest ?: 0f).distanceAt(step)
            camera.setFocus(focus, distance)
            render()
        }
        ui.lens.setOnClickListener {
            lensIndex = (lensIndex + 1) % lenses.size
            zoom = lens!!.zoom.clamp(1f)
            focus = Focus.AUTO
            zoomLocked = false
            light = null
            activeLimits = null
            closeCamera()
            openCamera()
        }
        onTyped(ui.minutes, ui.seconds) { typed -> if (typed != null) timeNs = minOf(typed, ShutterTimes.LONGEST) }
        onTyped(null, ui.everySeconds) { typed -> if (typed != null) everyNs = maxOf(typed, Lapse.SHORTEST_NS) }
        onTyped(ui.forMinutes, ui.forSeconds) { typed -> if (typed != null) lapseNs = typed }
        ui.run.dropDown(
            R.string.until_stopped to { lapseEnds = false },
            R.string.set_time to { lapseEnds = true },
        )
        ui.tilt.setOnClickListener {
            if (tilt == TiltWidth.OFF) finish("Drag on the picture to move the sharp band")
            tilt = TiltWidth.entries[(tilt.ordinal + 1) % TiltWidth.entries.size]
            render()
        }
        ui.isoBar.onSlide { manualIso = isoStops.getOrNull(it); render() }
        ui.blend.dropDown(
            R.string.smooth to { blend = Blend.SMOOTH },
            R.string.trails to { blend = Blend.TRAILS },
            R.string.add_light to { blend = Blend.ADD },
        )
        ui.output.dropDown(
            R.string.photo to { changeOutput(Output.PHOTO) },
            R.string.blur_video to { changeOutput(Output.BLUR_VIDEO) },
            R.string.build_up to { changeOutput(Output.BUILD_UP) },
        )
        ui.eachBar.max = ShutterTimes.perVideoFrame.lastIndex
        ui.eachBar.onSlide { eachNs = ShutterTimes.perVideoFrame[it]; render() }
        ui.presets.setOnClickListener { endTyping(); dialogs.showList() }
        ui.timer.setOnClickListener {
            timers[mode] = when (timers[mode]) { 0 -> 2; 2 -> 10; else -> 0 }
            render()
        }
        for ((tab, value) in tabs) tab.setOnClickListener { endTyping(); changeMode(value) }
        ui.gallery.setOnClickListener { startActivity(Intent(this, GalleryActivity::class.java)) }
        ui.shutter.setOnClickListener { pressShutter() }
    }

    /** Reports the time in a pair of boxes as it is typed; null means zero or not a time. */
    private fun onTyped(minutes: EditText?, seconds: EditText, change: (Long?) -> Unit) {
        for (box in listOfNotNull(minutes, seconds)) box.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) {
                if (!box.hasFocus()) return
                change(ShutterTimes.parse(minutes?.text?.toString().orEmpty(), seconds.text.toString(), LONGEST_LAPSE))
                renderPlan()
            }
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) = Unit
        })
        seconds.setOnEditorActionListener { _, _, _ -> endTyping(); true }
    }

    /** Closes the keyboard and tidies the boxes, so 90 seconds shows as 1 min 30 sec. */
    private fun endTyping() {
        if (currentFocus !is EditText) return
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(ui.root.windowToken, 0)
        ui.root.requestFocus()
        render()
    }

    private fun Button.dropDown(vararg choices: Pair<Int, () -> Unit>) = setOnClickListener {
        endTyping()
        PopupMenu(this@MainActivity, this).apply {
            for ((words, choose) in choices) menu.add(words).setOnMenuItemClickListener {
                if (phase == Phase.IDLE) choose()
                render()
                true
            }
        }.show()
    }

    private fun changeOutput(value: Output) {
        val wasVideo = wantsVideo
        output = value
        if (wasVideo == wantsVideo) return
        ready = false
        camera.setMode(mode, wantsVideo)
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

    /** One finger moves the sharp band; two fingers zoom. */
    private fun moveBand(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) pinching = false
        if (event.pointerCount > 1) pinching = true
        if (pinching || tilt == TiltWidth.OFF || phase != Phase.IDLE || ui.preview.height == 0) return
        tiltCentre = (event.y / ui.preview.height).coerceIn(0f, 1f)
        ui.tiltOverlay.mark(tiltCentre, tilt)
    }

    private var pinching = false

    private fun effect() = if (tilt == TiltWidth.OFF) null else TiltShift(tiltCentre, tilt.half)

    private val wantsVideo get() = mode == Mode.LAPSE || mode == Mode.LONG && output != Output.PHOTO

    private fun changeMode(value: Mode) {
        if (mode == value || phase != Phase.IDLE) return
        if (value == Mode.LONG && lens?.limits == null) return say("This lens gives apps no control of the shutter")
        mode = value
        ready = false
        camera.setMode(value, wantsVideo)
        render()
    }

    // Presets

    private fun settings() = Settings(
        mode, zoom, focus, stabilise, timers.getValue(mode), tilt, tiltCentre, timeNs, manualIso, blend, output, eachNs,
        everyNs, if (lapseEnds) lapseNs else null, distance,
    )

    private fun use(preset: Preset) {
        val wanted = preset.settings
        if (phase != Phase.IDLE) return
        if (wanted.mode == Mode.LONG && lens?.limits == null) return finish("This lens gives apps no control of the shutter")
        mode = wanted.mode
        focus = wanted.focus
        if (focus == Focus.MANUAL) distance = wanted.distance
        stabilise = wanted.stabilise
        timers[mode] = wanted.timerSeconds
        tilt = wanted.tilt
        if (tilt != TiltWidth.OFF) tiltCentre = wanted.tiltCentre
        if (wanted.zoom != null) zoom = lens?.zoom?.clamp(wanted.zoom) ?: zoom
        if (mode == Mode.LONG) {
            timeNs = wanted.timeNs
            manualIso = wanted.iso
            blend = wanted.blend
            output = wanted.output
            if (output != Output.PHOTO) eachNs = wanted.eachNs
        }
        if (mode == Mode.LAPSE) {
            everyNs = wanted.everyNs
            lapseEnds = wanted.lapseNs != null
            if (wanted.lapseNs != null) lapseNs = wanted.lapseNs
        }
        camera.setZoom(zoom)
        camera.setStabilise(stabilise)
        camera.setFocus(focus, distance)
        ready = false
        camera.setMode(mode, wantsVideo)
        finish("Loaded ${preset.name}")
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
                tooShort() -> finish(shortHint())
                else -> { phase = Phase.COUNTDOWN; countDown(timers.getValue(mode)); render() }
            }
        }
    }

    private fun countDown(left: Int) {
        if (left > 0) {
            say("$left")
            clock.postDelayed({ countDown(left - 1) }, 1000)
            return
        }
        phase = Phase.SAVING // Until the camera says the shutter is open.
        ui.status.visibility = View.GONE
        when (mode) {
            Mode.PHOTO -> camera.takePhoto(effect(), deviceRotation)
            Mode.LAPSE -> camera.startLapse(lapse(), effect(), deviceRotation)
            Mode.LONG -> {
                val plan = plan() ?: return finish("This lens gives apps no control of the shutter")
                say("Hold still")
                camera.startLong(plan, blend, clip(), effect(), deviceRotation)
            }
        }
        render()
    }

    private fun plan() = (activeLimits ?: lens?.limits)?.let {
        clip()?.exposure(manualIso, light?.needed, it, blend)
            ?: ExposurePlan.create(timeNs, manualIso, light?.needed, it, blend)
    }

    private fun clip() =
        if (output == Output.PHOTO) null else Clip(timeNs, minOf(eachNs, timeNs), output == Output.BUILD_UP)

    private fun lapse() = Lapse(everyNs, if (lapseEnds) lapseNs else null)

    private fun tooShort() = when (mode) {
        Mode.PHOTO -> false
        Mode.LONG -> (clip()?.videoFrames ?: Clip.MIN_FRAMES) < Clip.MIN_FRAMES
        Mode.LAPSE -> lapseEnds && lapseNs / everyNs < Clip.MIN_FRAMES
    }

    private fun shortHint() =
        if (mode == Mode.LAPSE) "Too short: raise For or lower Every" else "Too short: raise Time or lower Each frame"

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

    override fun onMeter(metered: Double, struggling: Boolean, limits: SensorLimits?) {
        if (phase == Phase.EXPOSING) return
        activeLimits = limits
        light = LightReading.of(metered, struggling, if (struggling) previewBrightness() else 255)
        renderPlan()
    }

    private val sample by lazy { Bitmap.createBitmap(24, 32, Bitmap.Config.ARGB_8888) }

    private fun previewBrightness(): Int {
        ui.preview.getBitmap(sample)
        val pixels = IntArray(sample.width * sample.height)
        sample.getPixels(pixels, 0, sample.width, 0, 0, sample.width, sample.height)
        return pixels.sumOf { ((it shr 16 and 0xFF) * 3 + (it shr 8 and 0xFF) * 6 + (it and 0xFF)) / 10 } / pixels.size
    }

    override fun onExposing(totalNs: Long?) {
        if (!resumed) return
        phase = Phase.EXPOSING
        frames = 0
        tick(totalNs, SystemClock.elapsedRealtime())
        render()
    }

    private var frames = 0

    private fun tick(totalNs: Long?, startedAt: Long) {
        if (phase != Phase.EXPOSING) return
        var passed = (SystemClock.elapsedRealtime() - startedAt) / 1000.0
        if (totalNs != null) passed = minOf(passed, totalNs / 1e9)
        val count = when {
            wantsVideo -> "  •  $frames video frames"
            frames > 0 -> "  •  $frames frames"
            else -> ""
        }
        val limit = if (totalNs == null) "" else " of " + ShutterTimes.label(totalNs)
        val soFar = if (passed < 60) String.format(Locale.US, "%.1f", passed) + (if (totalNs == null) "s" else "")
        else String.format(Locale.US, "%d:%02d:%02d", passed.toInt() / 3600, passed.toInt() / 60 % 60, passed.toInt() % 60)
        say(soFar + limit + count)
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
            val newShots = NewShots(applicationContext)
            val shots = library.shots()
            val picture = shots.firstOrNull()?.let(library::thumbnail)
            val anyNew = shots.any { newShots.contains(it.uri) }
            runOnUiThread {
                ui.gallery.setImageBitmap(picture)
                ui.galleryDot.showIf(anyNew)
            }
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
        if (current.limits == null && mode == Mode.LONG) mode = Mode.PHOTO
        zoom = current.zoom.clamp(zoom)
        opened = true
        ui.status.visibility = View.GONE
        camera.open(current, texture, mode, wantsVideo, zoom, stabilise, focus, distance)
        render()
    }

    private fun closeCamera() {
        if (!opened) return
        opened = false
        ready = false
        camera.close()
    }

    // Drawing

    private val storeSoon = Runnable { store() }

    private fun render() {
        // Leaving the app stores too, but an update or a crash gives no warning.
        ui.root.removeCallbacks(storeSoon)
        ui.root.postDelayed(storeSoon, 1000)
        val idle = phase == Phase.IDLE
        // Do not turn the screen mid-shot.
        requestedOrientation = if (idle) ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        else ActivityInfo.SCREEN_ORIENTATION_LOCKED
        val long = mode == Mode.LONG
        val current = lens
        ui.zoomValue.text = String.format(Locale.US, "%.2fx", zoom)
        ui.zoomBar.progress = current?.zoom?.stepFor(zoom) ?: 0
        ui.zoomBar.isEnabled = idle && !zoomLocked
        ui.zoomLock.setImageResource(if (zoomLocked) R.drawable.ic_lock else R.drawable.ic_lock_open)
        ui.zoomLock.contentDescription = getString(if (zoomLocked) R.string.unlock_zoom else R.string.lock_zoom)

        val now = settings()
        val inUse = presets.all.firstOrNull { it.settings.matches(now) }
        ui.presets.show("Presets", inUse?.name ?: "None", inUse != null)
        ui.timer.show("Timer", timers[mode]?.takeIf { it > 0 }?.let { "${it}s" } ?: "Off", timers[mode] != 0)
        ui.focus.show("Focus", focus.label, focus != Focus.AUTO)
        ui.stabiliser.show("Steady", if (stabilise) "On" else "Off", stabilise)
        ui.tilt.show("Tilt-shift", tilt.label, tilt != TiltWidth.OFF)
        ui.lens.show("Lens", current?.label ?: "None", false)
        ui.lens.isEnabled = idle && lenses.size > 1
        ui.tiltOverlay.mark(tiltCentre, tilt)

        // Only the settings that matter now: this mode's, and none while the camera is at work.
        val busy = phase == Phase.EXPOSING || phase == Phase.COUNTDOWN
        ui.options.showIf(!busy)
        ui.tabs.showIf(!busy)
        ui.lensRows.showIf(!busy)
        val byHand = focus == Focus.MANUAL && (current == null || current.nearest > 0f)
        ui.focusRow.showIf(byHand)
        ui.focusBar.isEnabled = idle
        ui.focusBar.progress = FocusScale(current?.nearest ?: 0f).stepFor(distance)
        ui.focusValue.text = FocusScale.label(distance)
        ui.panel.showIf(!busy && mode != Mode.PHOTO)
        ui.longPanel.showIf(long)
        ui.lapsePanel.showIf(mode == Mode.LAPSE)
        ui.eachRow.showIf(output != Output.PHOTO)
        ui.forRow.showIf(lapseEnds)
        ui.gallery.isEnabled = idle

        if (currentFocus !is EditText) {
            ui.minutes.setText(ShutterTimes.minutesPart(timeNs))
            ui.seconds.setText(ShutterTimes.secondsPart(timeNs))
            ui.everySeconds.setText(BigDecimal.valueOf(everyNs, 9).stripTrailingZeros().toPlainString())
            ui.forMinutes.setText(ShutterTimes.minutesPart(lapseNs))
            ui.forSeconds.setText(ShutterTimes.secondsPart(lapseNs))
        }
        val stops = isoStops
        ui.isoBar.max = stops.lastIndex
        ui.isoBar.progress = manualIso?.let { iso -> stops.indices.minBy { abs((stops[it] ?: 0) - iso) } } ?: 0
        val fixed = listOf(
            ui.presets, ui.timer, ui.focus, ui.tilt, ui.isoBar, ui.eachBar, ui.run, ui.blend, ui.output,
            ui.minutes, ui.seconds, ui.everySeconds, ui.forMinutes, ui.forSeconds,
        ) + tabs.map { it.first }
        for (control in fixed) control.isEnabled = idle
        ui.stabiliser.isEnabled = idle && current?.hasStabiliser == true
        ui.isoValue.text = manualIso?.toString() ?: "Auto"
        ui.eachBar.progress = ShutterTimes.perVideoFrame.indices.minBy { abs(ShutterTimes.perVideoFrame[it] - eachNs) }
        ui.eachValue.text = ShutterTimes.label(eachNs)
        ui.blend.setText(when (blend) {
            Blend.SMOOTH -> R.string.smooth
            Blend.TRAILS -> R.string.trails
            Blend.ADD -> R.string.add_light
        })
        ui.output.setText(when (output) {
            Output.PHOTO -> R.string.photo
            Output.BLUR_VIDEO -> R.string.blur_video
            Output.BUILD_UP -> R.string.build_up
        })
        ui.run.setText(if (lapseEnds) R.string.set_time else R.string.until_stopped)
        for ((tab, value) in tabs) tab.isSelected = mode == value

        ui.shutter.isActivated = busy
        ui.shutter.isEnabled = when (phase) {
            Phase.IDLE -> ready
            Phase.SAVING -> false
            else -> true
        }
        renderPlan()
    }

    /** One line on what the shutter will do with these settings. */
    private fun renderPlan() {
        if (mode == Mode.PHOTO) return
        if (tooShort()) return explain(shortHint(), true)
        if (mode == Mode.LAPSE) {
            val lapse = lapse()
            val length = if (lapseEnds) videoLength(lapse.clip)
            else String.format(Locale.US, "10 min to %.0fs video", 600 / lapse.speed)
            return explain(String.format(Locale.US, "Plays %.0fx faster. %s", lapse.speed, length), false)
        }
        val plan = plan() ?: return explain("", false)
        val clip = clip()
        val what = when {
            clip != null -> videoLength(clip)
            plan.stacked -> "${plan.frames} frames of ${ShutterTimes.label(plan.frameNs)}"
            else -> "One ${ShutterTimes.label(plan.frameNs)} frame"
        }
        val ev = plan.evOffset ?: 0.0
        val sure = light?.sure != false
        val verdict = when {
            !sure -> if (manualIso == null) "a guess: too dark to measure" else "too dark to measure"
            ev > 0.5 -> String.format(Locale.US, "%.1f stops too bright", ev)
            ev < -0.5 -> String.format(Locale.US, "%.1f stops too dark", -ev)
            else -> "light is good"
        }
        explain("$what, ISO ${plan.iso}, $verdict", sure && abs(ev) > 0.5)
    }

    private fun videoLength(clip: Clip) =
        BigDecimal.valueOf(clip.lengthNs, 9).setScale(1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + "s video"

    private fun explain(text: String, warn: Boolean) {
        ui.planText.text = text
        ui.planText.setTextColor(getColor(if (warn) R.color.warning else android.R.color.white))
    }

    private fun View.showIf(show: Boolean) {
        visibility = if (show) View.VISIBLE else View.GONE
    }

    /** The name in white, and the value under it, lit if it is not the usual one. */
    private fun Button.show(name: String, value: String, lit: Boolean) {
        val room = (width - paddingLeft - paddingRight).toFloat()
        val short = if (room > 0) TextUtils.ellipsize(value, paint, room, TextUtils.TruncateAt.END) else value
        val words = SpannableString("$name\n$short")
        val colour = getColor(if (lit) R.color.accent else R.color.quiet)
        words.setSpan(ForegroundColorSpan(colour), name.length + 1, words.length, 0)
        text = words
    }

    private companion object {
        const val LONGEST_LAPSE = 24 * 3600 * 1_000_000_000L
    }
}
