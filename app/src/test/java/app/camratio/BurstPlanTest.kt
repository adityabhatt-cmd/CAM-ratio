package app.camratio

import app.camratio.core.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.log2

class BurstPlanTest {
    private fun scene(iso: Int, ns: Long, washed: Float = 0f, offset: Float = 0f, steady: Boolean = false, manual: Boolean = true, max: Int = 12) =
        BurstPlans.Scene(iso, ns, washed, offset, steady, 50, 6400, Exposure.SEC / 12000, Exposure.SEC, manual, max)
    private fun light(f: FramePlan) = f.iso!!.toDouble() * f.ns!!

    @Test fun daylightKeepsTheMeteredExposure() {
        val p = BurstPlans.auto(scene(50, Exposure.SEC / 1000))
        assertEquals(5, p.frames.size); assertEquals(5, p.normal)
        assertEquals(50.0 * Exposure.SEC / 1000, light(p.frames[0]), 1.0)
    }

    @Test fun washedOutScenesGetOneDarkFrame() {
        val p = BurstPlans.auto(scene(200, Exposure.SEC / 500, washed = .05f))
        assertEquals(p.normal + 1, p.frames.size)
        assertEquals(p.darkStops.toDouble(), log2(light(p.frames[0]) / light(p.frames.last())), .1)
        assertTrue(p.darkStops > 2)
    }

    @Test fun nightUsesLongerFramesOnlyWhenSteady() {
        val hand = BurstPlans.night(scene(3200, Exposure.SEC / 15, offset = -1.5f))
        val rest = BurstPlans.night(scene(3200, Exposure.SEC / 15, offset = -1.5f, steady = true))
        assertEquals(Exposure.SEC / 8, hand.frames[0].ns); assertEquals(Exposure.SEC / 2, rest.frames[0].ns)
        assertTrue(rest.frames[0].iso!! < hand.frames[0].iso!!)
        assertTrue(light(hand.frames[0]) > 3200.0 * Exposure.SEC / 15 * 1.8)
        assertTrue(hand.totalNs < 2 * Exposure.SEC)
    }

    @Test fun nightInDaylightIsNotWashedOut() {
        val p = BurstPlans.night(scene(50, Exposure.SEC / 1000))
        assertEquals(50.0 * Exposure.SEC / 1000, light(p.frames[0]), 100.0)
    }

    @Test fun basicPhonesGetAPlainBurst() {
        val p = BurstPlans.auto(scene(100, Exposure.SEC / 100, washed = .2f, manual = false, max = 4))
        assertEquals(4, p.frames.size); assertEquals(4, p.normal); assertNull(p.frames[0].iso)
    }
}
