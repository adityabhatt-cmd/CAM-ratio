package app.camratio.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Rational
import android.util.Size
import android.view.Surface
import app.camratio.core.Exposure
import app.camratio.core.Frame
import app.camratio.core.Lens
import app.camratio.core.Lenses
import app.camratio.core.MeterMode
import app.camratio.core.Metering
import app.camratio.core.Pt
import app.camratio.core.SoftAe
import app.camratio.core.WbPreset
import app.camratio.core.WhiteBalance
import kotlin.math.abs
import kotlin.math.roundToInt

enum class PhotoFormat(val label: String, val jpeg: Boolean, val raw: Boolean) {
    JPEG("JPEG", true, false), RAW("RAW", false, true), BOTH("RAW+J", true, true)
}

/** The controls the person set. Null means auto. */
data class ManualSettings(
    val iso: Int? = null,
    val shutterNs: Long? = null,
    val evThirds: Int = 0,
    val wb: WbPreset = WbPreset.AUTO,
    val kelvin: Int? = null,
    val focusDiopters: Float? = null,
    val meter: MeterMode = MeterMode.MATRIX,
    val zoom: Float = 1f,
    val aeLock: Boolean = false,
    val afLock: Boolean = false,
    /** 0..1 on the upright preview. */
    val afPoint: Pt? = null,
    val aePoint: Pt? = null,
    val smooth60: Boolean = true,
)

enum class FocusState { IDLE, SEARCHING, LOCKED, FAILED }

/** Values the camera reports back while running. */
data class LiveInfo(
    val iso: Int = 0,
    val shutterNs: Long = 0,
    val focusDiopters: Float = 0f,
    val focus: FocusState = FocusState.IDLE,
    val fps: Float = 0f,
    val activePhysicalId: String? = null,
    val kelvin: Int? = null,
)

class Shot(val jpeg: Image?, val raw: Image?, val result: CaptureResult, val chars: CameraCharacteristics)

/**
 * Owns the camera. All camera work happens on one background thread, so nothing here needs locks.
 */
class CameraEngine(context: Context, private val listener: Listener) {
    interface Listener {
        fun onReady(lenses: List<Lens>, main: CameraCaps)
        fun onLens(lens: Lens, caps: CameraCaps)
        fun onLive(info: LiveInfo)
        /** Size of the preview buffer, and the extra brightness the preview needs. */
        fun onPreviewSize(size: Size)
        fun onPreviewGain(gain: Float)
        fun onError(message: String)
    }

    private val manager = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)

    private var found: CameraScan.Found? = null
    private var lenses: List<Lens> = emptyList()
    private var lens: Lens? = null
    private var caps: CameraCaps? = null
    private var surface: Surface? = null
    private var started = false

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var opening = false
    /** Raised on every close, so late callbacks from an old camera are ignored. */
    private var generation = 0
    private var retries = 0
    private var openPhysicalId: String? = null
    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private val brokenPhysical = HashSet<String>()
    private val brokenCameras = HashSet<String>()

    private var settings = ManualSettings()
    private var softAe: SoftAe? = null
    /** Stops above mid grey that the phone's own auto exposure aims for. */
    private var phoneTaste: Float? = null
    private var applyQueued = false
    private var lastIso = 0
    private var lastNs = 0L
    private var lastTransform: ColorSpaceTransform? = null
    private var lastAfState = 0
    private var lastReport = 0L
    private var frames = 0
    private var tapFocusing = false

    private var pending: Pending? = null

    private class Pending(
        val wantJpeg: Boolean, val wantRaw: Boolean, val physicalId: String?,
        val chars: CameraCharacteristics, val done: (Shot?) -> Unit,
    ) {
        var jpeg: Image? = null
        var raw: Image? = null
        var result: CaptureResult? = null
        val complete get() = result != null && (!wantJpeg || jpeg != null) && (!wantRaw || raw != null)
    }

    // region public API: every call just posts to the camera thread

    fun start() = post {
        started = true
        retries = 0
        if (found == null) scan()
        openIfReady()
    }

    fun stop() = post {
        started = false
        closeCamera()
    }

    fun release() = post {
        started = false
        closeCamera()
        thread.quitSafely()
    }

    fun setSurface(s: Surface?) = post {
        if (surface !== s) {
            surface = s
            closeCamera()
            openIfReady()
        }
    }

    fun update(new: ManualSettings) = post {
        val old = settings
        settings = new
        val target = Lenses.pick(lenses.ifEmpty { return@post }, new.zoom)
        if (target != lens) switchTo(target)
        if (old.afPoint != new.afPoint || old.focusDiopters != new.focusDiopters) {
            if (new.afPoint != null && new.focusDiopters == null) startTapFocus() else tapFocusing = false
        }
        if (old.afLock != new.afLock && new.afPoint == null && new.focusDiopters == null) {
            trigger(if (new.afLock) CameraMetadata.CONTROL_AF_TRIGGER_START else CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
        }
        queueApply()
    }

    /** Brightness of the preview, measured by the renderer a few times a second. */
    fun onLevel(level: Float) = post {
        val ae = softAe ?: return@post
        if (settings.aeLock || pending != null || session == null) return@post
        if (!usesSoftAe()) {
            // Learn how bright the phone itself likes this scene, so taking over causes no jump.
            if (settings.iso == null) {
                val now = (Metering.offset(level) - settings.evThirds / 3f).coerceIn(-2.5f, 2.5f)
                phoneTaste = phoneTaste?.let { it + (now - it) * .2f } ?: now
            }
            return@post
        }
        ae.step(level, settings.evThirds / 3f + (phoneTaste ?: 0f))
        queueApply()
    }

    /** [turn] is how far the phone is turned clockwise from upright: 0, 90, 180 or 270. */
    fun takePhoto(format: PhotoFormat, turn: Int, done: (Shot?) -> Unit) = post {
        val s = session
        val d = device
        val c = caps
        if (s == null || d == null || c == null || pending != null) return@post done(null)
        waitForFocus { shoot(s, d, c, format, turn, done) }
    }

    // endregion

    private fun post(block: () -> Unit) {
        handler.post {
            try {
                block()
            } catch (e: Exception) {
                // The camera can vanish at any moment (another app takes it, phone overheats).
                Log.w(TAG, "camera call failed", e)
            }
        }
    }

    private fun scan() {
        val f = CameraScan.run(manager) ?: return listener.onError("No rear camera found on this phone.")
        found = f
        lenses = Lenses.build(f.sources, f.main.source())
        lens = Lenses.pick(lenses, settings.zoom)
        listener.onReady(lenses, f.main)
    }

    private fun switchTo(target: Lens) {
        val old = lens
        lens = target
        val sameStream = old != null && old.source.cameraId == target.source.cameraId &&
            physicalFor(target) == openPhysicalId && device != null
        if (sameStream) return listener.onLens(target, caps ?: return)
        closeCamera()
        openIfReady()
    }

    private fun physicalFor(l: Lens) = l.source.physicalId?.takeIf { it !in brokenPhysical }

    @SuppressLint("MissingPermission")
    private fun openIfReady() {
        val f = found ?: return
        val l = lens ?: return
        if (!started || surface == null || device != null || opening) return
        val id = l.source.cameraId
        caps = f.all[physicalFor(l) ?: id] ?: f.main
        opening = true
        val gen = generation
        try {
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (gen != generation) return camera.close()
                    opening = false
                    device = camera
                    post { createSession(camera, withRaw = true) }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    if (gen == generation) closeCamera()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (gen == generation) {
                        closeCamera()
                        openFailed(l, "The camera stopped (error $error).")
                    }
                }
            }, handler)
        } catch (e: Exception) {
            Log.w(TAG, "open $id failed", e)
            closeCamera()
            openFailed(l, "Could not open the camera: ${e.message}")
        }
    }

    /** A lens that will not open is dropped; the main camera is retried a few times. */
    private fun openFailed(l: Lens, message: String) {
        val main = found?.main ?: return
        if (l.source.cameraId != main.id) {
            brokenCameras += l.source.cameraId
            rebuildLenses()
            openIfReady()
        } else if (retries++ < 3) {
            handler.postDelayed({ post { openIfReady() } }, 600L * retries)
        } else listener.onError(message)
    }

    private fun rebuildLenses() {
        val f = found ?: return
        lenses = Lenses.build(
            f.sources.filter { it.cameraId !in brokenCameras && it.physicalId !in brokenPhysical }, f.main.source(),
        )
        lens = Lenses.pick(lenses, settings.zoom)
        listener.onReady(lenses, f.main)
    }

    private fun closeCamera() {
        generation++
        opening = false
        pending?.let { finish(it, false) }
        session = null
        runCatching { device?.close() }
        device = null
        jpegReader?.close()
        rawReader?.close()
        jpegReader = null
        rawReader = null
        tapFocusing = false
    }

    private fun createSession(camera: CameraDevice, withRaw: Boolean) {
        val c = caps ?: return
        val l = lens ?: return
        val preview = surface ?: return
        val physical = physicalFor(l)
        openPhysicalId = physical
        val size = c.previewSize ?: return
        listener.onPreviewSize(size)

        jpegReader?.close()
        rawReader?.close()
        jpegReader = c.jpegSize!!.let { ImageReader.newInstance(it.width, it.height, ImageFormat.JPEG, 4) }
            .also { r -> r.setOnImageAvailableListener({ received(it, raw = false) }, handler) }
        rawReader = c.rawSize?.takeIf { withRaw }
            ?.let { ImageReader.newInstance(it.width, it.height, ImageFormat.RAW_SENSOR, 3) }
            ?.also { r -> r.setOnImageAvailableListener({ received(it, raw = true) }, handler) }

        val outputs = listOfNotNull(preview, jpegReader!!.surface, rawReader?.surface).map {
            OutputConfiguration(it).apply { if (physical != null) setPhysicalCameraId(physical) }
        }
        val gen = generation
        fun failed() {
            if (gen != generation) return
            when {
                rawReader != null -> post { createSession(camera, withRaw = false) }
                physical != null -> {
                    // This phone will not stream the lens on its own. Reach it by zooming instead.
                    brokenPhysical += physical
                    closeCamera()
                    rebuildLenses()
                    openIfReady()
                }
                else -> {
                    closeCamera()
                    openFailed(l, "The camera could not start a preview.")
                }
            }
        }
        try {
            camera.createCaptureSession(
                SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR, outputs, { handler.post(it) },
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            if (gen != generation) return
                            session = s
                            retries = 0
                            softAe = SoftAe(c.iso.lower, c.iso.upper, c.exposure.lower, c.exposure.upper).apply {
                                if (lastIso > 0 && lastNs > 0) seed(lastIso, lastNs) else seed(c.iso.lower, Exposure.SEC / 60)
                            }
                            listener.onLens(l, c)
                            post { apply() }
                        }

                        override fun onConfigureFailed(s: CameraCaptureSession) = failed()
                    },
                ),
            )
        } catch (e: Exception) {
            Log.w(TAG, "session failed", e)
            failed()
        }
    }

    /** RAW may be missing even when the phone lists it, if it cannot run next to the preview. */
    val rawReady get() = rawReader != null

    // region requests

    /** Dials move faster than frames arrive, so changes are grouped. */
    private fun queueApply() {
        if (applyQueued) return
        applyQueued = true
        handler.postDelayed({
            applyQueued = false
            post { apply() }
        }, 16)
    }

    private fun apply() {
        val s = session ?: return
        val d = device ?: return
        val b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
        b.addTarget(surface ?: return)
        fill(b, still = false)
        s.setRepeatingRequest(b.build(), repeating, handler)
    }

    private fun trigger(action: Int) {
        val s = session ?: return
        val d = device ?: return
        val b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
        b.addTarget(surface ?: return)
        fill(b, still = false)
        b.set(CaptureRequest.CONTROL_AF_TRIGGER, action)
        s.capture(b.build(), null, handler)
    }

    private fun startTapFocus() {
        val c = caps ?: return
        if (c.maxAfRegions == 0 || CameraMetadata.CONTROL_AF_MODE_AUTO !in c.afModes) return
        tapFocusing = true
        lastAfState = 0
        apply()
        trigger(CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
        trigger(CameraMetadata.CONTROL_AF_TRIGGER_START)
    }

    /** True when the app, not the phone, is running auto exposure. */
    private fun usesSoftAe(): Boolean {
        val c = caps ?: return false
        if (!c.manualSensor) return false
        val s = settings
        if (s.iso != null && s.shutterNs != null) return false
        if (s.iso != null || s.shutterNs != null) return true
        // Many phones stop at +/-2 EV, so the app takes over beyond what the phone offers.
        val steps = (s.evThirds / 3f / c.evStep).roundToInt()
        return steps !in c.evRange
    }

    private fun target(c: CameraCaps): Pair<Int, Long>? {
        if (!c.manualSensor) return null
        val iso = settings.iso?.coerceIn(c.iso.lower, c.iso.upper)
        val ns = settings.shutterNs?.coerceIn(c.exposure.lower, c.exposure.upper)
        if (iso != null && ns != null) return iso to ns
        return if (usesSoftAe()) softAe?.solve(iso, ns) else null
    }

    private fun fill(b: CaptureRequest.Builder, still: Boolean) {
        val c = caps ?: return
        val l = lens ?: return
        val s = settings
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)

        // Exposure
        val t = target(c)
        if (t != null) {
            val p = if (still) Exposure.Preview(t.first, t.second, 1f)
            else Exposure.preview(t.first, t.second, c.iso.upper)
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, p.iso)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, p.ns)
            val frame = Exposure.SEC / if (s.smooth60) 60 else 30
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, if (still) p.ns else maxOf(p.ns, frame))
            if (!still) listener.onPreviewGain(p.gain)
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            b.set(
                CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                (s.evThirds / 3f / c.evStep).roundToInt().coerceIn(c.evRange.lower, c.evRange.upper),
            )
            b.set(CaptureRequest.CONTROL_AE_LOCK, s.aeLock)
            c.fpsRange(s.smooth60)?.let { b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
            aeRegions(c, s)?.let { b.set(CaptureRequest.CONTROL_AE_REGIONS, it) }
            if (!still) listener.onPreviewGain(1f)
        }

        // Focus
        when {
            s.focusDiopters != null && c.manualFocus -> {
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                b.set(CaptureRequest.LENS_FOCUS_DISTANCE, s.focusDiopters.coerceIn(0f, c.minFocus))
            }
            tapFocusing -> {
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                s.afPoint?.let { b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region(c, it, .12f, 1000))) }
            }
            CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE in c.afModes ->
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }

        whiteBalance(b, c, s)

        // Zoom within the current lens
        val ratio = (s.zoom / l.factor * l.baseZoom).coerceIn(c.zoom.lower, c.zoom.upper)
        if (c.zoom.upper > c.zoom.lower) b.set(CaptureRequest.CONTROL_ZOOM_RATIO, ratio)
    }

    private fun whiteBalance(b: CaptureRequest.Builder, c: CameraCaps, s: ManualSettings) {
        val mode = when (s.wb) {
            WbPreset.AUTO -> CameraMetadata.CONTROL_AWB_MODE_AUTO
            WbPreset.DAYLIGHT -> CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT
            WbPreset.CLOUDY -> CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT
            WbPreset.TUNGSTEN -> CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT
            WbPreset.FLUORESCENT -> CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT
        }
        if (s.kelvin == null && mode in c.awbModes) return b.set(CaptureRequest.CONTROL_AWB_MODE, mode)
        val k = s.kelvin ?: s.wb.kelvin ?: return
        val cct = c.cct
        val matrices = if (c.manualPost) kelvinMatrices(c, k) else null
        if (Build.VERSION.SDK_INT >= 36 && cct != null && (matrices == null || (cct.lower <= KELVIN.lower && cct.upper >= KELVIN.upper))) {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
            b.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_CCT)
            b.set(CaptureRequest.COLOR_CORRECTION_COLOR_TEMPERATURE, k.coerceIn(cct.lower, cct.upper))
        } else if (matrices != null) {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
            b.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            b.set(CaptureRequest.COLOR_CORRECTION_GAINS, matrices.first)
            b.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, matrices.second)
        } else {
            // Nothing finer on this phone: use the closest preset.
            val preset = WbPreset.entries.filter { it.kelvin != null }.minBy { abs(it.kelvin!! - k) }
            whiteBalance(b, c, s.copy(wb = preset, kelvin = null))
        }
    }

    private fun kelvinMatrices(c: CameraCaps, k: Int): Pair<RggbChannelVector, ColorSpaceTransform>? {
        fun mix(first: DoubleArray?, second: DoubleArray?) = when {
            first == null -> null
            second == null -> first
            else -> WhiteBalance.interpolate(first, c.illuminantK(false), second, c.illuminantK(true), k)
        }
        val toCamera = mix(
            c.matrix(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1), c.matrix(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2),
        ) ?: return null
        val g = WhiteBalance.gains(toCamera, k)
        val forward = mix(
            c.matrix(CameraCharacteristics.SENSOR_FORWARD_MATRIX1), c.matrix(CameraCharacteristics.SENSOR_FORWARD_MATRIX2),
        )
        val transform = if (forward != null) {
            val m = WhiteBalance.mul3(WhiteBalance.d50ToSrgb, forward)
            // Each row adds up to 1, so balanced grey stays exactly grey.
            val rows = DoubleArray(3) { r -> (m[r * 3] + m[r * 3 + 1] + m[r * 3 + 2]).takeIf { abs(it) > .05 } ?: 1.0 }
            ColorSpaceTransform(Array(9) { Rational((m[it] / rows[it / 3] * 10000).roundToInt(), 10000) })
        } else lastTransform ?: return null
        return RggbChannelVector(g[0], g[1], g[1], g[2]) to transform
    }

    private fun aeRegions(c: CameraCaps, s: ManualSettings): Array<MeteringRectangle>? {
        if (c.maxAeRegions == 0) return null
        val at = s.aePoint ?: Pt(.5f, .5f)
        return when (s.meter) {
            MeterMode.MATRIX -> s.aePoint?.let { arrayOf(region(c, it, .25f, 1000)) }
            MeterMode.CENTER ->
                if (c.maxAeRegions >= 2) arrayOf(region(c, Pt(.5f, .5f), 1f, 150), region(c, at, .4f, 850))
                else arrayOf(region(c, at, .5f, 1000))
            MeterMode.SPOT -> arrayOf(region(c, at, .08f, 1000))
        }
    }

    /** A square around a point of the preview, in sensor pixels. */
    private fun region(c: CameraCaps, p: Pt, size: Float, weight: Int): MeteringRectangle {
        val a = c.activeArray ?: Rect(0, 0, 1, 1)
        val ps = c.previewSize!!
        val shown = Frame.fit(a.width().toFloat(), a.height().toFloat(), ps.width.toFloat() / ps.height)
        val q = Frame.viewToSensor(p.x, p.y, c.orientation)
        val half = shown.height * size / 2
        val cx = shown.left + q.x * shown.width
        val cy = shown.top + q.y * shown.height
        val l = (cx - half).coerceIn(0f, a.width() - 2f).toInt()
        val t = (cy - half).coerceIn(0f, a.height() - 2f).toInt()
        val r = (cx + half).coerceIn(l + 1f, a.width() - 1f).toInt()
        val b = (cy + half).coerceIn(t + 1f, a.height() - 1f).toInt()
        return MeteringRectangle(l, t, r - l, b - t, weight)
    }

    // endregion

    private val repeating = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            if (s !== session) return
            frames++
            val c = caps ?: return
            val auto = target(c) == null
            if (auto) {
                lastIso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: lastIso
                lastNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: lastNs
                if (lastIso > 0 && lastNs > 0) softAe?.seed(lastIso, lastNs)
            } else target(c)?.let { lastIso = it.first; lastNs = it.second }
            if (request.get(CaptureRequest.CONTROL_AWB_MODE) == CameraMetadata.CONTROL_AWB_MODE_AUTO) {
                lastTransform = result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM) ?: lastTransform
            }
            lastAfState = result.get(CaptureResult.CONTROL_AF_STATE) ?: 0
            val now = SystemClock.elapsedRealtime()
            if (now - lastReport < 150) return
            val fps = frames * 1000f / (now - lastReport)
            frames = 0
            lastReport = now
            listener.onLive(
                LiveInfo(
                    iso = lastIso,
                    shutterNs = lastNs,
                    focusDiopters = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f,
                    focus = when (lastAfState) {
                        CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED -> FocusState.LOCKED
                        CameraMetadata.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> FocusState.FAILED
                        CameraMetadata.CONTROL_AF_STATE_ACTIVE_SCAN,
                        CameraMetadata.CONTROL_AF_STATE_PASSIVE_SCAN -> FocusState.SEARCHING
                        else -> FocusState.IDLE
                    },
                    fps = fps,
                    activePhysicalId = openPhysicalId
                        ?: result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID),
                    kelvin = if (Build.VERSION.SDK_INT >= 36 && c.cct != null) result.get(CaptureResult.COLOR_CORRECTION_COLOR_TEMPERATURE) else null,
                ),
            )
        }
    }

    // region taking photos

    /** Gives a focus search that is under way up to 0.8 s to finish. */
    private fun waitForFocus(tries: Int = 8, then: () -> Unit) {
        val searching = settings.focusDiopters == null && (
            lastAfState == CameraMetadata.CONTROL_AF_STATE_PASSIVE_SCAN ||
                lastAfState == CameraMetadata.CONTROL_AF_STATE_ACTIVE_SCAN
            )
        if (!searching || tries == 0) then() else handler.postDelayed({ post { waitForFocus(tries - 1, then) } }, 100)
    }

    private fun shoot(
        s: CameraCaptureSession, d: CameraDevice, c: CameraCaps, format: PhotoFormat, turn: Int, done: (Shot?) -> Unit,
    ) {
        if (s !== session || pending != null) return done(null)
        val raw = format.raw && rawReader != null
        val jpeg = format.jpeg || !raw
        val p = Pending(jpeg, raw, openPhysicalId, c.chars, done)
        pending = p
        try {
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            if (jpeg) b.addTarget(jpegReader!!.surface)
            if (raw) b.addTarget(rawReader!!.surface)
            fill(b, still = true)
            b.set(CaptureRequest.JPEG_QUALITY, 97.toByte())
            b.set(CaptureRequest.JPEG_ORIENTATION, (c.orientation + turn) % 360)
            s.capture(b.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(x: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                    @Suppress("DEPRECATION")
                    p.result = p.physicalId?.let { result.physicalCameraResults[it] } ?: result
                    if (p.complete) finish(p, true)
                }

                override fun onCaptureFailed(x: CameraCaptureSession, r: CaptureRequest, f: CaptureFailure) = finish(p, false)
            }, handler)
        } catch (e: Exception) {
            Log.w(TAG, "capture failed", e)
            return finish(p, false)
        }
        val limit = (target(c)?.second ?: 0L) / 1_000_000 * 2 + 15_000
        handler.postDelayed({ finish(p, false) }, limit)
    }

    private fun received(reader: ImageReader, raw: Boolean) {
        val image = runCatching { reader.acquireNextImage() }.getOrNull() ?: return
        val p = pending
        if (p == null || (raw && p.raw != null) || (!raw && p.jpeg != null)) return image.close()
        if (raw) p.raw = image else p.jpeg = image
        if (p.complete) finish(p, true)
    }

    private fun finish(p: Pending, ok: Boolean) {
        if (pending !== p) return
        pending = null
        if (ok) p.done(Shot(p.jpeg, p.raw, p.result!!, p.chars)) else {
            p.jpeg?.close()
            p.raw?.close()
            p.done(null)
        }
    }

    // endregion

    companion object {
        private const val TAG = "CamRatio"
        val KELVIN: Range<Int> = Range(2000, 10000)
    }
}
