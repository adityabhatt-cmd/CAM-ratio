package app.camratio.core

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

enum class MeterMode(val label: String, val full: String) {
    MATRIX("MATRIX", "Matrix: whole frame"),
    CENTER("CENTER", "Center-weighted"),
    SPOT("SPOT", "Spot: small area"),
}

/** Histogram and exposure reading of one preview frame. */
class FrameStats(val r: IntArray, val g: IntArray, val b: IntArray, val y: IntArray, val level: Float)

object Metering {
    const val BINS = 64
    private const val MID_GREY = .18f

    private val linear = FloatArray(256) { (it / 255f).toDouble().pow(2.2).toFloat() }

    /** Stops above (+) or below (-) a normal exposure. */
    fun offset(level: Float): Float = (ln(level.coerceAtLeast(1e-4f) / MID_GREY) / ln(2f))

    /** How much a spot at (x, y) counts when metering around (cx, cy). All 0..1; [aspect] is width/height. */
    fun weight(mode: MeterMode, x: Float, y: Float, cx: Float, cy: Float, aspect: Float): Float {
        val dx = (x - cx) * aspect
        val dy = y - cy
        val d2 = dx * dx + dy * dy
        return when (mode) {
            MeterMode.MATRIX -> 1f
            MeterMode.CENTER -> .15f + exp(-d2 / .04f)
            MeterMode.SPOT -> if (d2 < .0025f) 1f else 0f
        }
    }

    /**
     * [rgba] holds w x h pixels, first row at the bottom, as OpenGL reads them. Only pixels inside
     * [frame] (0..1, y down) count, so masked areas never affect the histogram or the exposure.
     */
    fun analyse(rgba: ByteArray, w: Int, h: Int, frame: Box, mode: MeterMode, cx: Float, cy: Float): FrameStats {
        val r = IntArray(BINS)
        val g = IntArray(BINS)
        val b = IntArray(BINS)
        val l = IntArray(BINS)
        var sum = 0.0
        var weights = 0.0
        for (row in 0 until h) {
            val y = 1 - (row + .5f) / h
            if (y < frame.top || y > frame.bottom) continue
            for (col in 0 until w) {
                val x = (col + .5f) / w
                if (x < frame.left || x > frame.right) continue
                val i = (row * w + col) * 4
                val cr = rgba[i].toInt() and 255
                val cg = rgba[i + 1].toInt() and 255
                val cb = rgba[i + 2].toInt() and 255
                val luma = (54 * cr + 183 * cg + 19 * cb) shr 8
                r[cr * BINS shr 8]++
                g[cg * BINS shr 8]++
                b[cb * BINS shr 8]++
                l[luma * BINS shr 8]++
                val k = weight(mode, x, y, cx, cy, w.toFloat() / h)
                sum += k * linear[luma]
                weights += k
            }
        }
        return FrameStats(r, g, b, l, if (weights > 0) (sum / weights).toFloat() else MID_GREY)
    }
}
