package app.camratio.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** One frame of a burst. Null values leave exposure to the phone. */
data class FramePlan(val iso: Int?, val ns: Long?)

/** The frames to take for one photo: [normal] equal ones, then darker ones for the highlights. */
data class BurstPlan(val frames: List<FramePlan>, val normal: Int, val darkStops: Float) {
    val totalNs get() = frames.sumOf { it.ns ?: 33_000_000L }
}

object BurstPlans {
    private const val DARK = 2.3f

    /** What the phone measured and can do. */
    data class Scene(
        val iso: Int, val ns: Long,
        /** Share of the picture that is pure white, 0..1. */
        val washedOut: Float,
        /** How far the preview is from a normal brightness, in stops. Below 0 when even auto cannot keep up. */
        val offset: Float,
        /** On a tripod or resting on something. */
        val steady: Boolean,
        val isoMin: Int, val isoMax: Int, val nsMin: Long, val nsMax: Long,
        val manual: Boolean, val maxFrames: Int,
    )

    fun auto(s: Scene): BurstPlan {
        if (!s.manual || s.iso <= 0 || s.ns <= 0) return simple(min(6, s.maxFrames))
        val light = s.iso.toDouble() * s.ns
        // Hand shake blurs long frames, and merging can fix noise but not blur. So prefer short ones.
        val ns = min(s.ns, if (s.steady) Exposure.SEC / 15 else Exposure.SEC / 30)
        val iso = (light / ns).toInt().coerceIn(s.isoMin, max(s.iso, min(s.isoMax, 6400)))
        val wanted = if (iso > 1600) 9 else if (iso > 400) 7 else 5
        return build(s, iso, ns, wanted)
    }

    fun night(s: Scene): BurstPlan {
        if (!s.manual || s.iso <= 0 || s.ns <= 0) return simple(s.maxFrames)
        val lift = (-s.offset - .3f).coerceIn(0f, 2f)
        val light = s.iso.toDouble() * s.ns * 2.0.pow(lift.toDouble())
        var ns = min(if (s.steady) Exposure.SEC / 2 else Exposure.SEC / 8, s.nsMax)
        var iso = (light / ns).toInt()
        if (iso < s.isoMin) { // bright place: night mode must not wash it out
            iso = s.isoMin
            ns = (light / iso).toLong().coerceIn(s.nsMin, ns)
        }
        return build(s, iso.coerceAtMost(s.isoMax), ns, if (s.steady) 8 else 11)
    }

    private fun build(s: Scene, iso: Int, ns: Long, wanted: Int): BurstPlan {
        val dark = if (s.washedOut > .003f && s.maxFrames >= 4) 1 else 0
        val normal = min(wanted, s.maxFrames - dark)
        val frames = MutableList(normal) { FramePlan(iso, ns) }
        var stops = 0f
        if (dark > 0) {
            // Darker by a shorter time first, then by a lower ISO when time runs out.
            val cut = 2.0.pow(DARK.toDouble())
            val t = (ns / cut).toLong().coerceIn(s.nsMin, ns)
            val left = cut / (ns.toDouble() / t)
            val i = (iso / left).toInt().coerceIn(s.isoMin, iso)
            stops = (Math.log(iso.toDouble() * ns / (i.toDouble() * t)) / Math.log(2.0)).toFloat()
            if (stops > .7f) frames += FramePlan(i, t)
        }
        return BurstPlan(frames, normal, stops)
    }

    private fun simple(n: Int) = BurstPlan(List(max(1, n)) { FramePlan(null, null) }, max(1, n), 0f)
}
