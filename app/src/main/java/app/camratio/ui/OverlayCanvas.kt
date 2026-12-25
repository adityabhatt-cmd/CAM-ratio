package app.camratio.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import app.camratio.Look
import app.camratio.core.Attitude
import app.camratio.core.Box
import app.camratio.core.Frame
import app.camratio.core.OverlayGeometry
import app.camratio.core.OverlayType
import app.camratio.core.Overlays
import kotlin.math.abs

val LINE_COLORS = listOf(
    "White" to Color.White, "Black" to Color.Black, "Gold" to Color(0xFFFFC94D),
    "Cyan" to Color(0xFF35E6FF), "Red" to Color(0xFFFF3B30),
)

/** Darkens everything outside the frame and draws the composition overlay exactly inside it. */
@Composable
fun FrameOverlay(ratio: Float, look: Look, showLines: Boolean, modifier: Modifier = Modifier) =
    Canvas(modifier.clipToBounds()) {
        val f = Frame.fit(size.width, size.height, ratio)
        mask(f)
        if (!showLines) return@Canvas
        val geometry = Overlays.build(look.overlay, f.width, f.height, look.flip)
        clipRect(f.left, f.top, f.right, f.bottom) {
            translate(f.left, f.top) {
                overlay(geometry, LINE_COLORS[look.color].second, look.opacity, if (look.thick) 2f else 1f, look.dots)
            }
        }
    }

private fun DrawScope.mask(f: Box) {
    val c = Color.Black.copy(alpha = .82f)
    if (f.top > .5f) {
        drawRect(c, Offset.Zero, Size(size.width, f.top))
        drawRect(c, Offset(0f, f.bottom), Size(size.width, size.height - f.bottom))
    }
    if (f.left > .5f) {
        drawRect(c, Offset.Zero, Size(f.left, size.height))
        drawRect(c, Offset(f.right, 0f), Size(size.width - f.right, size.height))
    }
}

/** Every line is drawn twice: a soft contrasting edge first, so it stays visible on any background. */
fun DrawScope.overlay(g: OverlayGeometry, color: Color, opacity: Float, px: Float, dots: Boolean) {
    val edge = (if (color == Color.Black) Color.White else Color.Black).copy(alpha = opacity * .38f)
    val main = color.copy(alpha = opacity)
    val curve = if (g.curve.isEmpty()) null else Path().apply {
        moveTo(g.curve[0].x, g.curve[0].y)
        for (p in g.curve) lineTo(p.x, p.y)
    }
    for (pass in 0..1) {
        val c = if (pass == 0) edge else main
        val w = if (pass == 0) px + 2f else px
        for (s in g.guides) drawLine(c.copy(alpha = c.alpha * .45f), Offset(s.a.x, s.a.y), Offset(s.b.x, s.b.y), w)
        for (s in g.lines) drawLine(c, Offset(s.a.x, s.a.y), Offset(s.b.x, s.b.y), w)
        curve?.let { drawPath(it, c, style = Stroke(w, join = StrokeJoin.Round)) }
        if (g.reticle > 0) {
            val o = Offset(g.focal[0].x, g.focal[0].y)
            drawCircle(c, g.reticle, o, style = Stroke(w))
            drawCircle(c, g.reticle / 3, o, style = Stroke(w))
        }
        if (dots) for (p in g.focal) drawCircle(c, (if (pass == 0) 4.dp else 3.dp).toPx(), Offset(p.x, p.y))
    }
}

/** The small picture of an overlay on its carousel button, drawn by the same code as the real one. */
@Composable
fun OverlayThumb(type: OverlayType, flip: Int, color: Color, modifier: Modifier = Modifier) = Canvas(modifier) {
    val g = Overlays.build(type, size.width, size.height, flip)
    drawRect(color.copy(alpha = .5f), style = Stroke(1.dp.toPx()))
    clipRect {
        for (s in g.guides) drawLine(color.copy(alpha = .3f), Offset(s.a.x, s.a.y), Offset(s.b.x, s.b.y), 1.dp.toPx())
        for (s in g.lines) drawLine(color, Offset(s.a.x, s.a.y), Offset(s.b.x, s.b.y), 1.dp.toPx())
        if (g.curve.isNotEmpty()) drawPath(
            Path().apply { moveTo(g.curve[0].x, g.curve[0].y); g.curve.forEach { lineTo(it.x, it.y) } },
            color, style = Stroke(1.3.dp.toPx()),
        )
        if (g.reticle > 0) drawCircle(color, size.minDimension * .16f, style = Stroke(1.dp.toPx()))
    }
}

/** Horizon line for roll, sliding ticks for pitch. Each turns green on its own when level. */
@Composable
fun SpiritLevel(attitude: Attitude, modifier: Modifier = Modifier) {
    val turn = LocalTurn.current
    Canvas(modifier) {
        val o = center
        val long = 62.dp.toPx()
        val gap = 20.dp.toPx()
        val w = 2.dp.toPx()
        val shade = Color.Black.copy(alpha = .4f)
        fun line(c: Color, a: Offset, b: Offset) {
            drawLine(shade, a, b, w * 2)
            drawLine(c, a, b, w)
        }
        val overhead = abs(attitude.pitch) > 70
        val base = turn()
        drawContext.canvas.save()
        drawContext.transform.rotate(base, o)
        if (overhead) {
            // Pointing straight down: a ring to fill for flat-lay shots.
            val off = (90 - abs(attitude.pitch))
            val flat = off < 1f
            drawCircle(if (flat) Ink.green else Color.White, gap, o, style = Stroke(w))
            drawCircle(if (flat) Ink.green else Ink.amber, 4.dp.toPx(), o + Offset(0f, off * 4.dp.toPx()))
        } else {
            val fixed = Color.White.copy(alpha = .7f)
            line(if (attitude.levelRoll) Ink.green else fixed, o - Offset(long + 14.dp.toPx(), 0f), o - Offset(long + 2.dp.toPx(), 0f))
            line(if (attitude.levelRoll) Ink.green else fixed, o + Offset(long + 2.dp.toPx(), 0f), o + Offset(long + 14.dp.toPx(), 0f))
            // Pitch: 1 degree is 3 dp, limited so it stays near the centre.
            val slide = attitude.pitch.coerceIn(-14f, 14f) * 3.dp.toPx()
            val pc = if (attitude.levelPitch) Ink.green else lerp(Ink.amber, Color.White, .3f)
            line(pc, o + Offset(-9.dp.toPx(), slide), o + Offset(9.dp.toPx(), slide))
            drawContext.transform.rotate(-attitude.roll, o)
            val rc = if (attitude.levelRoll) Ink.green else Ink.amber
            line(rc, o - Offset(long, 0f), o - Offset(gap, 0f))
            line(rc, o + Offset(gap, 0f), o + Offset(long, 0f))
        }
        drawContext.canvas.restore()
    }
}

@Composable
fun Histogram(r: IntArray, g: IntArray, b: IntArray, y: IntArray, modifier: Modifier = Modifier) = Canvas(modifier) {
    // Ignore the end bins when scaling, so clipped areas do not flatten the rest.
    val inner = 1 until y.size - 1
    val top = maxOf(inner.maxOf { r[it] }, inner.maxOf { g[it] }, inner.maxOf { b[it] }, inner.maxOf { y[it] }, 1)
    fun curve(v: IntArray, close: Boolean) = Path().apply {
        moveTo(0f, size.height)
        v.forEachIndexed { i, n ->
            lineTo(i * size.width / (v.size - 1), size.height * (1 - (n.toFloat() / top).coerceAtMost(1f)))
        }
        lineTo(size.width, size.height)
        if (close) close()
    }
    drawPath(curve(y, true), Color.White.copy(alpha = .28f))
    for ((v, c) in listOf(r to Color(0xFFFF5A50), g to Color(0xFF4BE07C), b to Color(0xFF5AA2FF))) {
        drawPath(curve(v, false), c, style = Stroke(1.dp.toPx()))
    }
    val total = y.sum().coerceAtLeast(1)
    // Small warning marks when more than 0.5% of the picture is pure black or pure white.
    if (y.first() > total / 200) drawCircle(Color(0xFF5AA2FF), 2.5.dp.toPx(), Offset(4.dp.toPx(), 4.dp.toPx()))
    if (y.last() > total / 200) drawCircle(Ink.red, 2.5.dp.toPx(), Offset(size.width - 4.dp.toPx(), 4.dp.toPx()))
}
