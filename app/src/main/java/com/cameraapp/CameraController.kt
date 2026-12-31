package com.cameraapp

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics as Info
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ExifInterface
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

enum class Mode { PHOTO, LONG, LAPSE }

enum class Focus(val label: String) { AUTO("Auto"), MANUAL("Manual"), FAR("Far") }

class Lens(
    val id: String,
    val label: String,
    val facingFront: Boolean,
    val zoom: ZoomScale,
    val hasStabiliser: Boolean,
    /** The closest it can focus, in parts of a metre; 0 if the focus is fixed. */
    val nearest: Float,
    val limits: SensorLimits?,
)

/**
 * Drives one camera through Camera2.
 *
 * The zoom ratio is written into every request, and every feature that moves the crop by itself
 * (video stabilisation, auto framing) is off, so the picture stays where the user put it.
 *
 * Threads: [camera] owns the device and session; [stack] owns the image readers and merging.
 * Events arrive on the main thread.
 */
class CameraController(private val context: Context, private val events: Events) {

    interface Events {
        fun onPreview()
        /** A light reading, with the limits of the lens in use: a zoom camera may switch lenses. */
        fun onMeter(metered: Double, struggling: Boolean, limits: SensorLimits?)
        /** The shutter opened, for [totalNs], or until stopped if that is null. */
        fun onExposing(totalNs: Long?)
        fun onFrames(count: Int)
        fun onProcessing()

        /** A capture ended. [message] says what happened. */
        fun onDone(message: String)
        fun onCameraError(message: String)
    }

    private class LongJob(
        val plan: ExposurePlan, val blend: Blend, val clip: Clip?, val lapse: Lapse?, val tilt: TiltShift?,
        val rotation: Int, val size: Size, store: PhotoStore,
    ) {
        val stacker = FrameStacker(size.width, size.height, blend)
        val clock = clip?.let(::ClipClock)
        val video = clip?.let { VideoWriter(store, size.width, size.height, rotation) }
        val totalNs = if (lapse != null) lapse.totalNs else clip?.totalNs ?: plan.totalNs

        /** One exposure needs one request; anything else keeps the camera running. */
        val repeats = plan.stacked || clip != null
        var firstTimestamp = -1L
        var lastTimestamp = -1L

        /** What the camera says it did, which can differ from what we asked for. */
        var actualFrameNs: Long? = null
        var actualIso: Int? = null
        @Volatile var ended = false
        var videoError: String? = null
    }

    private val manager = context.getSystemService(CameraManager::class.java)
    private val store = PhotoStore(context)
    private val main = Handler(Looper.getMainLooper())
    private val camera = Handler(HandlerThread("camera").apply { start() }.looper)
    private val stack = Handler(HandlerThread("stack").apply { start() }.looper)

    // Owned by the camera thread.
    private var generation = 0
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var reader: ImageReader? = null
    private var info: Info? = null
    private var mode = Mode.PHOTO
    private var video = false
    private var zoom = 1f
    private var stabilise = false
    private var focus = Focus.AUTO
    private var manualDistance = 0f
    private var lastMeterEvent = 0L
    private var exposing = false

    /** The effect for the photo under way; set before the shot, read when it arrives. */
    @Volatile private var photoTilt: TiltShift? = null
    private var lensLimits: Pair<String, SensorLimits?>? = null

    // Owned by the stack thread.
    private var job: LongJob? = null

    /** The buffer size the preview runs at. TextureView overwrites it whenever its own size changes. */
    @Volatile var previewSize: Size? = null
        private set

    /** Where the lens is focused now, in parts of a metre. */
    @Volatile var lastDistance: Float? = null
        private set

    fun lenses(): List<Lens> {
        val counts = mutableMapOf<String, Int>()
        return manager.cameraIdList.mapNotNull { id ->
            val c = manager.getCameraCharacteristics(id)
            val abilities = c.get(Info.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
            if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE !in abilities) return@mapNotNull null
            val front = c.get(Info.LENS_FACING) == CameraMetadata.LENS_FACING_FRONT
            val range = c.get(Info.CONTROL_ZOOM_RATIO_RANGE)
            val side = if (front) "Front" else "Back"
            val number = counts.merge(side, 1, Int::plus)!!
            Lens(
                id = id,
                label = if (number == 1) side else "$side $number",
                facingFront = front,
                zoom = ZoomScale(range?.lower ?: 1f, range?.upper ?: 1f),
                hasStabiliser = CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON in
                    (c.get(Info.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: intArrayOf()),
                nearest = c.get(Info.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f,
                limits = limits(c, abilities),
            )
        }.sortedBy { it.facingFront }
    }

    /** What the sensor allows, or null if the phone gives apps no manual control. */
    private fun limits(c: Info, abilities: IntArray): SensorLimits? {
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR !in abilities) return null
        val time = c.get(Info.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: return null
        val iso = c.get(Info.SENSOR_INFO_SENSITIVITY_RANGE) ?: return null
        val map = c.get(Info.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val frame = map.getOutputMinFrameDuration(ImageFormat.YUV_420_888, stackSize(c))
        return SensorLimits(time.lower, time.upper, iso.lower, iso.upper, max(frame, 1_000_000L))
    }

    /** The limits of the lens behind [result]; on a zoom camera they differ from lens to lens. */
    private fun activeLimits(result: CaptureResult): SensorLimits? {
        val c = info ?: return null
        val physical = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID) ?: ""
        lensLimits?.let { (id, limits) -> if (id == physical) return limits }
        val whole = limits(c, c.get(Info.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf())
        val part = if (physical.isEmpty()) null else runCatching { manager.getCameraCharacteristics(physical) }.getOrNull()
        val time = part?.get(Info.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val iso = part?.get(Info.SENSOR_INFO_SENSITIVITY_RANGE)
        val limits = whole?.within(time?.lower, time?.upper, iso?.lower, iso?.upper)
        Log.i(TAG, "Lens '$physical': $limits")
        lensLimits = physical to limits
        return limits
    }

    fun open(
        lens: Lens, texture: SurfaceTexture, mode: Mode, video: Boolean, zoom: Float, stabilise: Boolean,
        focus: Focus, distance: Float,
    ) = camera.post {
            closeOnCameraThread()
            this.mode = mode
            this.video = video
            this.zoom = zoom
            this.stabilise = stabilise
            this.focus = focus
            manualDistance = distance
            lastDistance = null
            val opening = generation
            guard {
                val c = manager.getCameraCharacteristics(lens.id)
                info = c
                val sizes = c.get(Info.SCALER_STREAM_CONFIGURATION_MAP)!!.getOutputSizes(SurfaceTexture::class.java)
                val size = largest(sizes) { it.width <= 1920 && it.height <= 1440 }
                previewSize = size
                texture.setDefaultBufferSize(size.width, size.height)
                previewSurface = Surface(texture)
                openDevice(lens.id, opening)
            }
        }

    @SuppressLint("MissingPermission") // MainActivity asks before it opens the camera.
    private fun openDevice(id: String, opening: Int) {
        manager.openCamera(id, camera::post, object : CameraDevice.StateCallback() {
            override fun onOpened(opened: CameraDevice) {
                if (opening != generation) return opened.close()
                device = opened
                guard { startSession() }
            }

            override fun onDisconnected(lost: CameraDevice) {
                lost.close()
                if (opening == generation) fail("Another app took the camera")
            }

            override fun onError(broken: CameraDevice, error: Int) {
                broken.close()
                if (opening == generation) fail("Camera error $error")
            }
        })
    }

    /** [video] picks a smaller frame, which an encoder can take. */
    fun setMode(value: Mode, video: Boolean) = camera.post {
        if (exposing) return@post
        mode = value
        this.video = video
        if (device != null) guard { startSession() }
    }

    fun setZoom(value: Float) = camera.post { zoom = value; refresh() }
    fun setStabilise(value: Boolean) = camera.post { stabilise = value; refresh() }
    /** [distance] counts only for manual focus. */
    fun setFocus(value: Focus, distance: Float) = camera.post {
        focus = value
        manualDistance = distance
        refresh()
    }

    private fun refresh() {
        if (session != null && !exposing) guard { startPreview() }
    }

    private fun startSession(fallback: Boolean = false) {
        val smallStack = fallback || video
        val opened = device ?: return
        val c = info ?: return
        val preview = previewSurface ?: return
        session?.close()
        session = null
        retireReader()
        val map = c.get(Info.SCALER_STREAM_CONFIGURATION_MAP)!!
        val newReader = if (mode == Mode.PHOTO) {
            val size = largest(map.getOutputSizes(ImageFormat.JPEG)) { true }
            ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2)
                .apply { setOnImageAvailableListener(::onJpeg, stack) }
        } else {
            val size = if (smallStack) {
                largest(map.getOutputSizes(ImageFormat.YUV_420_888)) { it.width <= 1920 && it.height <= 1440 }
            } else {
                stackSize(c)
            }
            ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 4)
                .apply { setOnImageAvailableListener(::onYuv, stack) }
        }
        reader = newReader
        val configuration = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            listOf(OutputConfiguration(preview), OutputConfiguration(newReader.surface)),
            camera::post,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(ready: CameraCaptureSession) {
                    if (device !== opened || reader !== newReader) return ready.close()
                    session = ready
                    guard { startPreview() }
                    main.post { events.onPreview() }
                }

                override fun onConfigureFailed(failed: CameraCaptureSession) {
                    if (device !== opened || reader !== newReader) return
                    // Some phones cannot run the preview beside full-size raw frames.
                    if (mode != Mode.PHOTO && !smallStack) guard { startSession(fallback = true) }
                    else fail("This phone refused the camera set-up")
                }
            },
        )
        configuration.sessionParameters = previewRequest(opened).build()
        opened.createCaptureSession(configuration)
    }

    private fun previewRequest(opened: CameraDevice) =
        opened.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(previewSurface!!)
            holdFrame()
        }

    /** The settings every request shares, so preview and photo show the same crop. */
    private fun CaptureRequest.Builder.holdFrame() {
        val c = info!!
        set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
        set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
        set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        if (Build.VERSION.SDK_INT >= 34 && c.get(Info.CONTROL_AUTOFRAMING_AVAILABLE) == true) {
            set(CaptureRequest.CONTROL_AUTOFRAMING, CameraMetadata.CONTROL_AUTOFRAMING_OFF)
        }
        val optical = c.get(Info.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: intArrayOf()
        val wanted = if (stabilise) CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
        else CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF
        if (wanted in optical) set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, wanted)
        when (focus) {
            Focus.AUTO -> focusAuto()
            Focus.MANUAL -> focusAt(manualDistance)
            Focus.FAR -> focusAt(0f)
        }
    }

    private fun afModes() = info!!.get(Info.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()

    private fun CaptureRequest.Builder.focusAuto() {
        val continuous = CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
        if (continuous in afModes()) set(CaptureRequest.CONTROL_AF_MODE, continuous)
    }

    private fun CaptureRequest.Builder.focusAt(distance: Float) {
        val moves = (info!!.get(Info.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f) > 0f
        if (!moves || CameraMetadata.CONTROL_AF_MODE_OFF !in afModes()) return
        set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
        set(CaptureRequest.LENS_FOCUS_DISTANCE, distance)
    }

    private fun startPreview() {
        val opened = device ?: return
        session?.setRepeatingRequest(previewRequest(opened).build(), meter, camera)
    }

    private val meter = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
            result.get(CaptureResult.LENS_FOCUS_DISTANCE)?.let { lastDistance = it }
            val now = System.nanoTime()
            if (now - lastMeterEvent < 250_000_000L) return
            val time = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: return
            val boost = (result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100) / 100.0
            lastMeterEvent = now
            val limits = activeLimits(result)
            val struggling = result.get(CaptureResult.CONTROL_AE_STATE) == CameraMetadata.CONTROL_AE_STATE_FLASH_REQUIRED
            main.post { events.onMeter(time.toDouble() * iso * boost, struggling, limits) }
        }
    }

    // Photo

    fun takePhoto(tilt: TiltShift?, deviceRotation: Int) = camera.post {
        val opened = device
        val live = session
        if (opened == null || live == null || mode != Mode.PHOTO) return@post done("The camera is not ready")
        photoTilt = tilt
        guard {
            val request = opened.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader!!.surface)
                holdFrame()
                set(CaptureRequest.JPEG_ORIENTATION, rotation(deviceRotation))
                set(CaptureRequest.JPEG_QUALITY, 97.toByte())
            }
            live.capture(request.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, failure: CaptureFailure) =
                    done("The camera dropped that photo")
            }, camera)
        }
    }

    private fun onJpeg(source: ImageReader) {
        val bytes = source.acquireNextImage()?.use { image ->
            val data = image.planes[0].buffer
            ByteArray(data.remaining()).also { data.get(it) }
        } ?: return
        val tilt = photoTilt
        save("Saved") { if (tilt == null) bytes to emptyMap() else JpegEditor.tilt(bytes, tilt) }
    }

    // Long exposure

    fun startLong(plan: ExposurePlan, blend: Blend, clip: Clip?, tilt: TiltShift?, deviceRotation: Int) =
        start(Mode.LONG, plan, blend, clip, null, tilt, deviceRotation)

    /** Takes a normal, metered shot at each interval and makes a video of them. */
    fun startLapse(lapse: Lapse, tilt: TiltShift?, deviceRotation: Int) {
        // The camera picks each exposure; the plan only carries the spacing.
        val plan = ExposurePlan(lapse.everyNs, 0, 0, 1, null, lapse.everyNs)
        start(Mode.LAPSE, plan, Blend.SMOOTH, lapse.clip, lapse, tilt, deviceRotation)
    }

    private fun start(
        wanted: Mode, plan: ExposurePlan, blend: Blend, clip: Clip?, lapse: Lapse?, tilt: TiltShift?, deviceRotation: Int,
    ) = camera.post {
        val opened = device
        val live = session
        val target = reader
        if (opened == null || live == null || target == null || mode != wanted || exposing) {
            return@post done("The camera is not ready")
        }
        exposing = true
        val turn = rotation(deviceRotation)
        stack.post {
            val started = try {
                LongJob(plan, blend, clip, lapse, tilt, turn, Size(target.width, target.height), store)
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "No room to merge frames", e)
                camera.post { exposing = false }
                return@post done("Not enough memory for this shot")
            } catch (e: Exception) {
                Log.e(TAG, "Cannot start the video", e)
                camera.post { exposing = false }
                return@post done("Could not start the video: ${e.message}")
            }
            job = started
            camera.post {
                if (session !== live) return@post // Closed meanwhile; close() ends the job.
                guard {
                    if (lapse == null) expose(opened, live, target, started)
                    else beginLapse(opened, live, target, started, lapse)
                }
            }
        }
    }

    private fun beginLapse(
        opened: CameraDevice, live: CameraCaptureSession, target: ImageReader, started: LongJob, lapse: Lapse,
    ) {
        fun request(shoot: Boolean) = previewRequest(opened).apply {
            if (shoot) addTarget(target.surface)
            // Brightness may follow the day, but focus and colour would flicker.
            if (focus == Focus.AUTO) lastDistance?.let { focusAt(it) }
            set(CaptureRequest.CONTROL_AWB_LOCK, true)
            set(CaptureRequest.CONTROL_ENABLE_ZSL, false)
        }.build()
        Log.i(TAG, "Time-lapse: $lapse ${started.size}")
        live.setRepeatingRequest(request(false), null, camera)
        val shot = request(true)
        val startedAt = SystemClock.uptimeMillis()
        val everyMs = lapse.everyNs / 1_000_000
        fun shoot() {
            if (started.ended || session !== live) return
            guard { live.capture(shot, null, camera) }
            // Count from the start, so the spacing does not drift.
            val next = (SystemClock.uptimeMillis() - startedAt) / everyMs + 1
            camera.postAtTime(::shoot, startedAt + next * everyMs)
        }
        shoot()
        main.post { events.onExposing(lapse.totalNs) }
    }

    private fun expose(opened: CameraDevice, live: CameraCaptureSession, target: ImageReader, started: LongJob) {
        val plan = started.plan
        // Not the still template: it may hand back a frame taken before the shutter opened.
        val request = opened.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(target.surface)
            if (started.repeats) addTarget(previewSurface!!)
            holdFrame()
            // Focus and colour must not shift while the shutter is open.
            if (focus == Focus.AUTO) lastDistance?.let { focusAt(it) }
            set(CaptureRequest.CONTROL_AWB_LOCK, true)
            set(CaptureRequest.CONTROL_ENABLE_ZSL, false)
            set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            set(CaptureRequest.SENSOR_EXPOSURE_TIME, plan.frameNs)
            set(CaptureRequest.SENSOR_SENSITIVITY, plan.iso)
            set(CaptureRequest.SENSOR_FRAME_DURATION, plan.intervalNs)
            if (info!!.get(Info.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE) != null) {
                set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, 100)
            }
        }.build()
        Log.i(TAG, "Exposing: $plan ${started.clip} ${started.size}")
        val callback = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                val time = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: plan.frameNs
                val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: plan.iso
                stack.post {
                    if (started.actualFrameNs == null) Log.i(TAG, "Camera used $time ns, ISO $iso")
                    started.actualFrameNs = time
                    started.actualIso = iso
                    endIfCovered(started)
                }
            }

            override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, failure: CaptureFailure) {
                if (!started.repeats) stack.post { endJob(started, "The camera dropped that shot") }
            }
        }
        live.stopRepeating()
        if (started.repeats) live.setRepeatingRequest(request, callback, camera)
        else live.capture(request, callback, camera)
        main.post { events.onExposing(started.totalNs) }
    }

    /** Ends the shot early and keeps the frames gathered so far. */
    fun stopLong() = stack.post { job?.let { endJob(it, "Stopped before the first frame was done") } }

    private fun onYuv(source: ImageReader) {
        source.acquireNextImage()?.use { image ->
            val current = job ?: return
            if (current.ended) return
            if (current.firstTimestamp < 0) current.firstTimestamp = image.timestamp
            current.lastTimestamp = image.timestamp
            try {
                current.stacker.add(image.plane(0), image.plane(1), image.plane(2))
            } catch (e: Exception) {
                Log.e(TAG, "Merge failed", e)
                return endJob(current, "Could not merge the frames")
            }
            if (current.video != null) return addToVideo(current, current.video)
            val count = current.stacker.frames
            main.post { events.onFrames(count) }
            if (count >= ExposurePlan.MAX_FRAMES) endJob(current, "") else endIfCovered(current)
        }
    }

    private fun addToVideo(current: LongJob, video: VideoWriter) {
        val clock = current.clock ?: return
        val span = max(current.actualFrameNs ?: current.plan.frameNs, current.plan.intervalNs)
        if (clock.onFrame(current.lastTimestamp - current.firstTimestamp, span)) {
            try {
                val picture = current.stacker.toNv21()
                current.tilt?.apply(picture, current.size.width, current.size.height, current.rotation)
                video.add(picture)
            } catch (e: Exception) {
                Log.e(TAG, "Encoding failed", e)
                current.videoError = "Could not write the video: ${e.message}"
                return endJob(current, "")
            }
            if (current.clip?.buildUp == false) current.stacker.reset()
            main.post { events.onFrames(video.frames) }
        }
        if (clock.ended || current.stacker.frames >= ExposurePlan.MAX_FRAMES) endJob(current, "")
    }

    private fun finishVideo(ending: LongJob, video: VideoWriter) {
        ending.stacker.close()
        val problem = ending.videoError ?: if (video.frames < 2) "Stopped too soon to make a video" else null
        if (problem != null) {
            video.cancel()
            return done(problem)
        }
        main.post { events.onProcessing() }
        try {
            video.finish()
        } catch (e: Exception) {
            Log.e(TAG, "Encoding failed", e)
            video.cancel()
            return done("Could not finish the video: ${e.message}")
        }
        val took = ShutterTimes.label(ending.lastTimestamp - ending.firstTimestamp + ending.plan.intervalNs)
        done(String.format(Locale.US, "Saved: a %.1fs video of %s, %d frames",
            video.frames / Clip.FPS.toDouble(), took, video.frames))
    }

    /** The image and the camera's report on it come in either order, so both call this. */
    private fun endIfCovered(current: LongJob) {
        val actual = current.actualFrameNs ?: return
        if (current.ended || current.clip != null || current.stacker.frames == 0) return
        if (current.plan.isCovered(current.lastTimestamp - current.firstTimestamp, actual)) endJob(current, "")
    }

    private fun Image.plane(i: Int) = planes[i].let { Plane(it.buffer, it.rowStride, it.pixelStride) }

    private fun endJob(ending: LongJob, emptyMessage: String) {
        if (ending.ended) return
        ending.ended = true
        job = null
        camera.post {
            exposing = false
            if (session != null) guard {
                session?.stopRepeating()
                session?.abortCaptures()
                startPreview()
            }
        }
        if (ending.video != null) return finishVideo(ending, ending.video)
        val stacker = ending.stacker
        if (stacker.frames == 0) {
            stacker.close()
            return done(emptyMessage)
        }
        main.post { events.onProcessing() }
        val plan = ending.plan
        val frames = stacker.frames
        val tookNs = ending.lastTimestamp - ending.firstTimestamp + (ending.actualFrameNs ?: plan.frameNs)
        val seconds = tookNs / 1e9
        val iso = ending.actualIso ?: plan.iso
        val size = ending.size
        val note = if (frames == 1) "1 frame" else "$frames frames, ${ending.blend.label.lowercase()}"
        val short = if (!plan.stacked && tookNs < plan.totalNs * 0.9) " (the camera cut it short)" else ""
        save("Saved: ${ShutterTimes.label(tookNs)}, ISO $iso, $note$short") {
            val nv21 = stacker.toNv21()
            stacker.close()
            ending.tilt?.apply(nv21, size.width, size.height, ending.rotation)
            JpegEditor.encode(nv21, size.width, size.height) to mapOf(
                ExifInterface.TAG_ORIENTATION to exifOrientation(ending.rotation).toString(),
                ExifInterface.TAG_EXPOSURE_TIME to seconds.toString(),
                ExifInterface.TAG_ISO_SPEED_RATINGS to iso.toString(),
                ExifInterface.TAG_MAKE to Build.MANUFACTURER,
                ExifInterface.TAG_MODEL to Build.MODEL,
            )
        }
    }

    // Shared

    private fun save(message: String, make: () -> Pair<ByteArray, Map<String, String>>) {
        try {
            val (jpeg, exif) = make()
            store.save(jpeg, exif)
            done(message)
        } catch (e: Exception) {
            Log.e(TAG, "Save failed", e)
            done("Could not save: ${e.message}")
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "Save failed", e)
            done("Not enough memory to save this shot")
        }
    }

    private fun rotation(deviceRotation: Int): Int {
        val sensor = info!!.get(Info.SENSOR_ORIENTATION) ?: 90
        val front = info!!.get(Info.LENS_FACING) == CameraMetadata.LENS_FACING_FRONT
        return (sensor + (if (front) -deviceRotation else deviceRotation) + 360) % 360
    }

    private fun exifOrientation(degrees: Int) = when (degrees) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    fun close() = camera.post { closeOnCameraThread() }

    private fun closeOnCameraThread() {
        generation++
        session = null
        device?.close()
        device = null
        exposing = false
        stack.post { job?.let { endJob(it, "Stopped: the app left the screen") } }
        retireReader()
        previewSurface?.release()
        previewSurface = null
        lastDistance = null
        lensLimits = null
    }

    /** Closes the reader on its own thread: closing it mid-merge would free memory in use. */
    private fun retireReader() {
        val old = reader ?: return
        reader = null
        stack.post { old.close() }
    }

    private fun done(message: String) {
        main.post { events.onDone(message) }
    }

    private fun fail(message: String) {
        closeOnCameraThread()
        main.post { events.onCameraError(message) }
    }

    /** Camera calls throw if the device vanishes; report that instead of crashing. */
    private inline fun guard(work: () -> Unit) {
        try {
            work()
        } catch (e: CameraAccessException) {
            Log.e(TAG, "Camera call failed", e)
            fail("Camera error: ${e.message}")
        } catch (e: IllegalStateException) {
            Log.e(TAG, "Camera call failed", e)
            fail("The camera closed")
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Camera call failed", e)
            fail("The camera refused a setting")
        }
    }

    private companion object {
        const val TAG = "CameraApp"

        fun stackSize(c: Info): Size =
            largest(c.get(Info.SCALER_STREAM_CONFIGURATION_MAP)!!.getOutputSizes(ImageFormat.YUV_420_888)) {
                it.width.toLong() * it.height <= 16_500_000 // Room for the sums in memory.
            }

        /** The largest 4:3 size that passes [fits]; any shape if none is 4:3. */
        fun largest(sizes: Array<Size>, fits: (Size) -> Boolean): Size {
            val usable = sizes.filter(fits).ifEmpty { sizes.toList() }
            val shaped = usable.filter { abs(it.width * 3 - it.height * 4) <= it.height / 10 }
            return shaped.ifEmpty { usable }.maxBy { it.width.toLong() * it.height }
        }
    }
}
