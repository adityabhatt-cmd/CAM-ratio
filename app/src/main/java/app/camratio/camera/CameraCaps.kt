package app.camratio.camera

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.ColorSpaceTransform
import android.os.Build
import android.util.Range
import android.util.Size
import app.camratio.core.LensSource
import app.camratio.core.Lenses
import kotlin.math.abs

/** What one camera of this phone can do, read once from Android. */
class CameraCaps(val id: String, val chars: CameraCharacteristics) {
    private fun <T> get(key: CameraCharacteristics.Key<T>): T? = chars.get(key)

    private val abilities = get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toSet() ?: emptySet()
    val isBack = get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_BACK
    val isColourCamera = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE in abilities
    val manualSensor = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in abilities
    val manualPost = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in abilities
    val level: String = when (get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
        else -> "EXTERNAL"
    }

    val iso: Range<Int> = get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: Range(100, 100)
    val exposure: Range<Long> =
        get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: Range(10_000_000L, 10_000_000L)
    val zoom: Range<Float> = get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) ?: Range(1f, 1f)
    val minFocus: Float = get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
    val manualFocus = minFocus > 0 &&
        get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.contains(CameraMetadata.CONTROL_AF_MODE_OFF) == true
    val afModes = get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toSet() ?: emptySet()
    val awbModes = get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.toSet() ?: emptySet()
    val evRange: Range<Int> = get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
    val evStep: Float = get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 1f
    val maxAeRegions = get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
    val maxAfRegions = get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
    val fpsRanges = get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList() ?: emptyList()
    val orientation = get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
    val activeArray = get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
    val focal = get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f
    val aperture = get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull() ?: 0f

    /** Kelvin range of Android 16's direct colour temperature control, when the phone has it. */
    val cct: Range<Int>? = if (Build.VERSION.SDK_INT >= 36 &&
        get(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_MODES)
            ?.contains(CameraMetadata.COLOR_CORRECTION_MODE_CCT) == true
    ) get(CameraCharacteristics.COLOR_CORRECTION_COLOR_TEMPERATURE_RANGE) else null

    val equivMm: Float = run {
        val size = get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val px = get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
        if (size == null || px == null || activeArray == null || focal == 0f) 0f
        else Lenses.equivalentMm(
            focal, size.width * activeArray.width() / px.width, size.height * activeArray.height() / px.height,
        )
    }

    private val streams = get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
    private fun is43(s: Size) = abs(s.width * 3 - s.height * 4) <= s.width * 3 / 100

    val jpegSize: Size? = streams?.getOutputSizes(ImageFormat.JPEG)?.toList()?.let { all ->
        (all.filter(::is43).ifEmpty { all }).maxByOrNull { it.width.toLong() * it.height }
    }
    val rawSize: Size? =
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW !in abilities) null
        else streams?.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width.toLong() * it.height }

    /** Sizes for merging bursts, largest first. */
    private val yuvSizes = streams?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
        .filter { is43(it) && it.width % 2 == 0 && it.height % 2 == 0 }.sortedByDescending { it.width.toLong() * it.height }

    fun yuvSize(maxPixels: Long): Size? =
        (yuvSizes.firstOrNull { it.width.toLong() * it.height <= maxPixels } ?: yuvSizes.lastOrNull())
            // Much smaller than the camera's own photos would be worse than merging those.
            ?.takeIf { it.width >= 1900 || it.width >= (jpegSize?.width ?: 0) }

    val quietModes = get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)?.toSet() ?: emptySet()
    val edgeModes = get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)?.toSet() ?: emptySet()

    val previewSize: Size? = streams?.getOutputSizes(SurfaceTexture::class.java)?.toList()?.let { all ->
        val fit = all.filter { is43(it) && it.width <= 1920 }.ifEmpty { all.filter { it.width <= 1920 } }.ifEmpty { all }
        val fast = fit.filter { it.width >= 1200 && frameNs(it) in 1..16_700_000L }
        fast.ifEmpty { fit }.maxByOrNull { it.width.toLong() * it.height }
    }

    fun frameNs(s: Size): Long = streams?.getOutputMinFrameDuration(SurfaceTexture::class.java, s) ?: 0

    /** Auto-exposure frame rate: up to 60, slowing in the dark when the phone allows it. */
    fun fpsRange(want60: Boolean): Range<Int>? {
        val top = if (want60) 60 else 30
        val best = fpsRanges.filter { it.upper <= top }.maxOfOrNull { it.upper } ?: return null
        return fpsRanges.filter { it.upper == best }.minByOrNull { if (it.lower >= 15) it.lower else 100 - it.lower }
    }

    fun source(physicalOf: CameraCaps? = null) = LensSource(
        cameraId = physicalOf?.id ?: id,
        physicalId = if (physicalOf != null) id else null,
        equivMm = equivMm,
        maxZoom = (if (physicalOf != null) minOf(zoom.upper, physicalOf.zoom.upper) else zoom.upper).coerceAtLeast(1f),
        minZoom = if (physicalOf != null) 1f else zoom.lower,
        raw = rawSize != null,
        manual = manualSensor,
    )

    fun matrix(key: CameraCharacteristics.Key<ColorSpaceTransform>): DoubleArray? = get(key)?.let { m ->
        DoubleArray(9) { m.getElement(it % 3, it / 3).toDouble() }
    }

    fun illuminantK(second: Boolean): Int {
        val code = if (second) get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.toInt()
        else get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1)
        return when (code) {
            17, 3 -> 2856
            18 -> 4874
            20, 1, 4 -> 5503
            21 -> 6504
            22, 11 -> 7504
            23 -> 5003
            2, 14 -> 4200
            24 -> 3200
            else -> if (second) 6504 else 2856
        }
    }
}

object CameraScan {
    class Found(val main: CameraCaps, val all: Map<String, CameraCaps>, val sources: List<LensSource>)

    /** Lists the rear cameras, including ones that phones hide from the normal list but still allow. */
    fun run(manager: CameraManager): Found? {
        val listed = manager.cameraIdList.toList()
        val probe = (0..99).map { it.toString() }.filter { it !in listed }
        val open = LinkedHashMap<String, CameraCaps>()
        for (id in listed + probe) {
            val c = runCatching { CameraCaps(id, manager.getCameraCharacteristics(id)) }.getOrNull() ?: continue
            if (c.isBack && c.isColourCamera && c.jpegSize != null && c.previewSize != null) open[id] = c
        }
        val main = listed.firstNotNullOfOrNull { open[it] } ?: open.values.firstOrNull() ?: return null
        val all = HashMap(open)
        val sources = open.values.filter { it.equivMm > 0 }.map { it.source() }.toMutableList()
        for (pid in main.chars.physicalCameraIds) {
            val c = open[pid] ?: runCatching { CameraCaps(pid, manager.getCameraCharacteristics(pid)) }.getOrNull()
            if (c == null || c.equivMm <= 0 || c.jpegSize == null || c.previewSize == null) continue
            all.putIfAbsent(pid, c)
            sources += c.source(physicalOf = main)
        }
        return Found(main, all, sources)
    }
}
