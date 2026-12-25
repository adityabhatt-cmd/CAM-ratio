package app.camratio

import android.app.Application
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.camratio.camera.CameraCaps
import app.camratio.camera.CameraEngine
import app.camratio.camera.LiveInfo
import app.camratio.camera.ManualSettings
import app.camratio.camera.PhotoFormat
import app.camratio.camera.PhotoSaver
import app.camratio.camera.Shot
import app.camratio.core.Aspect
import app.camratio.core.Attitude
import app.camratio.core.Exposure
import app.camratio.core.Focus
import app.camratio.core.Frame
import app.camratio.core.FrameStats
import app.camratio.core.Lens
import app.camratio.core.Lenses
import app.camratio.core.Level
import app.camratio.core.MeterMode
import app.camratio.core.Metering
import app.camratio.core.OverlayType
import app.camratio.core.Pt
import app.camratio.core.WbPreset
import app.camratio.gl.PreviewRenderer
import app.camratio.gl.RenderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

enum class Drive(val label: String, val seconds: Int = 0) {
    SINGLE("Single"), TIMER_3("3 s timer", 3), TIMER_10("10 s timer", 10), INTERVAL("Interval")
}

/** Look of the overlay lines and which aids are on. Saved between launches. */
data class Look(
    val overlay: OverlayType = OverlayType.THIRDS,
    val spiralFlip: Int = 0,
    val triangleFlip: Int = 0,
    val opacity: Float = .7f,
    val color: Int = 0,
    val thick: Boolean = false,
    val dots: Boolean = false,
    val aspect: Aspect = Aspect.A4_3,
    val histogram: Boolean = true,
    val histogramSmall: Boolean = false,
    val level: Boolean = true,
    val zebra: Boolean = false,
    val zebraAt: Int = 95,
    val peaking: Boolean = true,
    val peakingColor: Int = 0,
    val peakingSensitivity: Int = 1,
    val haptics: Boolean = true,
) {
    val flip get() = if (overlay == OverlayType.SPIRAL) spiralFlip else if (overlay == OverlayType.TRIANGLES) triangleFlip else 0
}

class CameraModel(app: Application) : AndroidViewModel(app), CameraEngine.Listener, SensorEventListener {
    private val prefs = app.getSharedPreferences("look", Context.MODE_PRIVATE)
    private val engine = CameraEngine(app, this)
    private val saver = PhotoSaver(app)
    private val sensors = app.getSystemService(SensorManager::class.java)
    var renderer: PreviewRenderer? = null

    var lenses by mutableStateOf<List<Lens>>(emptyList()); private set
    var lens by mutableStateOf<Lens?>(null); private set
    var caps by mutableStateOf<CameraCaps?>(null); private set
    var zoomStops by mutableStateOf(listOf(1f)); private set
    var live by mutableStateOf(LiveInfo()); private set
    var stats by mutableStateOf<FrameStats?>(null); private set
    var attitude by mutableStateOf(Attitude()); private set
    var message by mutableStateOf<String?>(null); private set

    var settings by mutableStateOf(ManualSettings()); private set
    var focusSlider by mutableStateOf<Float?>(null); private set
    var look by mutableStateOf(load()); private set
    var format by mutableStateOf(PhotoFormat.entries[prefs.getInt("format", 0).coerceIn(0, 2)]); private set
    var drive by mutableStateOf(Drive.SINGLE); private set
    var intervalSeconds by mutableStateOf(5); private set
    var intervalCount by mutableStateOf<Int?>(10); private set
    var clean by mutableStateOf(false)
    var histogramAt by mutableStateOf<Offset?>(null)

    /** True while the sensor is exposing or the phone is handing over the photo. */
    var capturing by mutableStateOf(false); private set
    var countdown by mutableStateOf(0); private set
    var intervalDone by mutableStateOf<Int?>(null); private set
    var lastPhoto by mutableStateOf<Uri?>(null); private set
    var photosTaken by mutableStateOf(0); private set
    var crash by mutableStateOf<String?>(null); private set
    private var saving = 0
    private var run: Job? = null
    private var stopping = false
    private var messageJob: Job? = null

    init {
        val file = (app as CamRatioApp).crashFile
        if (file.exists()) {
            crash = runCatching { file.readText() }.getOrNull()
            file.delete()
        }
    }

    fun dismissCrash() { crash = null }

    // region lifecycle

    fun resume() {
        (sensors.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER))
            ?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        engine.start()
        push()
    }

    fun pause() {
        cancelRun()
        sensors.unregisterListener(this)
        engine.stop()
    }

    override fun onCleared() = engine.release()

    fun onSurface(s: Surface) = engine.setSurface(s)

    override fun onSensorChanged(e: SensorEvent) {
        val new = Level.from(e.values[0], e.values[1], e.values[2], attitude)
        // Smooth the angles a little, so the line does not shiver.
        val old = attitude
        val turned = new.orientation != old.orientation
        attitude = if (turned) new else new.copy(
            roll = old.roll + (new.roll - old.roll) * .4f, pitch = old.pitch + (new.pitch - old.pitch) * .4f,
        )
        if (turned) push()
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit

    // endregion

    // region camera callbacks (camera or GL thread, moved to the main thread)

    private fun ui(block: () -> Unit) {
        viewModelScope.launch(Dispatchers.Main.immediate) { block() }
    }

    override fun onReady(lenses: List<Lens>, main: CameraCaps) = ui {
        this.lenses = lenses
        zoomStops = Lenses.zoomStops(lenses)
    }

    override fun onLens(lens: Lens, caps: CameraCaps) = ui {
        this.lens = lens
        if (this.caps !== caps) {
            this.caps = caps
            // Focus distance depends on the lens, so keep the slider and recompute.
            focusSlider?.let { setFocus(if (caps.manualFocus) it else null) }
        }
    }

    override fun onLive(info: LiveInfo) = ui { live = info }
    override fun onPreviewSize(size: Size) { renderer?.setBufferSize(size) }
    override fun onPreviewGain(gain: Float) { renderer?.gain = gain }
    override fun onError(message: String) = ui { say(message) }

    fun onStats(s: FrameStats) {
        engine.onLevel(s.level)
        ui { stats = s }
    }

    // endregion

    // region controls

    private fun change(new: ManualSettings) {
        settings = new
        push()
    }

    private fun push() {
        engine.update(settings)
        val f = Frame.fit(3f, 4f, frameRatio)
        renderer?.settings = RenderSettings(
            zebra = if (look.zebra && !clean) look.zebraAt / 100f else null,
            peaking = if (look.peaking && settings.focusDiopters != null && !clean) PEAK_COLORS[look.peakingColor] else null,
            peakingThreshold = floatArrayOf(.3f, .16f, .08f)[look.peakingSensitivity],
            frame = app.camratio.core.Box(f.left / 3, f.top / 4, f.width / 3, f.height / 4),
            meter = settings.meter,
            meterX = settings.aePoint?.x ?: .5f,
            meterY = settings.aePoint?.y ?: .5f,
        )
    }

    /** Active frame, width / height on the portrait screen. */
    val frameRatio get() = look.aspect.onScreen(attitude.landscape)
    val bothManual get() = settings.iso != null && settings.shutterNs != null
    val canLockExposure get() = !bothManual

    /** Stops over or under for the light meter in full manual. */
    val meterOffset get() = stats?.let { Metering.offset(it.level) } ?: 0f

    fun setIso(v: Int?) = change(settings.copy(iso = v))
    fun setShutter(v: Long?) = change(settings.copy(shutterNs = v))
    fun setEv(thirds: Int) = change(settings.copy(evThirds = thirds))
    fun setWb(p: WbPreset) = change(settings.copy(wb = p, kelvin = null))
    fun setKelvin(k: Int) = change(settings.copy(kelvin = k))
    fun setMeter(m: MeterMode) = change(settings.copy(meter = m))
    fun setZoom(z: Float) = change(settings.copy(zoom = z.coerceIn(zoomStops.first(), zoomStops.last())))
    fun setSmooth(on: Boolean) = change(settings.copy(smooth60 = on))

    fun setFocus(slider: Float?) {
        focusSlider = slider
        change(
            settings.copy(
                focusDiopters = slider?.let { Focus.diopters(it, caps?.minFocus ?: 0f) },
                afPoint = if (slider != null) null else settings.afPoint,
                afLock = false,
            ),
        )
    }

    /** One tap sets focus and exposure together; the exposure marker can then be dragged away. */
    fun tapAt(p: Pt) = change(
        settings.copy(
            afPoint = if (settings.focusDiopters == null) p else null, aePoint = p, afLock = false, aeLock = false,
        ),
    )

    fun moveExposurePoint(p: Pt) = change(settings.copy(aePoint = p, aeLock = false))
    fun clearPoints() = change(settings.copy(afPoint = null, aePoint = null, afLock = false, aeLock = false))
    fun lockBoth() = change(settings.copy(afLock = settings.focusDiopters == null, aeLock = canLockExposure))
    fun toggleAeLock() {
        if (canLockExposure) change(settings.copy(aeLock = !settings.aeLock))
        else say("ISO and shutter are both manual, so exposure is already fixed.")
    }

    fun toggleAfLock() {
        if (settings.focusDiopters == null) change(settings.copy(afLock = !settings.afLock))
        else say("Focus is manual, so it is already fixed.")
    }

    fun restyle(new: Look) {
        look = new
        store(new)
        push()
    }

    fun setCleanView(on: Boolean) {
        clean = on
        push()
    }

    fun nextFormat() {
        val c = caps ?: return
        if (c.rawSize == null) {
            format = PhotoFormat.JPEG
            return say("This lens does not offer RAW to other apps.")
        }
        format = PhotoFormat.entries[(format.ordinal + 1) % 3]
        prefs.edit().putInt("format", format.ordinal).apply()
    }

    fun pickDrive(d: Drive) { cancelRun(); drive = d }
    fun pickInterval(seconds: Int) { intervalSeconds = seconds }
    fun pickCount(n: Int?) { intervalCount = n }

    fun say(text: String) {
        message = text
        messageJob?.cancel()
        messageJob = viewModelScope.launch {
            delay(3500)
            message = null
        }
    }

    // endregion

    // region shooting

    val running get() = run?.isActive == true && (countdown > 0 || intervalDone != null)

    fun shutter() {
        if (running) {
            // Let the photo that is being exposed finish, so it is not lost.
            if (intervalDone != null && capturing) stopping = true else cancelRun()
            return
        }
        if (capturing || run?.isActive == true) return
        run = viewModelScope.launch {
            when (drive) {
                Drive.SINGLE -> shoot()
                Drive.TIMER_3, Drive.TIMER_10 -> {
                    countDown(drive.seconds)
                    shoot()
                }
                Drive.INTERVAL -> interval()
            }
        }
    }

    private suspend fun countDown(seconds: Int) {
        for (s in seconds downTo 1) {
            countdown = s
            delay(1000)
        }
        countdown = 0
    }

    private suspend fun interval() {
        val total = intervalCount
        val step = intervalSeconds * 1000L
        var next = SystemClock.elapsedRealtime()
        intervalDone = 0
        stopping = false
        try {
            var failed = 0
            while (!stopping && (total == null || intervalDone!! < total)) {
                if (shoot()) {
                    intervalDone = intervalDone!! + 1
                    failed = 0
                } else if (++failed == 3) return say("Time-lapse stopped: three photos in a row failed.")
                if (intervalDone == total || stopping) break
                next += step
                val now = SystemClock.elapsedRealtime()
                // An exposure longer than the interval pushes the next photo back instead of piling up.
                if (next < now) next = now
                delay(next - now)
            }
            say("Time-lapse finished: $intervalDone photos.")
        } finally {
            intervalDone = null
        }
    }

    private fun cancelRun() {
        run?.cancel()
        run = null
        countdown = 0
        capturing = false
    }

    private suspend fun shoot(): Boolean {
        while (saving >= 2) delay(50) // the phone only lends out a few photo buffers at once
        val turn = attitude.orientation
        val ratio = look.aspect.viewed(attitude.landscape)
        capturing = true
        val shot = suspendCancellableCoroutine<Shot?> { c ->
            engine.takePhoto(format, turn) { s ->
                if (c.isActive) c.resume(s) else {
                    s?.jpeg?.close()
                    s?.raw?.close()
                }
            }
        }
        capturing = false
        if (shot == null) {
            say("The photo was not taken. Please try again.")
            return false
        }
        photosTaken++
        saving++
        // Not tied to this run: stopping a time-lapse must not lose the photo being saved.
        viewModelScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { saver.save(shot, ratio, turn) }
                lastPhoto = saved.firstOrNull() ?: lastPhoto
            } catch (e: Exception) {
                Log.e("CamRatio", "save failed", e)
                say("Could not save the photo: ${e.message}")
            } finally {
                saving--
            }
        }
        return true
    }

    // endregion

    /** Plain text about what this phone lets the app do, for the report screen. */
    fun report(): String = buildString {
        appendLine("Cam Ratio ${BuildConfig.VERSION_NAME}")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
        appendLine("Preview: ${"%.0f".format(live.fps)} fps, buffer ${caps?.previewSize}")
        appendLine()
        appendLine("LENS BUTTONS")
        for (l in lenses) {
            val how = when {
                l.source.physicalId != null -> "camera ${l.source.cameraId}, lens ${l.source.physicalId}"
                l.baseZoom != 1f -> "camera ${l.source.cameraId}, by zooming"
                else -> "camera ${l.source.cameraId}"
            }
            appendLine("${l.label}x  ${"%.0f".format(l.source.equivMm * if (l.baseZoom != 1f) l.baseZoom else 1f)} mm  $how${if (l == lens) "  (in use)" else ""}")
        }
        live.activePhysicalId?.let { appendLine("Real lens in use: $it") }
        val c = caps ?: return@buildString
        appendLine()
        appendLine("CURRENT LENS (camera ${c.id}, ${c.level})")
        appendLine("Manual exposure: ${yes(c.manualSensor)}")
        appendLine("ISO ${c.iso.lower} to ${c.iso.upper}")
        appendLine("Shutter ${Exposure.shutterLabel(c.exposure.lower)} to ${Exposure.shutterLabel(c.exposure.upper)}")
        appendLine("Phone EV range ${"%.1f".format(c.evRange.lower * c.evStep)} to ${"%.1f".format(c.evRange.upper * c.evStep)}")
        appendLine("Manual focus: ${yes(c.manualFocus)}, closest ${Focus.label(c.minFocus)}")
        appendLine("RAW: ${c.rawSize ?: "not offered"}   JPEG: ${c.jpegSize}")
        appendLine("Kelvin: ${c.cct?.let { "direct, ${it.lower} to ${it.upper} K" } ?: if (c.manualPost) "calculated" else "nearest preset"}")
        appendLine("Metering areas: ${c.maxAeRegions}, focus areas: ${c.maxAfRegions}")
        appendLine("Zoom ${c.zoom.lower} to ${c.zoom.upper}")
        appendLine("Frame rates: ${c.fpsRanges.joinToString { "${it.lower}-${it.upper}" }}")
    }

    private fun yes(b: Boolean) = if (b) "yes" else "no"

    private fun load(): Look {
        val d = Look()
        fun <T> pick(all: List<T>, key: String, def: T): T = all.getOrElse(prefs.getInt(key, all.indexOf(def))) { def }
        return Look(
            overlay = pick(OverlayType.entries, "overlay", d.overlay),
            spiralFlip = prefs.getInt("spiral", 0), triangleFlip = prefs.getInt("triangle", 0),
            opacity = prefs.getFloat("opacity", d.opacity), color = prefs.getInt("color", 0),
            thick = prefs.getBoolean("thick", d.thick), dots = prefs.getBoolean("dots", d.dots),
            aspect = pick(Aspect.entries, "aspect", d.aspect),
            histogram = prefs.getBoolean("histogram", d.histogram),
            histogramSmall = prefs.getBoolean("histogramSmall", d.histogramSmall),
            level = prefs.getBoolean("level", d.level),
            zebra = prefs.getBoolean("zebra", d.zebra), zebraAt = prefs.getInt("zebraAt", d.zebraAt),
            peaking = prefs.getBoolean("peaking", d.peaking), peakingColor = prefs.getInt("peakingColor", 0),
            peakingSensitivity = prefs.getInt("peakingSensitivity", 1), haptics = prefs.getBoolean("haptics", d.haptics),
        )
    }

    private fun store(l: Look) = prefs.edit()
        .putInt("overlay", l.overlay.ordinal).putInt("spiral", l.spiralFlip).putInt("triangle", l.triangleFlip)
        .putFloat("opacity", l.opacity).putInt("color", l.color).putBoolean("thick", l.thick).putBoolean("dots", l.dots)
        .putInt("aspect", l.aspect.ordinal).putBoolean("histogram", l.histogram)
        .putBoolean("histogramSmall", l.histogramSmall).putBoolean("level", l.level)
        .putBoolean("zebra", l.zebra).putInt("zebraAt", l.zebraAt).putBoolean("peaking", l.peaking)
        .putInt("peakingColor", l.peakingColor).putInt("peakingSensitivity", l.peakingSensitivity)
        .putBoolean("haptics", l.haptics).apply()

    companion object {
        val PEAK_COLORS = intArrayOf(0xFF3B30, 0x30E060, 0x3DA5FF, 0xFFE030)
    }
}
