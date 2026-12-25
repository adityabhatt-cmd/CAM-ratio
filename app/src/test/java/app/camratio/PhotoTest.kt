package app.camratio

import app.camratio.photo.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

class PhotoTest {
    private val w = 640
    private val h = 480

    /** A scene with texture, gradients and hard edges, in linear light. x,y may be shifted for camera shake. */
    private fun scene(x: Double, y: Double): Double {
        val base = .12 + .25 * (x / w)
        val texture = .05 * sin(x * .35) * sin(y * .29) + .03 * sin((x + y) * .9)
        val block = if (((x / 80).toInt() + (y / 60).toInt()) % 2 == 0) .08 else 0.0
        val window = if (x in 420.0..560.0 && y in 80.0..220.0) 1.1 + .5 * sin(x * .3) else 0.0
        return base + texture + block + window
    }

    private fun shoot(dx: Int, dy: Int, exposure: Double, noise: Double, r: Random, mover: Int? = null): Yuv {
        val f = Yuv(w, h)
        for (y in 0 until h) for (x in 0 until w) {
            var v = scene((x + dx).toDouble(), (y + dy).toDouble())
            if (mover != null && x in mover until mover + 50 && y in 300 until 400) v = .02
            val g = (v * exposure).coerceIn(0.0, 1.0).pow(1 / 2.2) * 255 + r.nextGaussian() * noise
            f.y[y * w + x] = g.coerceIn(0.0, 255.0).toInt().toByte()
        }
        f.vu.fill(128.toByte())
        return f
    }

    private fun error(a: (Int) -> Double, b: Yuv, area: (Int, Int) -> Boolean = { _, _ -> true }): Double {
        var s = 0.0
        var n = 0
        for (y in 16 until h - 16) for (x in 16 until w - 16) if (area(x, y)) {
            val d = a(y * w + x) - (b.y[y * w + x].toInt() and 255)
            s += d * d; n++
        }
        return 10 * log10(255 * 255 / (s / n))
    }

    @Test fun mergingAShakyBurstRemovesNoise() {
        val r = Random(1)
        val clean = shoot(0, 0, 1.0, 0.0, r)
        val first = shoot(0, 0, 1.0, 9.0, r)
        val m = BurstMerger(first)
        repeat(7) { m.add(shoot(r.nextInt(41) - 20, r.nextInt(41) - 20, 1.0, 9.0, r)) }
        val luma = m.luma()
        val before = error({ (first.y[it].toInt() and 255).toDouble() }, clean)
        val after = error({ luma[it].code / 100.0 }, clean)
        println("merge: $before dB -> $after dB, noise ${m.noise.toList()}")
        assertTrue("only $before to $after", after > before + 6)
    }

    @Test fun aMovingObjectLeavesNoGhost() {
        val r = Random(2)
        val clean = shoot(0, 0, 1.0, 0.0, r, mover = 100)
        val m = BurstMerger(shoot(0, 0, 1.0, 5.0, r, mover = 100))
        for (i in 1..7) m.add(shoot(i, -i, 1.0, 5.0, r, mover = 100 + i * 22))
        val luma = m.luma()
        val moved = error({ luma[it].code / 100.0 }, clean) { x, y -> x in 60..330 && y in 290..410 }
        println("ghost area: $moved dB")
        assertTrue("ghosting: $moved dB", moved > 31)
    }

    @Test fun theDarkFrameBringsBackAWashedOutWindow() {
        val r = Random(3)
        val out = BurstPhoto.develop(5, 4, 2f, Finishing.DAY, w, h) { i, f ->
            val s = if (i < 4) shoot(i * 2, i, 1.0, 3.0, r) else shoot(-5, 3, .25, 3.0, r)
            s.y.copyInto(f.y); s.vu.copyInto(f.vu)
        }
        fun spread(f: Yuv): Int {
            val v = (90 until 210).flatMap { y -> (430 until 550).map { f.y[y * w + it].toInt() and 255 } }.sorted()
            return v[v.size * 9 / 10] - v[v.size / 10]
        }
        val single = spread(shoot(0, 0, 1.0, 0.0, r))
        println("window detail: $single -> ${spread(out)}")
        assertTrue(single < 30 && spread(out) > single + 12)
        val mean = out.y.map { it.toInt() and 255 }.average()
        assertTrue("$mean", mean in 90.0..200.0)
    }

    @Test fun whiteStaysWhiteAndBrightYellowStaysYellow() {
        val w = 320
        val h = 256
        // Left: washed-out white with a slight pink cast. Right: strong bright yellow.
        val out = BurstPhoto.develop(2, 2, 0f, Finishing.DAY, w, h) { _, f ->
            for (i in f.y.indices) f.y[i] = (if (i % w < w / 2) 254 else 238).toByte()
            for (i in f.vu.indices) f.vu[i] = (if (i % w < w / 2) 134 else if (i % 2 == 0) 140 else 60).toByte()
        }
        fun y(x: Int) = out.y[128 * w + x].toInt() and 255
        fun c(x: Int) = out.vu[64 * w + x].toInt() and 255
        assertTrue("white ${y(60)}", y(60) >= 248)
        assertEquals(128.0, c(60).toDouble(), 1.0)
        assertTrue("yellow ${c(261)}", c(261) < 90)
    }
}
