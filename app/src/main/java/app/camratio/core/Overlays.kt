package app.camratio.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class Pt(val x: Float, val y: Float)
data class Seg(val a: Pt, val b: Pt)

/** Everything needed to draw one overlay, in frame pixels with (0,0) at the frame's top left. */
data class OverlayGeometry(
    val lines: List<Seg> = emptyList(),
    val curve: List<Pt> = emptyList(),
    /** Construction lines, drawn fainter than the overlay itself. */
    val guides: List<Seg> = emptyList(),
    /** Points where the composition puts its emphasis. */
    val focal: List<Pt> = emptyList(),
    /** Radius of the centre reticle, 0 when there is none. */
    val reticle: Float = 0f,
)

enum class OverlayType(val label: String, val flips: Int = 1) {
    NONE("None"),
    THIRDS("Thirds"),
    PHI("Phi grid"),
    SPIRAL("Spiral", 4),
    TRIANGLES("Triangles", 2),
    DIAGONAL("Diagonal"),
    CENTER("Centre"),
    SYMMETRY("Symmetry"),
    FIFTHS("Fifths"),
}

object Overlays {
    val PHI: Double = (1 + sqrt(5.0)) / 2

    /** [flip] cycles 0 until [OverlayType.flips]: bit 0 mirrors horizontally, bit 1 vertically. */
    fun build(type: OverlayType, w: Float, h: Float, flip: Int = 0): OverlayGeometry = when (type) {
        OverlayType.NONE -> OverlayGeometry()
        OverlayType.THIRDS -> grid(w, h, listOf(1f / 3, 2f / 3))
        OverlayType.PHI -> {
            // 1 : 1.618 : 1 means the bands are 1, phi and 1 parts wide.
            val a = (1 / (2 + PHI)).toFloat()
            grid(w, h, listOf(a, 1 - a))
        }
        OverlayType.FIFTHS -> grid(w, h, listOf(.2f, .4f, .6f, .8f))
        OverlayType.SPIRAL -> spiral(w, h, flip)
        OverlayType.TRIANGLES -> triangles(w, h, flip and 1 == 1)
        OverlayType.DIAGONAL -> OverlayGeometry(diagonals(w, h), focal = listOf(Pt(w / 2, h / 2)))
        OverlayType.CENTER -> OverlayGeometry(
            lines = listOf(Seg(Pt(w / 2, 0f), Pt(w / 2, h)), Seg(Pt(0f, h / 2), Pt(w, h / 2))),
            focal = listOf(Pt(w / 2, h / 2)),
            reticle = minOf(w, h) * .06f,
        )
        OverlayType.SYMMETRY -> symmetry(w, h)
    }

    private fun grid(w: Float, h: Float, at: List<Float>) = OverlayGeometry(
        lines = at.map { Seg(Pt(it * w, 0f), Pt(it * w, h)) } + at.map { Seg(Pt(0f, it * h), Pt(w, it * h)) },
        focal = at.flatMap { x -> at.map { y -> Pt(x * w, y * h) } },
    )

    private fun diagonals(w: Float, h: Float) =
        listOf(Seg(Pt(0f, 0f), Pt(w, h)), Seg(Pt(w, 0f), Pt(0f, h)))

    /** Foot of the perpendicular dropped from [p] onto the line through [s]. */
    fun foot(p: Pt, s: Seg): Pt {
        val dx = s.b.x - s.a.x
        val dy = s.b.y - s.a.y
        val t = ((p.x - s.a.x) * dx + (p.y - s.a.y) * dy) / (dx * dx + dy * dy)
        return Pt(s.a.x + t * dx, s.a.y + t * dy)
    }

    private fun triangles(w: Float, h: Float, flipped: Boolean): OverlayGeometry {
        val (main, other) = diagonals(w, h).let { if (flipped) it[0] to it[1] else it[1] to it[0] }
        val f1 = foot(other.a, main)
        val f2 = foot(other.b, main)
        return OverlayGeometry(listOf(main, Seg(other.a, f1), Seg(other.b, f2)), focal = listOf(f1, f2))
    }

    /** Main diagonals plus the four reciprocals, each at a right angle to a diagonal and run to the frame edge. */
    private fun symmetry(w: Float, h: Float): OverlayGeometry {
        val (d1, d2) = diagonals(w, h)
        val reciprocals = listOf(d1.a to d2, d1.b to d2, d2.a to d1, d2.b to d1)
        val feet = reciprocals.map { (corner, diagonal) -> foot(corner, diagonal) }
        val lines = reciprocals.mapIndexed { i, (corner, _) -> Seg(corner, toEdge(corner, feet[i], w, h)) }
        return OverlayGeometry(listOf(d1, d2) + lines, focal = feet + Pt(w / 2, h / 2))
    }

    private fun toEdge(from: Pt, through: Pt, w: Float, h: Float): Pt {
        val dx = through.x - from.x
        val dy = through.y - from.y
        val tx = if (abs(dx) < 1e-6f) Float.MAX_VALUE else ((if (dx > 0) w else 0f) - from.x) / dx
        val ty = if (abs(dy) < 1e-6f) Float.MAX_VALUE else ((if (dy > 0) h else 0f) - from.y) / dy
        val t = minOf(tx, ty)
        return Pt((from.x + t * dx).coerceIn(0f, w), (from.y + t * dy).coerceIn(0f, h))
    }

    /** Pole of the spiral in a golden rectangle that is phi wide and 1 high. */
    val pole = Pt(((5 + 3 * sqrt(5.0)) / 10).toFloat(), ((5 - sqrt(5.0)) / 10).toFloat())

    /**
     * r = a * phi^(-2t/pi): shrinks by phi every quarter turn, starting at the rectangle's corner.
     * It is a real logarithmic spiral, not the usual chain of quarter circles.
     */
    fun unitSpiral(turns: Double = 3.0, steps: Int = 360): List<Pt> {
        val r0 = hypot(pole.x, pole.y).toDouble()
        val a0 = atan2(-pole.y, -pole.x).toDouble()
        return (0..steps).map {
            val t = it.toDouble() / steps * turns * 2 * PI
            val r = r0 * PHI.pow(-t / (PI / 2))
            Pt((pole.x + r * cos(a0 - t)).toFloat(), (pole.y + r * sin(a0 - t)).toFloat())
        }
    }

    /** Lines that cut the golden rectangle into its nested squares. */
    private fun unitSquares(count: Int = 7): List<Seg> {
        var l = 0.0
        var b = 0.0
        var r = PHI
        var t = 1.0
        val out = ArrayList<Seg>()
        fun seg(x1: Double, y1: Double, x2: Double, y2: Double) =
            out.add(Seg(Pt(x1.toFloat(), y1.toFloat()), Pt(x2.toFloat(), y2.toFloat())))
        repeat(count) {
            when (it % 4) {
                0 -> { l += t - b; seg(l, b, l, t) }
                1 -> { t -= r - l; seg(l, t, r, t) }
                2 -> { r -= t - b; seg(r, b, r, t) }
                else -> { b += r - l; seg(l, b, r, b) }
            }
        }
        return out
    }

    private fun spiral(w: Float, h: Float, flip: Int): OverlayGeometry {
        val tall = h > w
        fun map(p: Pt): Pt {
            // Long side of the golden rectangle follows the long side of the frame.
            var x = if (tall) p.y else p.x / PHI.toFloat()
            var y = if (tall) p.x / PHI.toFloat() else p.y
            if (flip and 1 == 1) x = 1 - x
            if (flip and 2 == 2) y = 1 - y
            return Pt(x * w, y * h)
        }
        return OverlayGeometry(
            curve = unitSpiral().map(::map),
            guides = unitSquares().map { Seg(map(it.a), map(it.b)) },
            focal = listOf(map(pole)),
        )
    }
}
