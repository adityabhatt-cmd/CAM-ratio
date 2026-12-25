package app.camratio.photo

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * Joins upright frames from a sideways sweep. Every frame is bent onto a cylinder, lined up with
 * the one before, and joined along the path where the two differ least, so seams avoid objects.
 */
class PanoStitcher(private val fw: Int, private val fh: Int, private val focal: Float, maxAngle: Float = 3.5f) {
    private val cw = (2 * focal * atan(fw / 2f / focal)).toInt() / 2 * 2
    private val reach = (maxAngle * focal).toInt()
    private val slack = fh / 12
    private val width = reach * 2 + cw
    private val height = fh + slack * 2
    private val canvas = IntArray(width * height)
    private var last: IntArray? = null
    private var lastYaw = 0f
    private var x = 0
    private var y = 0
    /** 1 sweeps right and -1 left; 0 until the first move. */
    var direction = 0; private set
    private var left = 0
    private var right = 0
    var frames = 0; private set

    /** How far the sweep has gone, 0..1. */
    val progress get() = (right - left - cw).coerceAtLeast(0) / reach.toFloat()
    val full get() = progress >= 1f

    /** The first frame's angle of view, in radians. */
    val step get() = cw / focal * .16f

    /** [yaw] is where the phone points, in radians, clockwise positive. Returns false when the frame was skipped. */
    fun add(px: IntArray, yaw: Float): Boolean {
        require(px.size == fw * fh)
        val prev = last
        val now = bend(px)
        if (prev == null) {
            x = reach
            y = slack
            for (r in 0 until fh) for (c in 0 until cw) if (now[r * cw + c] != 0) canvas[(y + r) * width + x + c] = now[r * cw + c]
            left = x
            right = x + cw
        } else {
            val hint = ((yaw - lastYaw) * focal).roundToInt()
            if (abs(hint) < cw * .04f) return false
            val way = if (hint > 0) 1 else -1
            if (direction == 0) direction = way
            if (way != direction || abs(hint) > cw * .8f) return false
            val (dx, dy) = match(prev, now, hint)
            val nx = x + dx
            val ny = (y + dy).coerceIn(0, slack * 2)
            if (nx < 0 || nx + cw > width) return false
            join(now, prev, nx, ny)
            x = nx
            y = ny
            left = min(left, x)
            right = max(right, x + cw)
        }
        last = now
        lastYaw = yaw
        frames++
        return true
    }

    private fun bend(px: IntArray): IntArray {
        val out = IntArray(cw * fh)
        bands(fh) { a, b ->
            for (r in a until b) for (c in 0 until cw) {
                val t = (c - cw / 2 + .5f) / focal
                val sx = focal * tan(t) + fw / 2f - .5f
                val sy = (r - fh / 2 + .5f) / cos(t) + fh / 2f - .5f
                if (sx < 0 || sy < 0 || sx > fw - 1.01f || sy > fh - 1.01f) continue
                val x0 = sx.toInt(); val y0 = sy.toInt()
                val u = ((sx - x0) * 256).toInt(); val v = ((sy - y0) * 256).toInt()
                val i = y0 * fw + x0
                var o = 255 shl 24
                for (s in 0..16 step 8) {
                    val p = (px[i] shr s and 255) * (256 - u) + (px[i + 1] shr s and 255) * u
                    val q = (px[i + fw] shr s and 255) * (256 - u) + (px[i + fw + 1] shr s and 255) * u
                    o = o or ((p * (256 - v) + q * v) shr 16 shl s)
                }
                out[r * cw + c] = o
            }
        }
        return out
    }

    private fun grey(c: Int) = ((c shr 16 and 255) * 77 + (c shr 8 and 255) * 150 + (c and 255) * 29) shr 8

    /** Shift of [b] against [a] in pixels: a wide search on every 4th pixel, then a fine one. */
    private fun match(a: IntArray, b: IntArray, hint: Int): Pair<Int, Int> {
        var bx = hint
        var by = 0
        var best = Float.MAX_VALUE
        val wide = max(24, cw / 12)
        fun search(cx: Int, cy: Int, rx: Int, ry: Int, step: Int, skip: Int) {
            val xs = (cx - rx..cx + rx step step).toList()
            val found = java.util.concurrent.ConcurrentLinkedQueue<FloatArray>()
            bands(xs.size, 1) { k, _ ->
                for (dy in cy - ry..cy + ry step step) {
                    val c = difference(a, b, xs[k], dy, skip)
                    // Without detail to go by, stay near what the motion sensor says.
                    if (c < Float.MAX_VALUE) found += floatArrayOf(c + abs(xs[k] - hint) * .8f / wide, xs[k].toFloat(), dy.toFloat())
                }
            }
            val top = found.minByOrNull { it[0] } ?: return
            if (top[0] <= best || step == 1) { best = top[0]; bx = top[1].toInt(); by = top[2].toInt() }
        }
        search(hint, 0, wide, max(12, fh / 60), 4, 9)
        search(bx, by, 4, 4, 1, 5)
        return bx to by
    }

    /** Mean difference where both frames overlap, ignoring an overall brightness change. */
    private fun difference(a: IntArray, b: IntArray, dx: Int, dy: Int, skip: Int): Float {
        val x0 = max(0, dx)
        val x1 = min(cw, cw + dx)
        val y0 = max(0, dy) + fh / 8
        val y1 = min(fh, fh + dy) - fh / 8
        if (x1 - x0 < cw / 8) return Float.MAX_VALUE
        var n = 0
        var s = 0L
        var sum = 0L
        var r = y0
        while (r < y1) {
            var c = x0
            while (c < x1) {
                val p = a[r * cw + c]
                val q = b[(r - dy) * cw + c - dx]
                if (p != 0 && q != 0) {
                    val d = grey(p) - grey(q)
                    s += abs(d); sum += d; n++
                }
                c += skip
            }
            r += skip
        }
        if (n < 200) return Float.MAX_VALUE
        return s.toFloat() / n - abs(sum.toFloat() / n) * .5f
    }

    private fun join(now: IntArray, prev: IntArray, nx: Int, ny: Int) {
        val gain = brightness(prev, now, nx - x, ny - y)
        // The seam may run anywhere between the centres of the two frames, where both are sharpest.
        val a = min(x, nx) + cw / 2
        val b = max(x, nx) + cw / 2
        val n = (b - a).coerceAtLeast(2)
        val cost = Array(height) { FloatArray(n) }
        for (r in 0 until height) for (k in 0 until n) {
            val p = canvas[r * width + a + k]
            val rr = r - ny
            val q = if (rr in 0 until fh) now.getOrElse(rr * cw + a + k - nx) { 0 } else 0
            var d = if (p == 0 || q == 0) 40f else abs(grey(p) - grey(q) * gain) + 1f
            if (r > 0) {
                val u = cost[r - 1]
                d += min(u[k], min(u[max(0, k - 1)], u[min(n - 1, k + 1)]))
            }
            cost[r][k] = d
        }
        val seam = IntArray(height)
        seam[height - 1] = cost[height - 1].indices.minBy { cost[height - 1][it] }
        for (r in height - 2 downTo 0) {
            val k = seam[r + 1]
            seam[r] = (max(0, k - 1)..min(n - 1, k + 1)).minBy { cost[r][it] }
        }
        val soft = max(4, cw / 60)
        bands(fh) { from, to ->
            for (rr in from until to) {
                val r = rr + ny
                val s = a + seam[r]
                for (c in 0 until cw) {
                    val q = now[rr * cw + c]
                    if (q == 0) continue
                    val o = r * width + nx + c
                    val p = canvas[o]
                    val t = if (p == 0) 1f else (.5f + direction * (nx + c - s) / (2f * soft)).coerceIn(0f, 1f)
                    if (t <= 0f) continue
                    var v = 255 shl 24
                    for (sh in 0..16 step 8) {
                        val raw = (q shr sh and 255).toFloat()
                        // Washed-out white has no detail to match, and darkening it leaves grey bands.
                        val new = min(255f, raw * (gain + (1 - gain) * ((raw - 225) / 25).coerceIn(0f, 1f)))
                        val old = (p shr sh and 255).toFloat()
                        v = v or ((old + (new - old) * t + .5f).toInt() shl sh)
                    }
                    canvas[o] = v
                }
            }
        }
    }

    private fun brightness(a: IntArray, b: IntArray, dx: Int, dy: Int): Float {
        var p = 0L
        var q = 0L
        for (r in max(0, dy) until min(fh, fh + dy) step 9) for (c in max(0, dx) until min(cw, cw + dx) step 9) {
            val u = a[r * cw + c]
            val v = b[(r - dy) * cw + c - dx]
            if (u == 0 || v == 0) continue
            val gu = grey(u)
            val gv = grey(v)
            if (gu in 12..243 && gv in 12..243) { p += gu; q += gv }
        }
        return if (q < 2000) 1f else (p.toFloat() / q).coerceIn(.85f, 1.18f)
    }

    class Result(val px: IntArray, val w: Int, val h: Int)

    /** The finished picture, cut to the largest clean strip. */
    fun finish(): Result? {
        if (frames < 2) return null
        // Skip the outer tips, where the bent frame is not full height.
        val l = left + cw / 14
        val r = right - cw / 14
        var top = 0
        var bottom = height
        for (c in l until r) {
            var t = height / 2
            while (t > 0 && canvas[(t - 1) * width + c] != 0) t--
            var b = height / 2
            while (b < height && canvas[b * width + c] != 0) b++
            top = max(top, t)
            bottom = min(bottom, b)
        }
        val w = (r - l) / 2 * 2
        val h = (bottom - top) / 2 * 2
        if (h < fh / 3 || w < 2) return null
        val out = IntArray(w * h)
        for (y in 0 until h) System.arraycopy(canvas, (top + y) * width + l, out, y * w, w)
        return Result(out, w, h)
    }
}
