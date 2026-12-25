package app.camratio.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object Ink {
    val black = Color(0xFF0A0B0D)
    val panel = Color(0xFF17191D)
    val line = Color(0xFF2B2E35)
    val dim = Color(0xFF9197A3)
    val text = Color(0xFFF1F2F4)
    val amber = Color(0xFFFFB52E)
    val green = Color(0xFF3DDC84)
    val red = Color(0xFFFF4D42)
}

/** Current turn of icons and labels, in degrees, so they stay upright when the phone is held sideways. */
val LocalTurn = compositionLocalOf { { 0f } }

@Composable
fun Modifier.upright(): Modifier {
    val turn = LocalTurn.current
    return graphicsLayer { rotationZ = turn() }
}

@Composable
fun Label(
    text: String, modifier: Modifier = Modifier, color: Color = Ink.text, size: TextUnit = 12.sp,
    weight: FontWeight = FontWeight.Medium, maxLines: Int = 1, align: TextAlign? = null,
) = Text(
    text, modifier, color = color, fontSize = size, fontWeight = weight, maxLines = maxLines, textAlign = align,
    style = TextStyle(fontFeatureSettings = "tnum", lineHeight = size * 1.25f),
)

@Composable
fun Modifier.press(enabled: Boolean = true, onClick: () -> Unit): Modifier =
    clickable(remember { MutableInteractionSource() }, indication = null, enabled = enabled, onClick = onClick)

@Composable
fun Chip(
    text: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit,
) = Box(
    modifier.clip(RoundedCornerShape(8.dp)).background(if (on) Ink.amber else Ink.panel)
        .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
    Alignment.Center,
) { Label(text, color = if (on) Ink.black else Ink.text) }

@Composable
fun Centered(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) =
    Box(modifier, Alignment.Center, content = content)

class Haptics(private val view: View, private val enabled: () -> Boolean) {
    fun tick() = play(if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.CLOCK_TICK)
    fun click() = play(HapticFeedbackConstants.CONTEXT_CLICK)
    fun confirm() = play(HapticFeedbackConstants.CONFIRM)
    private fun play(kind: Int) {
        if (enabled()) view.performHapticFeedback(kind)
    }
}
