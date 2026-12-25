package app.camratio

import app.camratio.core.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

class OverlaysTest {
    private val sizes = listOf(1080f to 1440f, 1440f to 1080f, 1000f to 1000f, 1080f to 452f, 810f to 1440f)

    @Test fun phiGridIsOneToPhiToOne() {
        val g = Overlays.build(OverlayType.PHI, 1000f, 600f)
        val (x1, x2) = g.lines.filter { it.a.x == it.b.x }.map { it.a.x }
        assertEquals(1.618, ((x2 - x1) / x1).toDouble(), .001)
        assertEquals(x1, 1000 - x2, .01f)
        val (y1, y2) = g.lines.filter { it.a.y == it.b.y }.map { it.a.y }
        assertEquals(1.618, ((y2 - y1) / y1).toDouble(), .001)
    }

    @Test fun gridsHaveTheRightCounts() {
        assertEquals(4, Overlays.build(OverlayType.THIRDS, 90f, 90f).lines.size)
        assertEquals(8, Overlays.build(OverlayType.FIFTHS, 90f, 90f).lines.size)
        assertEquals(16, Overlays.build(OverlayType.FIFTHS, 90f, 90f).focal.size)
        assertEquals(30f, Overlays.build(OverlayType.THIRDS, 90f, 90f).lines[0].a.x, .001f)
    }

    @Test fun spiralIsLogarithmicAndTouchesTheSquares() {
        val p = Overlays.unitSpiral(turns = 1.0, steps = 4)
        val phi = Overlays.PHI
        val corners = listOf(0.0 to 0.0, 1.0 to 1.0, phi to (2 - phi), 2 * phi - 2 to 0.0)
        corners.forEachIndexed { i, (x, y) ->
            assertEquals(x, p[i].x.toDouble(), 1e-3)
            assertEquals(y, p[i].y.toDouble(), 1e-3)
        }
        val radii = Overlays.unitSpiral(2.0, 200).map { hypot(it.x - Overlays.pole.x, it.y - Overlays.pole.y) }
        val ratios = radii.zipWithNext { a, b -> b / a }
        assertTrue(ratios.all { abs(it - ratios[0]) < 1e-3 })
    }

    @Test fun spiralFlipsReachAllFourQuadrants() {
        val poles = (0..3).map { Overlays.build(OverlayType.SPIRAL, 1000f, 700f, it).focal[0] }
        assertEquals(4, poles.map { (it.x > 500) to (it.y > 350) }.toSet().size)
    }

    @Test fun triangleLinesMeetTheDiagonalAtRightAngles() = sizes.forEach { (w, h) ->
        for (flip in 0..1) {
            val (main, a, b) = Overlays.build(OverlayType.TRIANGLES, w, h, flip).lines
            assertRight(main, a); assertRight(main, b)
        }
    }

    @Test fun reciprocalsAreSquareToDiagonalsAndEndOnTheFrame() = sizes.forEach { (w, h) ->
        val g = Overlays.build(OverlayType.SYMMETRY, w, h)
        assertEquals(6, g.lines.size)
        g.lines.drop(2).forEachIndexed { i, s ->
            assertRight(g.lines[if (i < 2) 1 else 0], s)
            assertTrue(s.b.x < .1f || s.b.x > w - .1f || s.b.y < .1f || s.b.y > h - .1f)
        }
    }

    @Test fun everythingStaysInsideTheFrame() = sizes.forEach { (w, h) ->
        for (t in OverlayType.entries) for (f in 0 until t.flips) {
            val g = Overlays.build(t, w, h, f)
            val pts = (g.lines + g.guides).flatMap { listOf(it.a, it.b) } + g.focal
            assertTrue("$t", pts.all { it.x in -.1f..w + .1f && it.y in -.1f..h + .1f })
            // A real log spiral bulges a hair past the squares; the screen clips it to the frame.
            assertTrue(g.curve.all { it.x in -.03f * w..1.03f * w && it.y in -.03f * h..1.03f * h })
        }
    }

    private fun assertRight(a: Seg, b: Seg) {
        fun ang(s: Seg) = Math.toDegrees(atan2(s.b.y - s.a.y, s.b.x - s.a.x).toDouble())
        val d = (abs(ang(a) - ang(b)) + 360) % 180
        assertEquals(90.0, d, .05)
    }
}
