package app.camratio.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** One way to reach a rear lens. [physicalId] is set when the lens is only reachable through [cameraId]. */
data class LensSource(
    val cameraId: String,
    val physicalId: String?,
    val equivMm: Float,
    val maxZoom: Float,
    val minZoom: Float = 1f,
    val raw: Boolean = false,
    val manual: Boolean = false,
)

/** A lens button. [baseZoom] is the zoom ratio that [source] needs to show this lens at 1x. */
data class Lens(val source: LensSource, val factor: Float, val baseZoom: Float = 1f) {
    val label: String get() = Lenses.factorLabel(factor)
    val maxFactor: Float get() = factor / baseZoom * source.maxZoom
}

object Lenses {
    fun equivalentMm(focal: Float, sensorW: Float, sensorH: Float): Float = focal * 43.27f / hypot(sensorW, sensorH)

    fun factorLabel(f: Float): String {
        val r = (f * 10).roundToInt()
        return if (r % 10 == 0) "${r / 10}" else if (r < 10) ".$r" else "${r / 10}.${r % 10}"
    }

    /**
     * Lens buttons, widest first. [main] is the phone's default rear camera. A lens with its own
     * camera ID wins over the same lens inside a multi-camera, because it always stays on that lens.
     */
    fun build(sources: List<LensSource>, main: LensSource): List<Lens> {
        val out = mutableListOf(Lens(main, 1f))
        val ranked = sources.sortedBy { if (it.physicalId == null) 0 else 1 }
        for (s in ranked) {
            if (s == main) continue
            val f = s.equivMm / main.equivMm
            if (out.none { abs(ln(it.factor / f)) < .14f }) out += Lens(s, f)
        }
        // The main camera may cover the other lenses by zooming, without listing them.
        if (main.minZoom < .9f && out.none { it.factor < .9f }) out += Lens(main, main.minZoom, main.minZoom)
        if (main.maxZoom >= 3f && out.none { it.factor > 1.8f }) out += Lens(main, 3f, 3f)
        return out.sortedBy { it.factor }
    }

    /** Lens for a total zoom factor: the longest one that is not longer than the zoom. */
    fun pick(lenses: List<Lens>, zoom: Float): Lens = lenses.lastOrNull { it.factor <= zoom * 1.005f } ?: lenses.first()

    /** Zoom dial positions: evenly spaced to the eye, and always stopping exactly at each lens. */
    fun zoomStops(lenses: List<Lens>, cap: Float = 30f): List<Float> {
        val lo = lenses.first().factor
        val hi = lenses.last().maxFactor.coerceIn(lo, maxOf(cap, lenses.last().factor))
        val n = (ln(hi / lo) / ln(2f) * 16).roundToInt().coerceAtLeast(1)
        val even = (0..n).map { lo * (hi / lo).toDouble().pow(it.toDouble() / n).toFloat() }
        val factors = lenses.map { it.factor }
        return (even.filter { e -> factors.none { abs(ln(e / it)) < .025f } } + factors).distinct().sorted()
    }
}

object Focus {
    /** Slider 0 is infinity and 1 is the closest focus. Squared, so far distances get finer steps. */
    fun diopters(slider: Float, minFocus: Float): Float = slider * slider * minFocus

    fun label(diopters: Float): String = when {
        diopters < .02f -> "∞"
        diopters < 1f -> "${(10 / diopters).roundToInt() / 10f} m"
        else -> "${(100 / diopters).roundToInt()} cm"
    }
}
