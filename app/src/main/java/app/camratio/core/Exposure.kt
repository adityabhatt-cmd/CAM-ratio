package app.camratio.core

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

object Exposure {
    const val SEC = 1_000_000_000L

    private val isoStops = intArrayOf(
        25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600,
        2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800, 16000, 20000, 25600,
    )

    private val fractions = intArrayOf(
        12000, 10000, 8000, 6400, 5000, 4000, 3200, 2500, 2000, 1600, 1250, 1000, 800, 640, 500, 400, 320,
        250, 200, 160, 125, 100, 80, 60, 50, 40, 30, 25, 20, 15, 13, 10, 8, 6, 5, 4, 3,
    )
    private val seconds = doubleArrayOf(
        .4, .5, .6, .8, 1.0, 1.3, 1.6, 2.0, 2.5, 3.2, 4.0, 5.0, 6.0, 8.0, 10.0, 13.0, 15.0, 20.0, 25.0, 30.0,
    )

    /** Third-stop ISO values that the camera supports. */
    fun isoList(min: Int, max: Int): List<Int> =
        isoStops.filter { it in min..max }.ifEmpty { listOf(min) }

    /** Third-stop shutter times, fastest first, that the camera supports. */
    fun shutterList(minNs: Long, maxNs: Long): List<Long> =
        (fractions.map { (SEC.toDouble() / it).roundToLong() } + seconds.map { (it * SEC).roundToLong() })
            // Cameras report limits like 29.99 s for "30 s", so allow a little slack.
            .filter { it >= minNs * .98 && it <= maxNs * 1.02 }
            .map { it.coerceIn(minNs, maxNs) }
            .ifEmpty { listOf(minNs) }

    fun shutterLabel(ns: Long): String {
        val s = ns.toDouble() / SEC
        if (s >= .35) {
            val r = (s * 10).roundToInt()
            return if (r % 10 == 0) "${r / 10}\"" else "${r / 10}.${r % 10}\""
        }
        // Auto exposure picks odd values such as 1/2094. Show the nearest one marked on a dial.
        return "1/" + fractions.minBy { abs(ln(it * s)) }
    }

    fun evLabel(thirds: Int): String {
        if (thirds == 0) return "0.0"
        val t = (abs(thirds) * 10 / 3.0).roundToInt()
        return (if (thirds < 0) "-" else "+") + "${t / 10}.${t % 10}"
    }

    fun nearest(list: List<Int>, v: Int): Int = list.indices.minBy { abs(ln(list[it].toDouble() / v)) }
    fun nearest(list: List<Long>, v: Long): Int = list.indices.minBy { abs(ln(list[it].toDouble() / v)) }

    /** What the sensor does for the preview, plus the brightness gain the shader adds on top. */
    data class Preview(val iso: Int, val ns: Long, val gain: Float)

    /**
     * A 10 s exposure cannot give a live preview, so the preview uses a short shutter time and
     * makes up the light with ISO first and digital gain second.
     */
    fun preview(iso: Int, ns: Long, isoMax: Int, maxNs: Long = SEC / 15): Preview {
        if (ns <= maxNs) return Preview(iso, ns, 1f)
        val wanted = iso.toDouble() * ns / maxNs
        val pIso = wanted.coerceAtMost(isoMax.toDouble().coerceAtLeast(iso.toDouble()))
        return Preview(pIso.roundToInt(), maxNs, (wanted / pIso).toFloat())
    }
}

/**
 * Auto exposure run by the app. The phone's own auto exposure switches off as soon as one value is
 * set by hand, so this one drives whichever of ISO and shutter is still on auto.
 * "Light" is ISO x seconds.
 */
class SoftAe(private val isoMin: Int, private val isoMax: Int, private val nsMin: Long, private val nsMax: Long) {
    var light = 1.0
        private set

    fun seed(iso: Int, ns: Long) {
        light = iso.toDouble() * ns / Exposure.SEC
    }

    /** [level] is the metered brightness, 0..1 linear; [ev] is the wanted compensation in stops. */
    fun step(level: Float, ev: Float) {
        val error = Metering.offset(level) - ev
        if (abs(error) < .06f) return
        // Move part of the way each time: results lag the request by a few frames.
        light = (light * 2.0.pow((-error * .45).coerceIn(-1.2, 1.2)))
            .coerceIn(isoMin * nsMin.toDouble() / Exposure.SEC, isoMax * nsMax.toDouble() / Exposure.SEC)
    }

    /** Splits the light into ISO and shutter, keeping whichever value was set by hand. */
    fun solve(iso: Int?, ns: Long?): Pair<Int, Long> {
        val total = light * Exposure.SEC
        if (iso != null && ns != null) return iso to ns
        if (iso != null) return iso to (total / iso).roundToLong().coerceIn(nsMin, minOf(nsMax, Exposure.SEC / 4))
        if (ns != null) return (total / ns).roundToInt().coerceIn(isoMin, isoMax) to ns
        // Both on auto: base ISO until the shutter reaches 1/50 s, then raise ISO.
        val t = (total / isoMin).roundToLong().coerceIn(nsMin, minOf(nsMax, Exposure.SEC / 50))
        val i = (total / t).roundToInt().coerceIn(isoMin, isoMax)
        return i to (total / i).roundToLong().coerceIn(nsMin, minOf(nsMax, Exposure.SEC / 8))
    }
}
