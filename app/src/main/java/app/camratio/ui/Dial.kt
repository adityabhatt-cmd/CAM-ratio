package app.camratio.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * A ruler that scrolls under a fixed marker, like the dial on a camera body. It ticks at every
 * step, keeps rolling when flicked and always settles on a step.
 */
@Composable
fun Dial(
    count: Int,
    index: Int,
    label: (Int) -> String,
    major: (Int) -> Boolean,
    onIndex: (Int) -> Unit,
    haptics: Haptics,
    name: String,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    spacing: Dp = 13.dp,
) {
    val at = remember { Animatable(index.toFloat()) }
    val scope = rememberCoroutineScope()
    var held by remember { mutableStateOf(false) }
    var reported by remember { mutableStateOf(index) }
    var motion by remember { mutableStateOf<Job?>(null) }
    val send by rememberUpdatedState(onIndex)
    val last by rememberUpdatedState(count - 1)
    val measurer = rememberTextMeasurer()

    // Follow changes from outside, such as auto exposure, but never fight the finger.
    LaunchedEffect(index, count) {
        if (!held && index != reported) {
            reported = index
            at.animateTo(index.toFloat(), spring(stiffness = 600f))
        }
    }

    fun report(v: Float) {
        val i = v.roundToInt().coerceIn(0, last)
        if (i != reported) {
            reported = i
            haptics.tick()
            send(i)
        }
    }

    Canvas(
        modifier
            .semantics { contentDescription = name; stateDescription = label(index) }
            .pointerInput(Unit) {
                val step = spacing.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    motion?.cancel()
                    val speed = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                    var past = 0f
                    val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { c, over ->
                        c.consume()
                        past = over // a quick swipe can cover most of its distance in this first move
                    }
                    if (drag == null) {
                        motion = scope.launch { at.animateTo(at.value.roundToInt().toFloat()) }
                        return@awaitEachGesture
                    }
                    held = true
                    speed.addPosition(drag.uptimeMillis, drag.position)
                    var v = (at.value - past / step).coerceIn(0f, last.toFloat())
                    report(v)
                    horizontalDrag(drag.id) { c ->
                        speed.addPosition(c.uptimeMillis, c.position)
                        v = (v - c.positionChange().x / step).coerceIn(0f, last.toFloat())
                        c.consume()
                        report(v)
                        val now = v
                        scope.launch { at.snapTo(now) }
                    }
                    val fling = -speed.calculateVelocity().x / step
                    motion = scope.launch {
                        try {
                            at.updateBounds(0f, last.toFloat())
                            at.snapTo(v)
                            at.animateDecay(fling, exponentialDecay(frictionMultiplier = 2.2f)) { report(value) }
                            at.animateTo(at.value.roundToInt().toFloat(), spring(stiffness = 500f)) { report(value) }
                        } finally {
                            held = false
                        }
                    }
                }
            },
    ) {
        val step = spacing.toPx()
        val mid = size.width / 2
        val pos = at.value
        val reach = (mid / step).toInt() + 3
        val centre = floor(pos).toInt()
        for (i in (centre - reach)..(centre + reach)) {
            if (i !in 0 until count) continue
            val x = mid + (i - pos) * step
            val fade = (1 - abs(x - mid) / mid).coerceIn(0f, 1f)
            val big = major(i)
            val tall = if (big) 16.dp.toPx() else 9.dp.toPx()
            val base = if (active) Ink.text else Ink.dim
            drawLine(
                base.copy(alpha = fade * if (big) .95f else .45f), Offset(x, size.height - 6.dp.toPx() - tall),
                Offset(x, size.height - 6.dp.toPx()), if (big) 1.5.dp.toPx() else 1.dp.toPx(),
            )
            if (big && abs(x - mid) > 44.dp.toPx()) {
                val t = measurer.measure(label(i), TextStyle(fontSize = 10.sp, color = Color.White, fontFeatureSettings = "tnum"))
                drawText(t, Ink.dim, Offset(x - t.size.width / 2, size.height - 27.dp.toPx() - t.size.height), alpha = fade)
            }
        }
        val accent = if (active) Ink.amber else Ink.dim
        val t = measurer.measure(
            label(index.coerceIn(0, (count - 1).coerceAtLeast(0))),
            TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
        )
        drawText(t, accent, Offset(mid - t.size.width / 2, size.height - 27.dp.toPx() - t.size.height))
        drawLine(accent, Offset(mid, size.height - 26.dp.toPx()), Offset(mid, size.height - 2.dp.toPx()), 2.dp.toPx())
    }
}
