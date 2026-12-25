package app.camratio.photo

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Merges a burst into one cleaner picture. The first picture, [ref], decides where everything is.
 * Every other frame is lined up with it tile by tile, and each of its pixels counts only as far as
 * it agrees with the reference, so things that moved are left out instead of leaving ghosts.
 */
class BurstMerger(private val ref: Yuv) {
    private val w = ref.w
    private val h = ref.h
    private val tilesX = (w + TILE - 1) / TILE
    private val tilesY = (h + TILE - 1) / TILE
    private val refLevels = pyramid(ref.y)

    // Weights add up to at most FULL * 15 frames, and FULL * 255 * 15 still fits in a char.
    private val sum = CharArray(w * h) { (ref.y.u(it) * FULL).toChar() }
    private val weight = ByteArray(w * h) { FULL.toByte() }
    private val sumC = CharArray(w * h / 2) { (ref.vu.u(it) * FULL).toChar() }
    private val weightC = ByteArray(w * h / 4) { FULL.toByte() }
    var frames = 1; private set

    /** Measured noise per brightness step of 32, in brightness levels. */
    var noise = FloatArray(8) { 2f }; private set

    fun add(frame: Yuv) {
        require(frame.w == w && frame.h == h) { "Frames differ in size" }
        if (frames >= MAX_FRAMES) return
        val field = align(frame.y)
        val sigma = measureNoise(frame.y, field)
        // Median-like update: one frame full of motion must not raise the tolerance for the rest.
        noise = if (frames == 1) sigma else FloatArray(8) { min(noise[it] * 1.15f, noise[it] * .7f + sigma[it] * .3f) }
        accumulate(frame, field, noise)
        frames++
    }

    /** The merged brightness, 0..255 with two extra decimal places (value x 100). */
    fun luma(): CharArray = CharArray(w * h).also { out ->
        bands(h) { a, b -> for (i in a * w until b * w) out[i] = (sum[i].code * 100 / weight[i]).toChar() }
    }

    fun chroma(): ByteArray = ByteArray(w * h / 2).also { out ->
        bands(h / 2) { a, b ->
            for (i in a * w until b * w) {
                val n = weightC[i shr 1].toInt()
                out[i] = ((sumC[i].code + n / 2) / n).toByte()
            }
        }
    }

    /** How many frames really counted at pixel [i]: 1 where only the reference was usable. */
    fun used(i: Int): Float = weight[i] / FULL.toFloat()

    // region lining up

    private fun pyramid(y: ByteArray): List<Level> {
        val out = arrayListOf(Level(y, w, h))
        while (out.size < 5 && min(out.last().w, out.last().h) >= 64) {
            val l = out.last()
            out += Level(halve(l.y, l.w and 1.inv(), l.h and 1.inv(), l.w), l.w / 2, l.h / 2)
        }
        return out
    }

    private fun halve(src: ByteArray, w: Int, h: Int, stride: Int): ByteArray {
        if (stride == w) return halve(src, w, h)
        val packed = ByteArray(w * h)
        for (r in 0 until h) System.arraycopy(src, r * stride, packed, r * w, w)
        return halve(packed, w, h)
    }

    private class Level(val y: ByteArray, val w: Int, val h: Int)

    /** Offsets per tile in full-size pixels. */
    private class Field(val dx: ShortArray, val dy: ShortArray, val nx: Int, val ny: Int, val tile: Int)

    /** Coarse to fine: find the big shake on a small picture, then refine on bigger ones. */
    private fun align(alt: ByteArray): Field {
        val levels = pyramid(alt)
        var field: Field? = null
        for (n in levels.indices.reversed()) {
            val tile = if (n == 0) TILE else 16
            val search = if (n == levels.lastIndex) 8 else if (n == 0) 1 else 2
            field = refine(refLevels[n], levels[n], field, tile, search, if (n == 0) 3 else if (n == 1) 2 else 1)
        }
        return field!!
    }

    private fun refine(r: Level, a: Level, coarse: Field?, tile: Int, search: Int, skip: Int): Field {
        val nx = (r.w + tile - 1) / tile
        val ny = (r.h + tile - 1) / tile
        val out = Field(ShortArray(nx * ny), ShortArray(nx * ny), nx, ny, tile)
        bands(ny, 1) { ty, _ ->
            for (tx in 0 until nx) {
                val x0 = min(tx * tile, max(0, r.w - tile))
                val y0 = min(ty * tile, max(0, r.h - tile))
                var bestX = 0
                var bestY = 0
                var best = Int.MAX_VALUE
                if (coarse != null) {
                    // Start from the coarse tile above this one or a neighbour, whichever fits best.
                    val cs = coarse.tile * 2
                    val cx = min((x0 + tile / 2) / cs, coarse.nx - 1)
                    val cy = min((y0 + tile / 2) / cs, coarse.ny - 1)
                    val sx = if ((x0 + tile / 2) % cs < cs / 2) -1 else 1
                    val sy = if ((y0 + tile / 2) % cs < cs / 2) -1 else 1
                    for (k in 0..2) {
                        val i = (cy + if (k == 2) sy else 0).coerceIn(0, coarse.ny - 1) * coarse.nx +
                            (cx + if (k == 1) sx else 0).coerceIn(0, coarse.nx - 1)
                        val dx = coarse.dx[i] * 2
                        val dy = coarse.dy[i] * 2
                        val c = cost(r, a, x0, y0, dx, dy, tile, skip, best)
                        if (c < best) { best = c; bestX = dx; bestY = dy }
                    }
                }
                val cx = bestX
                val cy = bestY
                for (dy in cy - search..cy + search) for (dx in cx - search..cx + search) {
                    if (coarse != null && dx == cx && dy == cy) continue
                    // A small price on distance keeps flat areas from wandering.
                    val far = (abs(dx - cx) + abs(dy - cy)) * tile * tile / (skip * skip) / 24
                    val c = cost(r, a, x0, y0, dx, dy, tile, skip, best - far)
                    if (c != Int.MAX_VALUE && c + far < best) { best = c + far; bestX = dx; bestY = dy }
                }
                out.dx[ty * nx + tx] = bestX.toShort()
                out.dy[ty * nx + tx] = bestY.toShort()
            }
        }
        return out
    }

    private fun cost(r: Level, a: Level, x0: Int, y0: Int, dx: Int, dy: Int, tile: Int, skip: Int, limit: Int): Int {
        val tw = min(tile, r.w)
        val th = min(tile, r.h)
        if (x0 + dx < 0 || y0 + dy < 0 || x0 + dx + tw > a.w || y0 + dy + th > a.h) return Int.MAX_VALUE
        var c = 0
        var y = 0
        while (y < th) {
            var i = (y0 + y) * r.w + x0
            var j = (y0 + dy + y) * a.w + x0 + dx
            var x = 0
            while (x < tw) {
                c += abs(r.y.u(i) - a.y.u(j))
                i += skip; j += skip; x += skip
            }
            if (c >= limit) return Int.MAX_VALUE
            y += skip
        }
        return c
    }

    // endregion

    /** Typical difference between lined-up frames for each brightness: that is the noise. */
    private fun measureNoise(alt: ByteArray, f: Field): FloatArray {
        val counts = Array(8) { IntArray(64) }
        for (ty in 0 until f.ny) for (tx in 0 until f.nx) {
            val x = tx * TILE + TILE / 2
            val y = ty * TILE + TILE / 2
            val dx = f.dx[ty * f.nx + tx]
            val dy = f.dy[ty * f.nx + tx]
            for (k in 0 until 9) {
                val px = x + (k % 3 - 1) * 8
                val py = y + (k / 3 - 1) * 8
                if (px < 1 || py < 1 || px + 1 >= w || py + 1 >= h || px + dx < 1 || py + dy < 1 || px + dx + 1 >= w || py + dy + 1 >= h) continue
                var a = 0
                var b = 0
                for (v in -1..1) for (u in -1..1) {
                    a += ref.y.u((py + v) * w + px + u)
                    b += alt.u((py + dy + v) * w + px + dx + u)
                }
                counts[a / 9 shr 5][min(63, abs(a - b) * 4 / 9)]++
            }
        }
        val out = FloatArray(8) { bin ->
            val total = counts[bin].sum()
            if (total < 40) return@FloatArray -1f
            var seen = 0
            var m = 0
            while (seen + counts[bin][m] < total / 2) seen += counts[bin][m++]
            ((m + .5f) / 4 / .6745f).coerceIn(.6f, 7f)
        }
        val known = out.filter { it > 0 }
        val typical = if (known.isEmpty()) 2f else known.sorted()[known.size / 2]
        return FloatArray(8) { if (out[it] > 0) min(out[it], typical * 2.5f) else typical }
    }

    private fun accumulate(alt: Yuv, f: Field, sigma: FloatArray) {
        // Weight per brightness and difference, worked out once.
        val table = Array(256) { v ->
            val s = sigma[v shr 5]
            ByteArray(256) { d -> ((1 - (d - 1.6f * s) / (2.2f * s)).coerceIn(0f, 1f) * FULL + .5f).toInt().toByte() }
        }
        bands(h, 64) { from, to ->
            val top = max(0, from - 1)
            val bottom = min(h, to + 1)
            val rows = bottom - top
            val lined = ByteArray(rows * w)
            val diff = ShortArray(rows * w)
            val offX = IntArray(w)
            val offY = IntArray(w)
            for (y in top until bottom) {
                offsets(f, y, offX, offY)
                var o = (y - top) * w
                for (x in 0 until w) {
                    val sx = (x + offX[x]).coerceIn(0, w - 1)
                    val sy = (y + offY[x]).coerceIn(0, h - 1)
                    val v = alt.y[sy * w + sx]
                    lined[o] = v
                    diff[o] = ((v.toInt() and 255) - ref.y.u(y * w + x)).toShort()
                    o++
                }
            }
            val column = IntArray(w)
            for (y in from until to) {
                val up = max(y - 1, top) - top
                val mid = y - top
                val down = min(y + 1, bottom - 1) - top
                for (x in 0 until w) column[x] = diff[up * w + x] + diff[mid * w + x] + diff[down * w + x]
                for (x in 0 until w) {
                    val d = abs(column[max(0, x - 1)] + column[x] + column[min(w - 1, x + 1)]) / 9
                    val i = y * w + x
                    val k = table[ref.y.u(i)][min(255, d)].toInt()
                    if (k > 0) {
                        sum[i] = (sum[i].code + k * lined[mid * w + x].toInt().and(255)).toChar()
                        weight[i] = (weight[i] + k).toByte()
                    }
                    if (y and 1 == 0 && x and 1 == 0 && k > 0) {
                        // Colour follows the brightness above it.
                        val c = (y shr 1) * (w shr 1) + (x shr 1)
                        val t = min(y / TILE, f.ny - 1) * f.nx + min(x / TILE, f.nx - 1)
                        val sx = (x + f.dx[t]).coerceIn(0, w - 2) shr 1
                        val sy = (y + f.dy[t]).coerceIn(0, h - 2) shr 1
                        val s = sy * w + sx * 2
                        sumC[c * 2] = (sumC[c * 2].code + k * alt.vu.u(s)).toChar()
                        sumC[c * 2 + 1] = (sumC[c * 2 + 1].code + k * alt.vu.u(s + 1)).toChar()
                        weightC[c] = (weightC[c] + k).toByte()
                    }
                }
            }
        }
    }

    /** Offsets for one row, blended between tile centres so tile borders do not show. */
    private fun offsets(f: Field, y: Int, ox: IntArray, oy: IntArray) {
        val fy = (y - TILE / 2f) / TILE
        val y0 = fy.toInt().coerceIn(0, f.ny - 1)
        val y1 = min(y0 + 1, f.ny - 1)
        val v = (fy - y0).coerceIn(0f, 1f)
        for (x in 0 until w) {
            val fx = (x - TILE / 2f) / TILE
            val x0 = fx.toInt().coerceIn(0, f.nx - 1)
            val x1 = min(x0 + 1, f.nx - 1)
            val u = (fx - x0).coerceIn(0f, 1f)
            val a = y0 * f.nx
            val b = y1 * f.nx
            val near = (if (v < .5f) a else b) + if (u < .5f) x0 else x1
            // Where neighbouring tiles disagree strongly, something moved: do not blend across it.
            if (abs(f.dx[a + x0] - f.dx[b + x1]) + abs(f.dy[a + x0] - f.dy[b + x1]) > 6 ||
                abs(f.dx[a + x1] - f.dx[b + x0]) + abs(f.dy[a + x1] - f.dy[b + x0]) > 6
            ) {
                ox[x] = f.dx[near].toInt()
                oy[x] = f.dy[near].toInt()
            } else {
                ox[x] = Math.round((f.dx[a + x0] * (1 - u) + f.dx[a + x1] * u) * (1 - v) + (f.dx[b + x0] * (1 - u) + f.dx[b + x1] * u) * v)
                oy[x] = Math.round((f.dy[a + x0] * (1 - u) + f.dy[a + x1] * u) * (1 - v) + (f.dy[b + x0] * (1 - u) + f.dy[b + x1] * u) * v)
            }
        }
    }

    /** One darker frame, moved into place for highlight recovery. */
    fun lineUp(dark: Yuv, brighter: ByteArray): Yuv {
        val bright = ByteArray(w * h) { brighter[dark.y.u(it)] }
        val shake = wholeMove(align(bright))
        val out = Yuv(w, h)
        bands(h, 64) { from, to ->
            for (y in from until to) {
                for (x in 0 until w) {
                    val sx = (x + shake.dx(x, y)).roundToInt().coerceIn(0, w - 1)
                    val sy = (y + shake.dy(x, y)).roundToInt().coerceIn(0, h - 1)
                    out.y[y * w + x] = dark.y[sy * w + sx]
                    if (y and 1 == 0 && x and 1 == 0) {
                        val s = (sy shr 1) * w + (sx and 1.inv())
                        val o = (y shr 1) * w + x
                        out.vu[o] = dark.vu[s]
                        out.vu[o + 1] = dark.vu[s + 1]
                    }
                }
            }
        }
        return out
    }

    private class Move(val x: DoubleArray, val y: DoubleArray) {
        fun dx(px: Int, py: Int) = x[0] + x[1] * px + x[2] * py
        fun dy(px: Int, py: Int) = y[0] + y[1] * px + y[2] * py
    }

    /**
     * One smooth movement for the whole picture. Washed-out areas have nothing to line up on, so
     * they follow the tiles that do have detail.
     */
    private fun wholeMove(f: Field): Move {
        val good = ArrayList<IntArray>()
        for (ty in 0 until f.ny - 1) for (tx in 0 until f.nx - 1) {
            var low = 255
            var high = 0
            var sum = 0
            for (k in 0 until 64) {
                val v = ref.y.u((ty * TILE + k / 8 * 4) * w + tx * TILE + k % 8 * 4)
                low = min(low, v); high = max(high, v); sum += v
            }
            val i = ty * f.nx + tx
            if (sum / 64 in 25..205 && high < 245 && high - low > 24) {
                good += intArrayOf(tx * TILE + TILE / 2, ty * TILE + TILE / 2, f.dx[i].toInt(), f.dy[i].toInt())
            }
        }
        if (good.size < 12) return Move(DoubleArray(3), DoubleArray(3))
        fun middle(k: Int) = good.map { it[k] }.sorted()[good.size / 2].toDouble()
        var move = Move(doubleArrayOf(middle(2), 0.0, 0.0), doubleArrayOf(middle(3), 0.0, 0.0))
        for (limit in doubleArrayOf(24.0, 8.0, 3.0, 2.0)) {
            val keep = good.filter { abs(it[2] - move.dx(it[0], it[1])) < limit && abs(it[3] - move.dy(it[0], it[1])) < limit }
            if (keep.size < 12) break
            move = Move(plane(keep, 2) ?: break, plane(keep, 3) ?: break)
        }
        return move
    }

    /** Least squares for value = a + b x + c y. */
    private fun plane(p: List<IntArray>, k: Int): DoubleArray? {
        val mx = p.sumOf { it[0].toDouble() } / p.size
        val my = p.sumOf { it[1].toDouble() } / p.size
        val mv = p.sumOf { it[k].toDouble() } / p.size
        var xx = 0.0; var yy = 0.0; var xy = 0.0; var xv = 0.0; var yv = 0.0
        for (q in p) {
            val x = q[0] - mx; val y = q[1] - my; val v = q[k] - mv
            xx += x * x; yy += y * y; xy += x * y; xv += x * v; yv += y * v
        }
        val det = xx * yy - xy * xy
        if (det < 1e-3 * xx * yy + 1) return doubleArrayOf(mv, 0.0, 0.0)
        val b = (xv * yy - yv * xy) / det
        val c = (yv * xx - xv * xy) / det
        return doubleArrayOf(mv - b * mx - c * my, b, c)
    }

    companion object {
        const val TILE = 32
        private const val FULL = 8
        const val MAX_FRAMES = 15

        /** Higher is sharper. Used to choose the reference. */
        fun sharpness(f: Yuv): Double {
            var s = 0L
            var n = 0
            var y = 2
            while (y < f.h - 2) {
                var x = 2
                while (x < f.w - 2) {
                    val i = y * f.w + x
                    s += abs(4 * f.y.u(i) - f.y.u(i - 2) - f.y.u(i + 2) - f.y.u(i - 2 * f.w) - f.y.u(i + 2 * f.w))
                    n++
                    x += 5
                }
                y += 5
            }
            return s.toDouble() / n
        }
    }
}
