package app.camratio

import app.camratio.core.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class CoreTest {
    // --- frames ---
    @Test fun ratiosKeepTheirNamedShapeInBothHolds() {
        for (a in Aspect.entries.filter { !it.followsPhone }) for (land in listOf(false, true))
            assertEquals(a.w / a.h, a.viewed(land), .001f)
        assertEquals(.75f, Aspect.A4_3.viewed(false), .001f)
        assertEquals(4 / 3f, Aspect.A4_3.viewed(true), .001f)
        assertEquals(.75f, Aspect.A4_3.onScreen(true), .001f) // still fills the portrait screen
        assertEquals(9 / 16f, Aspect.A16_9.onScreen(true), .001f)
    }

    @Test fun fitIsCentredAndTouchesTwoEdges() {
        for (r in listOf(.5f, .75f, 1f, 2.39f)) {
            val b = Frame.fit(1080f, 1440f, r)
            assertEquals(r, b.width / b.height, .001f)
            assertEquals(b.left, 1080 - b.right, .01f)
            assertTrue(b.width > 1079.9 || b.height > 1439.9)
        }
    }

    @Test fun cropMatchesTheFrameForSidewaysAndUprightFiles() {
        assertNull(Frame.crop(4000, 3000, .75f, true))
        assertNull(Frame.crop(4000, 3000, 4 / 3f, false))
        val c = Frame.crop(4000, 3000, 1f, true)!!
        assertArrayEquals(intArrayOf(500, 0, 3500, 3000), c)
        val tall = Frame.crop(4000, 3000, 9 / 16f, true)!! // viewed upright, stored on its side
        assertEquals(16 / 9f, (tall[2] - tall[0]).toFloat() / (tall[3] - tall[1]), .002f)
        val wide = Frame.crop(4000, 3000, 2.39f, true)!!
        assertEquals(1 / 2.39f, (wide[2] - wide[0]).toFloat() / (wide[3] - wide[1]), .002f)
    }

    @Test fun tapMapsToSensor() {
        assertEquals(Pt(0f, 1f), Frame.viewToSensor(0f, 0f, 90))
        assertEquals(Pt(0f, 0f), Frame.viewToSensor(1f, 0f, 90))
        assertEquals(Pt(.5f, .5f), Frame.viewToSensor(.5f, .5f, 270))
    }

    // --- exposure ---
    @Test fun stopsCoverTheSpecRange() {
        val iso = Exposure.isoList(50, 6400)
        assertEquals(50, iso.first()); assertEquals(6400, iso.last()); assertEquals(22, iso.size)
        val s = Exposure.shutterList(Exposure.SEC / 8000, 30 * Exposure.SEC)
        assertEquals("1/8000", Exposure.shutterLabel(s.first()))
        assertEquals("30\"", Exposure.shutterLabel(s.last()))
        assertTrue(s.zipWithNext().all { (a, b) -> b > a && b.toDouble() / a < 1.45 })
        assertEquals("1/60", Exposure.shutterLabel(Exposure.SEC / 60))
        assertEquals("0.5\"", Exposure.shutterLabel(Exposure.SEC / 2))
    }

    @Test fun evIsInThirds() =
        assertEquals(listOf("-3.0", "-0.7", "-0.3", "0.0", "+0.3", "+0.7", "+3.0"),
            listOf(-9, -2, -1, 0, 1, 2, 9).map(Exposure::evLabel))

    @Test fun longShutterPreviewKeepsTheSameBrightness() {
        val p = Exposure.preview(100, 10 * Exposure.SEC, 3200)
        assertEquals(Exposure.SEC / 15, p.ns)
        val shown = p.iso.toDouble() * p.ns * p.gain
        assertEquals(1.0, shown / (100.0 * 10 * Exposure.SEC), .01)
        assertEquals(1f, Exposure.preview(100, Exposure.SEC / 100, 3200).gain)
    }

    private fun settle(iso: Int?, ns: Long?, scene: Double, ev: Float): Pair<Int, Long> {
        val ae = SoftAe(50, 3200, Exposure.SEC / 12000, Exposure.SEC)
        ae.seed(100, Exposure.SEC / 100)
        repeat(60) {
            val (i, t) = ae.solve(iso, ns)
            ae.step((scene * i * t / Exposure.SEC).toFloat().coerceIn(.0001f, 1f), ev)
        }
        return ae.solve(iso, ns)
    }

    @Test fun softAutoExposureSettlesForEachMix() {
        for (ev in listOf(0f, 1f, -2f)) for (mix in listOf(null to null, 400 to null, null to Exposure.SEC / 250)) {
            val (i, t) = settle(mix.first, mix.second, .1, ev)
            assertEquals(ev, Metering.offset((.1 * i * t / Exposure.SEC).toFloat()), .15f)
            mix.first?.let { assertEquals(it, i) }
            mix.second?.let { assertEquals(it, t) }
        }
    }

    // --- metering ---
    private fun picture(w: Int, h: Int, f: (Float, Float) -> Int) = ByteArray(w * h * 4) {
        val p = it / 4
        f((p % w + .5f) / w, 1 - (p / w + .5f) / h).toByte()
    }

    @Test fun meteringModesDisagreeOnABacklitSubject() {
        // dark subject in the middle, bright background
        val px = picture(60, 80) { x, y -> if (abs(x - .5f) < .15f && abs(y - .5f) < .15f) 40 else 230 }
        val full = Box(0f, 0f, 1f, 1f)
        fun lv(m: MeterMode, cx: Float = .5f, cy: Float = .5f) = Metering.analyse(px, 60, 80, full, m, cx, cy).level
        assertTrue(lv(MeterMode.SPOT) < lv(MeterMode.CENTER) && lv(MeterMode.CENTER) < lv(MeterMode.MATRIX))
        assertTrue(lv(MeterMode.SPOT, .1f, .1f) > .7f)
    }

    @Test fun histogramCountsOnlyTheActiveFrame() {
        val px = picture(60, 80) { _, y -> if (y < .25f) 255 else 0 } // bright strip at the TOP
        val all = Metering.analyse(px, 60, 80, Box(0f, 0f, 1f, 1f), MeterMode.MATRIX, .5f, .5f)
        assertEquals(4800, all.y.sum()); assertEquals(1200, all.r.last())
        val mid = Metering.analyse(px, 60, 80, Box(0f, .3f, 1f, .4f), MeterMode.MATRIX, .5f, .5f)
        assertEquals(0, mid.y.last()); assertEquals(mid.y.sum(), mid.y.first())
    }

    // --- white balance ---
    private val xyzToCam = doubleArrayOf(.9, -.3, -.1, -.4, 1.2, .2, -.05, .15, .55)

    @Test fun kelvinIsOnTheKnownCurve() {
        val (x, y) = WhiteBalance.kelvinToXy(6504)
        assertEquals(.3127, x, .002); assertEquals(.329, y, .003)
        val (xa, ya) = WhiteBalance.kelvinToXy(2856)
        assertEquals(.4476, xa, .003); assertEquals(.4074, ya, .003)
    }

    @Test fun gainsMoveSmoothlyFromBlueToRed() {
        val g = (2000..10000 step 100).map { WhiteBalance.gains(xyzToCam, it) }
        val ratio = g.map { it[0] / it[2] }
        assertTrue(ratio.zipWithNext().all { (a, b) -> b >= a * .999f && b / a < 1.2f })
        assertTrue(g.all { it.min() == 1f })
    }

    // --- lenses ---
    private fun src(id: String, mm: Float, phys: String? = null, min: Float = 1f, max: Float = 10f) =
        LensSource(id, phys, mm, max, min)

    @Test fun threeSeparateLenses() {
        val main = src("0", 24f)
        val l = Lenses.build(listOf(main, src("2", 13f), src("3", 75f)), main)
        assertEquals(listOf(".5", "1", "3.1"), l.map { it.label })
        assertEquals("0", Lenses.pick(l, 2.9f).source.cameraId)
        assertEquals("3", Lenses.pick(l, 3.125f).source.cameraId)
        assertEquals("2", Lenses.pick(l, .7f).source.cameraId)
        val stops = Lenses.zoomStops(l)
        l.forEach { assertTrue(it.factor in stops) }
        assertTrue(stops.zipWithNext().all { (a, b) -> b > a })
        assertEquals(30f, stops.last(), .1f)
    }

    @Test fun separateIdBeatsPhysicalAndZoomFillsGaps() {
        val main = src("0", 24f, min = .6f, max = 30f)
        val l = Lenses.build(listOf(main, src("0", 13f, "5"), src("2", 13f)), main)
        assertEquals("2", l.first().source.cameraId); assertNull(l.first().source.physicalId)
        val alone = Lenses.build(listOf(main), main)
        assertEquals(listOf(".6", "1", "3"), alone.map { it.label })
        assertEquals(30f, alone.last().maxFactor, .1f)
    }

    // --- focus and level ---
    @Test fun focusLabels() {
        assertEquals("∞", Focus.label(Focus.diopters(0f, 10f)))
        assertEquals("10 cm", Focus.label(Focus.diopters(1f, 10f)))
        assertEquals("2.0 m", Focus.label(.5f))
    }

    @Test fun levelFollowsThePhone() {
        val up = Level.from(0f, 9.81f, 0f, Attitude())
        assertTrue(up.level); assertEquals(0, up.orientation)
        val left = Level.from(9.81f, 0f, 0f, up)
        assertEquals(270, left.orientation); assertTrue(left.level && left.landscape)
        val tilt = Level.from(-9.81f * sin(Math.toRadians(5.0)).toFloat(), 9.77f, 0f, up)
        assertEquals(5f, tilt.roll, .1f); assertFalse(tilt.level)
        val down = Level.from(0f, 9.0f, 3.9f, up)
        assertTrue(down.pitch < -20)
        assertEquals(270, Level.from(0f, .1f, 9.8f, left).orientation) // flat: keep orientation
    }

    @Test fun tapLandsOnTheSameThingInThePhoto() {
        fun near(a: Pt, x: Float, y: Float) { assertEquals(x, a.x, .01f); assertEquals(y, a.y, .01f) }
        near(tapInPhoto(Pt(.2f, .3f), 0, .75f), .2f, .3f)
        // Turned clockwise: the phone's top edge is now on the right, and its left edge on top.
        near(tapInPhoto(Pt(0f, 0f), 90, 4 / 3f), 1f, 0f)
        near(tapInPhoto(Pt(0f, 0f), 270, 4 / 3f), 0f, 1f)
        near(tapInPhoto(Pt(.2f, .3f), 180, .75f), .8f, .7f)
        // A square crop cuts the top and bottom of an upright photo.
        near(tapInPhoto(Pt(.5f, .125f), 0, 1f), .5f, 0f)
        near(tapInPhoto(Pt(.5f, .5f), 0, 1f), .5f, .5f)
    }
}
