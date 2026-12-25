package app.camratio

import app.camratio.core.Pt
import app.camratio.photo.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.*

class PanoTest {
    /** Colour of the world in a direction: smooth shapes plus fixed random detail. */
    private val dots = Random(4).let { r -> List(500) { doubleArrayOf(r.nextDouble() * 5 - 2.5, r.nextDouble() * 1.6 - .8, .01 + r.nextDouble() * .05, r.nextDouble()) } }
    private fun world(yaw: Double, tan: Double): Int {
        var v = .5 + .2 * sin(yaw * 7) + .15 * cos(tan * 9)
        for (d in dots) if (hypot(yaw - d[0], tan - d[1]) < d[2]) v = d[3]
        val c = (v.coerceIn(0.05, .95) * 255).toInt()
        return (255 shl 24) or (c shl 16) or (c shl 8) or (255 - c)
    }

    private val w = 270
    private val h = 360
    private val f = 270f
    private fun frame(yaw: Double, dy: Double) = IntArray(w * h) {
        val x = (it % w - w / 2 + .5) / f
        val y = (it / w - h / 2 + .5 + dy) / f
        world(yaw + atan(x), y / sqrt(1 + x * x))
    }

    private fun sweep(way: Int) {
        val r = Random(1)
        val s = PanoStitcher(w, h, f)
        var yaw = 0.0
        repeat(14) {
            // the motion sensor is a little wrong and the hand drifts
            assertTrue(s.add(frame(yaw, r.nextGaussian() * 2), (yaw + r.nextGaussian() * .015).toFloat()))
            yaw += way * .15
        }
        val p = s.finish()!!
        val angle = p.w / f
        assertEquals(way, s.direction)
        // 13 steps of 0.15 plus one frame, minus the trimmed tips
        val cw = 2 * atan(w / 2 / f)
        assertEquals(13 * .15 + cw * 12 / 14, angle.toDouble(), .05)
        // compare with the real world, allowing one shift for the whole picture
        val start = (if (way > 0) 0.0 else -13 * .15) - cw / 2 + cw / 14
        var best = 1e9
        for (oy in -12..12) for (ox in -3..3) {
            var e = 0.0
            var n = 0
            for (y in 10 until p.h - 10 step 7) for (x in 10 until p.w - 10 step 7) {
                val t = world(start + (x + ox) / f.toDouble(), (y - p.h / 2 + oy) / f.toDouble())
                e += abs((t and 255) - (p.px[y * p.w + x] and 255)); n++
            }
            best = min(best, e / n)
        }
        println("panorama $way: ${p.w}x${p.h}, mean error $best of 255")
        assertTrue("error $best", best < 9)
    }

    @Test fun sweepRight() = sweep(1)
    @Test fun sweepLeft() = sweep(-1)

    @Test fun wrongWayAndTinyMovesAreSkipped() {
        val s = PanoStitcher(w, h, f)
        s.add(frame(0.0, 0.0), 0f)
        assertFalse(s.add(frame(.01, 0.0), .01f))
        assertTrue(s.add(frame(.15, 0.0), .15f))
        assertFalse(s.add(frame(.0, 0.0), 0f))
        assertNull(PanoStitcher(w, h, f).finish())
    }

    @Test fun portraitKeepsTheSubjectAndSoftensTheRest() {
        val n = 400
        val r = Random(2)
        val src = IntArray(n * n) { val c = if (r.nextBoolean()) 220 else 30; (255 shl 24) or (c shl 16) or (c shl 8) or c }
        val out = src.copyOf()
        fun isSubject(x: Int, y: Int) = hypot(x - 200.0, y - 220.0) < 90
        val depth = DepthMap(FloatArray(100 * 100) { if (isSubject(it % 100 * 4, it / 100 * 4)) .9f else .1f }, 100, 100)
        Portrait.blur(out, n, n, depth, Pt(.5f, .55f))
        fun rough(a: IntArray, x0: Int, y0: Int) = (0 until 1600).map { a[(y0 + it / 40) * n + x0 + it % 40] and 255 }.let { v ->
            val m = v.average(); sqrt(v.sumOf { (it - m) * (it - m) } / v.size)
        }
        assertEquals(rough(src, 180, 200), rough(out, 180, 200), .5)
        assertTrue("${rough(out, 20, 20)}", rough(out, 20, 20) < 25)
    }
}
