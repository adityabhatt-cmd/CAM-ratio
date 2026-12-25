package app.camratio.photo

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Settings for the last steps, from merged frames to the finished picture. */
data class Finishing(
    /** How much light is evened out between shadows and highlights, 0..1. */
    val tone: Float = .65f,
    /** Extra lift for the shadows, 1 is none. */
    val lift: Float = 1.45f,
    val saturation: Float = 1.08f,
    val sharpen: Float = .55f,
    /** Spatial noise removal, 1 is matched to the measured noise. */
    val denoise: Float = 1f,
) {
    companion object {
        val DAY = Finishing()
        val NIGHT = Finishing(tone = .6f, lift = 1.6f, saturation = 1.12f, sharpen = .45f, denoise = 1.5f)
    }
}

object Finish {
    /**
     * [dark] is a lined-up darker frame, or null. [stops] is how much darker it was.
     */
    fun run(merger: BurstMerger, w: Int, h: Int, dark: Yuv?, stops: Float, look: Finishing): Yuv {
        var y = merger.luma()
        var vu = merger.chroma()
        y = denoiseLuma(y, w, h, merger, look.denoise)
        vu = denoiseChroma(vu, w, h, merger.noise.max() * look.denoise)
        if (dark != null) recover(y, vu, dark, w, h, stops)
        return tone(y, vu, w, h, look, merger.noise)
    }

    /** Smooths only what the merge could not: little where many frames agreed, more where few did. */
    private fun denoiseLuma(src: CharArray, w: Int, h: Int, m: BurstMerger, strength: Float): CharArray {
        if (strength <= 0f) return src
        val out = src.copyOf()
        val range = FloatArray(256) { m.noise[it shr 5] * 3 * strength * 100 }
        bands(h - 4) { a, b ->
            for (r in a + 2 until b + 2) for (x in 2 until w - 2) {
                val i = r * w + x
                val c = src[i].code
                // Noise of the merged pixel falls with the square root of the frames used.
                val s = range[min(255, c / 100)] / kotlin.math.sqrt(m.used(i))
                val k = 1 / (s * .8f)
                var sum = c.toFloat()
                var n = 1f
                for (o in 0 until 12) {
                    val v = src[i + DY[o] * w + DX[o]].code
                    val q = 1 - abs(v - c) * k
                    if (q > 0) { val g = q * WT[o]; sum += v * g; n += g }
                }
                out[i] = (sum / n + .5f).toInt().toChar()
            }
        }
        return out
    }

    private val DX = intArrayOf(-1, 1, 0, 0, -1, 1, -1, 1, -2, 2, 0, 0)
    private val DY = intArrayOf(0, 0, -1, 1, -1, -1, 1, 1, 0, 0, -2, 2)
    private val WT = floatArrayOf(.8f, .8f, .8f, .8f, .6f, .6f, .6f, .6f, .4f, .4f, .4f, .4f)

    /** Colour noise is blotchy and the eye forgives soft colour, so this reaches further. */
    private fun denoiseChroma(src: ByteArray, w: Int, h: Int, noise: Float): ByteArray {
        var from = src
        val limit = (noise * 3).coerceIn(4f, 24f)
        for (step in intArrayOf(1, 3)) {
            val out = from.copyOf()
            val s = from
            bands(h / 2) { a, b ->
                for (r in a until b) for (x in 0 until w / 2) {
                    val i = r * w + x * 2
                    val v = s.u(i)
                    val u = s.u(i + 1)
                    var sv = v * 1f
                    var su = u * 1f
                    var n = 1f
                    for (dy in -1..1) for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val yy = r + dy * step
                        val xx = x + dx * step
                        if (yy < 0 || xx < 0 || yy >= h / 2 || xx >= w / 2) continue
                        val j = yy * w + xx * 2
                        val g = 1 - (abs(s.u(j) - v) + abs(s.u(j + 1) - u)) / limit
                        if (g > 0) { sv += s.u(j) * g; su += s.u(j + 1) * g; n += g }
                    }
                    out[i] = (sv / n + .5f).toInt().toByte()
                    out[i + 1] = (su / n + .5f).toInt().toByte()
                }
            }
            from = out
        }
        return from
    }

    /** Fills washed-out areas from the darker frame. Values may rise above 255 here; toning brings them back. */
    private fun recover(y: CharArray, vu: ByteArray, dark: Yuv, w: Int, h: Int, stops: Float) {
        // The phone's own processing bends brightness, so learn dark -> normal from the picture itself.
        val sum = DoubleArray(256)
        val n = IntArray(256)
        for (i in y.indices step 7) {
            val v = y[i].code
            if (v < 23500) { sum[dark.y.u(i)] += v / 100.0; n[dark.y.u(i)]++ }
        }
        val guess = 2.0.pow(stops / 2.2)
        val scale = FloatArray(256)
        var last = guess
        for (d in 1..255) {
            if (n[d] > 60) {
                val seen = sum[d] / n[d] / d
                // Bins cut off by the 235 limit read low, so only trust ones well under it.
                if (d * last < 200) last = (last * .7 + seen.coerceIn(guess * .6, guess * 1.6) * .3)
            }
            scale[d] = last.toFloat()
        }
        bands(h) { a, b ->
            for (r in a until b) for (x in 0 until w) {
                val i = r * w + x
                val v = y[i].code / 100f
                if (v < 205) continue
                val d = dark.y.u(i)
                val real = d * scale[d]
                val mix = ((v - 205) / 40).coerceIn(0f, 1f)
                // If the dark frame says this spot is not bright, something moved: keep what we have.
                val trust = ((real - v * .82f) / (v * .1f)).coerceIn(0f, 1f)
                val k = mix * trust
                if (k <= 0) continue
                y[i] = ((v + (real - v) * k) * 100).coerceIn(0f, 65000f).toInt().toChar()
                if (r and 1 == 0 && x and 1 == 0) {
                    val c = (r shr 1) * w + x
                    for (o in 0..1) {
                        val m = vu.u(c + o) - 128f
                        val e = (dark.vu.u(c + o) - 128f) * scale[d]
                        vu[c + o] = (128 + m + (e - m) * k).coerceIn(0f, 255f).toInt().toByte()
                    }
                }
            }
        }
    }

    /**
     * Local toning. A small copy of the picture is "exposed" three ways and fused, which gives a
     * brightness gain per area. The gain is spread to full size along the picture's own edges.
     */
    private fun tone(y: CharArray, vu: ByteArray, w: Int, h: Int, look: Finishing, noise: FloatArray): Yuv {
        val f = 8
        val sw = max(1, w / f)
        val sh = max(1, h / f)
        val small = FloatArray(sw * sh)
        bands(sh) { a, b ->
            for (r in a until b) for (x in 0 until sw) {
                var s = 0
                for (dy in 0 until f step 2) for (dx in 0 until f step 2) s += y[(r * f + dy) * w + x * f + dx].code
                small[r * sw + x] = s / (16 * 25500f)
            }
        }
        val high = small.copyOf().apply { sort() }.let { it[(it.size * .998f).toInt().coerceAtMost(it.size - 1)] }
        val pull = (1 / max(1f, high)).coerceAtLeast(.4f)
        val fused = Fusion.fuse(small, sw, sh, floatArrayOf(pull * .92f, 1f, look.lift))
        val gain = FloatArray(small.size) {
            val v = small[it].coerceAtLeast(.004f)
            val plain = if (high > 1) shoulder(v, high) else v
            // Deep shadows stay dark: lifting them only shows noise.
            val keep = (v / .035f).coerceIn(0f, 1f)
            // Pure white stays white. Darkened, it would turn grey and show a colour cast.
            val white = if (high > 1.02f) 0f else ((v - .88f) / .1f).coerceIn(0f, 1f)
            val t = plain + (fused[it] - plain) * look.tone * keep * (1 - white)
            (t / v).coerceIn(.3f, 2.6f)
        }
        val g = GuidedMap.fit(small, gain, sw, sh, 5, .004f)

        val out = Yuv(w, h)
        val core = FloatArray(8) { noise[it] * .8f }
        bands(h) { a, b ->
            val line = FloatArray(w)
            for (r in a until b) {
                g.row(r / f.toFloat() - .5f + .5f / f, w, f, line) { y[r * w + it].code / 25500f }
                val up = max(0, r - 1) * w
                val down = min(h - 1, r + 1) * w
                for (x in 0 until w) {
                    val i = r * w + x
                    val v = y[i].code / 100f
                    val l = max(0, x - 1)
                    val q = min(w - 1, x + 1)
                    val blur = (y[up + l].code + y[up + q].code + y[down + l].code + y[down + q].code +
                        2 * (y[up + x].code + y[down + x].code + y[r * w + l].code + y[r * w + q].code) + 4 * y[i].code) / 1600f
                    val e = v - blur
                    val c = core[min(7, (v / 32).toInt())]
                    val edge = if (e > c) e - c else if (e < -c) e + c else 0f
                    val t = (v + (edge * look.sharpen * 2).coerceIn(-18f, 18f)) * line[x]
                    out.y[i] = CURVE[t.toInt().coerceIn(0, 255)]
                    if (r and 1 == 0 && x and 1 == 0) {
                        val p = (r shr 1) * w + x
                        // Colour fades out again towards pure white and near black.
                        // A washed-out white with a slight cast turns neutral. Bright colours keep their colour.
                        val cast = max(abs(vu.u(p) - 128), abs(vu.u(p + 1) - 128))
                        val bleach = ((v - 240) / 12).coerceIn(0f, 1f) * (1 - (cast - 10) / 14f).coerceIn(0f, 1f)
                        val k = line[x] * look.saturation * (1 - bleach) * (1 - ((t - 225) / 60).coerceIn(0f, .7f)) * (t / 22).coerceIn(.35f, 1f)
                        out.vu[p] = (128 + (vu.u(p) - 128) * k).coerceIn(0f, 255f).toInt().toByte()
                        out.vu[p + 1] = (128 + (vu.u(p + 1) - 128) * k).coerceIn(0f, 255f).toInt().toByte()
                    }
                }
            }
        }
        return out
    }

    /** Rolls values above 1 back under it, leaving darker values alone. */
    private fun shoulder(v: Float, high: Float): Float {
        val knee = .7f
        if (v <= knee) return v
        val t = ((v - knee) / (high - knee)).coerceIn(0f, 1f)
        return knee + (1 - knee) * (1 - (1 - t) * (1 - t))
    }

    /** A light S-curve that puts back the contrast that evening-out takes away. */
    private val CURVE = ByteArray(256) {
        val x = it / 255f
        val s = x * x * (3 - 2 * x)
        ((x + (s - x) * .22f) * 255 + .5f).toInt().toByte()
    }
}

/** Exposure fusion of one grey picture at several brightnesses (Mertens et al.), on image pyramids. */
internal object Fusion {
    fun fuse(v: FloatArray, w: Int, h: Int, gains: FloatArray): FloatArray {
        val shots = gains.map { g -> FloatArray(v.size) { (v[it] * g).coerceIn(0f, 1f) } }
        val weights = shots.map { s ->
            FloatArray(s.size) { val d = s[it] - .5f; exp(-d * d / (2 * .22f * .22f)) + 1e-4f }
        }
        for (i in v.indices) {
            var n = 0f
            for (k in weights) n += k[i]
            for (k in weights) k[i] /= n
        }
        val depth = max(1, (kotlin.math.ln(min(w, h).toFloat()) / kotlin.math.ln(2f)).toInt() - 2)
        var total: MutableList<Pic>? = null
        for (k in shots.indices) {
            val a = gauss(Pic(shots[k], w, h), depth)
            val m = gauss(Pic(weights[k], w, h), depth)
            val lap = a.mapIndexed { i, p ->
                val base = if (i == a.lastIndex) null else grow(a[i + 1], p.w, p.h)
                Pic(FloatArray(p.v.size) { (p.v[it] - (base?.v?.get(it) ?: 0f)) * m[i].v[it] }, p.w, p.h)
            }
            val t = total
            if (t == null) total = lap.toMutableList()
            else for (i in t.indices) for (j in t[i].v.indices) t[i].v[j] += lap[i].v[j]
        }
        var out = total!!.last()
        for (i in total.size - 2 downTo 0) {
            val up = grow(out, total[i].w, total[i].h)
            out = Pic(FloatArray(up.v.size) { up.v[it] + total[i].v[it] }, up.w, up.h)
        }
        return out.v
    }

    class Pic(val v: FloatArray, val w: Int, val h: Int)

    private fun gauss(p: Pic, depth: Int): List<Pic> {
        val out = arrayListOf(p)
        while (out.size < depth && min(out.last().w, out.last().h) > 4) out += shrink(out.last())
        return out
    }

    private val K = floatArrayOf(.0625f, .25f, .375f, .25f, .0625f)

    private fun shrink(p: Pic): Pic {
        val w = (p.w + 1) / 2
        val h = (p.h + 1) / 2
        val t = FloatArray(w * p.h)
        for (y in 0 until p.h) for (x in 0 until w) {
            var s = 0f
            for (k in -2..2) s += K[k + 2] * p.v[y * p.w + (x * 2 + k).coerceIn(0, p.w - 1)]
            t[y * w + x] = s
        }
        return Pic(FloatArray(w * h) { i ->
            var s = 0f
            for (k in -2..2) s += K[k + 2] * t[(i / w * 2 + k).coerceIn(0, p.h - 1) * w + i % w]
            s
        }, w, h)
    }

    private fun grow(p: Pic, w: Int, h: Int): Pic = Pic(FloatArray(w * h) { i ->
        val fx = (i % w) / 2f
        val fy = (i / w) / 2f
        val x0 = min(fx.toInt(), p.w - 1)
        val y0 = min(fy.toInt(), p.h - 1)
        val x1 = min(x0 + 1, p.w - 1)
        val y1 = min(y0 + 1, p.h - 1)
        val u = fx - x0
        val v = fy - y0
        (p.v[y0 * p.w + x0] * (1 - u) + p.v[y0 * p.w + x1] * u) * (1 - v) + (p.v[y1 * p.w + x0] * (1 - u) + p.v[y1 * p.w + x1] * u) * v
    }, w, h)
}

/** Fast guided filter: stores value = a * guide + b per small area, so full-size edges stay crisp. */
internal class GuidedMap private constructor(val a: FloatArray, val b: FloatArray, val w: Int, val h: Int) {
    /** One full-size row. [fy] is its position in small pixels, [scale] how many full pixels make a small one. */
    inline fun row(fy: Float, width: Int, scale: Int, out: FloatArray, guide: (Int) -> Float) {
        val y0 = fy.toInt().coerceIn(0, h - 1)
        val y1 = min(y0 + 1, h - 1)
        val v = (fy - y0).coerceIn(0f, 1f)
        for (x in 0 until width) {
            val fx = (x + .5f) / scale - .5f
            val x0 = fx.toInt().coerceIn(0, w - 1)
            val x1 = min(x0 + 1, w - 1)
            val u = (fx - x0).coerceIn(0f, 1f)
            out[x] = mix(a, y0, y1, x0, x1, u, v) * guide(x) + mix(b, y0, y1, x0, x1, u, v)
        }
    }

    fun mix(m: FloatArray, y0: Int, y1: Int, x0: Int, x1: Int, u: Float, v: Float) =
        (m[y0 * w + x0] * (1 - u) + m[y0 * w + x1] * u) * (1 - v) + (m[y1 * w + x0] * (1 - u) + m[y1 * w + x1] * u) * v

    companion object {
        fun fit(guide: FloatArray, value: FloatArray, w: Int, h: Int, radius: Int, eps: Float): GuidedMap {
            val mg = box(guide, w, h, radius)
            val mv = box(value, w, h, radius)
            val gg = box(FloatArray(guide.size) { guide[it] * guide[it] }, w, h, radius)
            val gv = box(FloatArray(guide.size) { guide[it] * value[it] }, w, h, radius)
            val a = FloatArray(guide.size) { (gv[it] - mg[it] * mv[it]) / (gg[it] - mg[it] * mg[it] + eps) }
            val b = FloatArray(guide.size) { mv[it] - a[it] * mg[it] }
            return GuidedMap(box(a, w, h, radius), box(b, w, h, radius), w, h)
        }

        fun box(v: FloatArray, w: Int, h: Int, r: Int): FloatArray {
            val t = FloatArray(v.size)
            for (y in 0 until h) {
                var s = 0.0
                for (x in 0 until min(r, w)) s += v[y * w + x]
                for (x in 0 until w) {
                    if (x + r < w) s += v[y * w + x + r]
                    if (x - r - 1 >= 0) s -= v[y * w + x - r - 1]
                    t[y * w + x] = (s / (min(w - 1, x + r) - max(0, x - r) + 1)).toFloat()
                }
            }
            val out = FloatArray(v.size)
            for (x in 0 until w) {
                var s = 0.0
                for (y in 0 until min(r, h)) s += t[y * w + x]
                for (y in 0 until h) {
                    if (y + r < h) s += t[(y + r) * w + x]
                    if (y - r - 1 >= 0) s -= t[(y - r - 1) * w + x]
                    out[y * w + x] = (s / (min(h - 1, y + r) - max(0, y - r) + 1)).toFloat()
                }
            }
            return out
        }
    }
}
