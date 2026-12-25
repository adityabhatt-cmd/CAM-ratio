package app.camratio.photo

import app.camratio.core.Pt
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Nearness of every part of a picture: 0 is the farthest and 1 the closest. */
class DepthMap(val v: FloatArray, val w: Int, val h: Int) {
    /** Nearness at a point given as 0..1. */
    fun at(x: Float, y: Float): Float {
        val fx = (x * w - .5f).coerceIn(0f, w - 1f)
        val fy = (y * h - .5f).coerceIn(0f, h - 1f)
        val x0 = fx.toInt()
        val y0 = fy.toInt()
        val x1 = min(x0 + 1, w - 1)
        val y1 = min(y0 + 1, h - 1)
        val a = fx - x0
        val b = fy - y0
        return (v[y0 * w + x0] * (1 - a) + v[y0 * w + x1] * a) * (1 - b) + (v[y1 * w + x0] * (1 - a) + v[y1 * w + x1] * a) * b
    }

    /** Nearness of the subject: at [tap] if there is one, else of what stands out in the middle. */
    fun subject(tap: Pt?): Float {
        val cx = tap?.x ?: .5f
        val cy = tap?.y ?: .5f
        val r = if (tap != null) .04f else .2f
        val near = ArrayList<Float>()
        for (j in -8..8) for (i in -8..8) {
            val x = cx + i / 8f * r
            val y = cy + j / 8f * r * if (tap != null) 1f else 1.3f
            if (x in 0f..1f && y in 0f..1f) near += at(x, y)
        }
        near.sort()
        return near[(near.size * if (tap != null) .5f else .65f).toInt().coerceAtMost(near.size - 1)]
    }

    companion object {
        fun of(raw: FloatArray, w: Int, h: Int): DepthMap {
            val sorted = raw.copyOf().apply { sort() }
            val lo = sorted[sorted.size / 200]
            val hi = sorted[sorted.size - 1 - sorted.size / 200]
            val k = 1 / max(1e-4f, hi - lo)
            return DepthMap(FloatArray(raw.size) { ((raw[it] - lo) * k).coerceIn(0f, 1f) }, w, h)
        }
    }
}

object Portrait {
    /** Blurs what is behind (and a little in front of) the subject, like a lens with a wide opening. */
    fun blur(px: IntArray, w: Int, h: Int, depth: DepthMap, tap: Pt?, strength: Float = 1f) {
        val subject = depth.subject(tap)
        val sw = w / 2
        val sh = h / 2
        // Half-size copy in linear-ish light, so bright points become glowing discs.
        val r = FloatArray(sw * sh)
        val g = FloatArray(sw * sh)
        val b = FloatArray(sw * sh)
        val grey = FloatArray(sw * sh)
        bands(sh) { from, to ->
            for (y in from until to) for (x in 0 until sw) {
                var sr = 0; var sg = 0; var sb = 0
                for (k in 0..3) {
                    val c = px[(y * 2 + k / 2) * w + x * 2 + k % 2]
                    sr += c shr 16 and 255; sg += c shr 8 and 255; sb += c and 255
                }
                val i = y * sw + x
                r[i] = light(sr / 1020f); g[i] = light(sg / 1020f); b[i] = light(sb / 1020f)
                grey[i] = (sr * .3f + sg * .59f + sb * .11f) / 1020f
            }
        }
        val coc = blurSize(depth, subject, grey, sw, sh)
        val reach = min(sw, sh) * .022f * strength
        val br = FloatArray(sw * sh)
        val bg = FloatArray(sw * sh)
        val bb = FloatArray(sw * sh)
        bands(sh, 8) { from, to ->
            for (y in from until to) for (x in 0 until sw) {
                val i = y * sw + x
                val own = coc[i] * reach
                var a = r[i]; var c = g[i]; var e = b[i]; var n = 1f
                if (own > .5f) for (k in 0 until TAPS) {
                    val rad = RAD[k] * own
                    val xx = (x + COS[k] * rad + .5f).toInt()
                    val yy = (y + SIN[k] * rad + .5f).toInt()
                    if (xx < 0 || yy < 0 || xx >= sw || yy >= sh) continue
                    val j = yy * sw + xx
                    // The sharp subject must not bleed into the background around it.
                    val m = ((coc[j] * reach - rad * .8f) + 1f).coerceIn(0f, 1f)
                    if (m > 0) { a += r[j] * m; c += g[j] * m; e += b[j] * m; n += m }
                }
                br[i] = a / n; bg[i] = c / n; bb[i] = e / n
            }
        }
        bands(h) { from, to ->
            for (y in from until to) for (x in 0 until w) {
                val fx = (x * .5f - .25f).coerceIn(0f, sw - 1.001f)
                val fy = (y * .5f - .25f).coerceIn(0f, sh - 1.001f)
                val x0 = fx.toInt(); val y0 = fy.toInt()
                val u = fx - x0; val v = fy - y0
                val i = y0 * sw + x0
                val x1 = if (x0 + 1 < sw) 1 else 0
                val y1 = if (y0 + 1 < sh) sw else 0
                fun s(p: FloatArray) = (p[i] * (1 - u) + p[i + x1] * u) * (1 - v) + (p[i + y1] * (1 - u) + p[i + y1 + x1] * u) * v
                val mix = ((s(coc) * reach - .4f) / 1.4f).coerceIn(0f, 1f)
                if (mix <= 0f) continue
                val o = y * w + x
                val p = px[o]
                fun blend(old: Int, soft: Float) = (old + (sqrt(soft) * 255 - old) * mix + .5f).toInt().coerceIn(0, 255)
                px[o] = (255 shl 24) or (blend(p shr 16 and 255, s(br)) shl 16) or
                    (blend(p shr 8 and 255, s(bg)) shl 8) or blend(p and 255, s(bb))
            }
        }
    }

    private fun light(v: Float) = v * v

    /** 0 stays sharp and 1 is fully blurred, following the picture's own edges. */
    private fun blurSize(d: DepthMap, subject: Float, grey: FloatArray, w: Int, h: Int): FloatArray {
        val f = max(1, min(w, h) / 380)
        val sw = w / f
        val sh = h / f
        val guide = FloatArray(sw * sh) { grey[min(h - 1, it / sw * f + f / 2) * w + min(w - 1, it % sw * f + f / 2)] }
        val raw = FloatArray(sw * sh) {
            val gap = subject - d.at((it % sw + .5f) / sw, (it / sw + .5f) / sh)
            // A margin keeps the whole subject sharp, not only the part that was measured.
            if (gap > 0) ((gap - .1f) / .4f).coerceIn(0f, 1f) else ((-gap - .22f) / .7f).coerceIn(0f, .6f)
        }
        val fit = GuidedMap.fit(guide, raw, sw, sh, 3, .0006f)
        val out = FloatArray(w * h)
        bands(h) { from, to ->
            val line = FloatArray(w)
            for (y in from until to) {
                fit.row((y + .5f) / f - .5f, w, f, line) { grey[y * w + it] }
                for (x in 0 until w) {
                    // Stay close to the depth map: guidance may move an edge, not invent one.
                    val near = raw[min(sh - 1, y / f) * sw + min(sw - 1, x / f)]
                    out[y * w + x] = line[x].coerceIn(max(0f, near - .35f), min(1f, near + .35f))
                }
            }
        }
        return out
    }

    private const val TAPS = 56
    private val RAD = FloatArray(TAPS) { sqrt((it + .5f) / TAPS) }
    private val COS = FloatArray(TAPS) { cos(it * 2.39996323f) }
    private val SIN = FloatArray(TAPS) { sin(it * 2.39996323f) }
}
