package app.camratio.core

import kotlin.math.abs
import kotlin.math.roundToInt

/** A frame shape. [followsPhone] ratios turn with the phone; the others keep the shape in their name. */
enum class Aspect(val label: String, val w: Float, val h: Float, val followsPhone: Boolean = false) {
    A4_3("4:3", 4f, 3f, true),
    A3_2("3:2", 3f, 2f, true),
    A16_9("16:9", 16f, 9f),
    A1_1("1:1", 1f, 1f),
    A4_5("4:5", 4f, 5f),
    A9_16("9:16", 9f, 16f),
    A239("2.39:1", 2.39f, 1f);

    /** Width / height as seen by the person holding the phone. */
    fun viewed(landscape: Boolean): Float = if (followsPhone && !landscape) h / w else w / h

    /** Width / height on the portrait-locked screen. */
    fun onScreen(landscape: Boolean): Float = viewed(landscape).let { if (landscape) 1 / it else it }
}

data class Box(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right get() = left + width
    val bottom get() = top + height
}

object Frame {
    /** Largest centred box of the given ratio inside w x h. */
    fun fit(w: Float, h: Float, ratio: Float): Box {
        val bw = minOf(w, h * ratio)
        val bh = bw / ratio
        return Box((w - bw) / 2, (h - bh) / 2, bw, bh)
    }

    /**
     * Centre crop of a stored photo, as left/top/right/bottom. [ratio] is as viewed, and
     * [sideways] says the stored pixels are turned by 90 degrees from how the photo is viewed.
     * Null when the photo already has that shape.
     */
    fun crop(imgW: Int, imgH: Int, ratio: Float, sideways: Boolean): IntArray? {
        val r = if (sideways) 1 / ratio else ratio
        if (abs(imgW.toFloat() / imgH - r) / r < .005f) return null
        val b = fit(imgW.toFloat(), imgH.toFloat(), r)
        val w = b.width.roundToInt().coerceAtMost(imgW)
        val h = b.height.roundToInt().coerceAtMost(imgH)
        val l = (imgW - w) / 2
        val t = (imgH - h) / 2
        return intArrayOf(l, t, l + w, t + h)
    }

    /** Point on the upright preview (0..1) to the same point on the sensor (0..1). */
    fun viewToSensor(x: Float, y: Float, sensorOrientation: Int): Pt = when (sensorOrientation) {
        90 -> Pt(y, 1 - x)
        180 -> Pt(1 - x, 1 - y)
        270 -> Pt(1 - y, x)
        else -> Pt(x, y)
    }
}

/** Where a tap on the portrait screen lands in the finished, upright and cropped photo. */
fun tapInPhoto(p: Pt, turn: Int, photoRatio: Float): Pt {
    val q = when (turn) {
        90 -> Pt(1 - p.y, p.x)
        180 -> Pt(1 - p.x, 1 - p.y)
        270 -> Pt(p.y, 1 - p.x)
        else -> p
    }
    val full = if (turn % 180 == 0) .75f else 4 / 3f
    val f = Frame.fit(full, 1f, photoRatio)
    return Pt(((q.x * full - f.left) / f.width).coerceIn(0f, 1f), ((q.y - f.top) / f.height).coerceIn(0f, 1f))
}
