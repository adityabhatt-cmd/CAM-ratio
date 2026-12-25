package app.camratio.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.camratio.CameraModel
import kotlin.math.roundToInt

/** Settings that are changed rarely. The panel leaves most of the picture visible, so changes show live. */
@Composable
fun ToolsPanel(m: CameraModel, h: Haptics, onClose: () -> Unit) = Box(Modifier.fillMaxSize().press(onClick = onClose)) {
    var tab by rememberSaveable { mutableStateOf(0) }
    Column(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = 400.dp)
            .clip(RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)).background(Ink.panel).press {}
            .padding(horizontal = 18.dp, vertical = 12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                listOf("Overlay", "Assist", "This phone").forEachIndexed { i, t ->
                    Label(
                        t, Modifier.press { h.click(); tab = i }.padding(vertical = 10.dp),
                        color = if (tab == i) Ink.amber else Ink.dim, size = 15.sp, weight = FontWeight.SemiBold,
                    )
                }
            }
            Label("Done", Modifier.press(onClick = onClose).padding(10.dp), size = 15.sp)
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            when (tab) {
                0 -> OverlayTab(m, h)
                1 -> AssistTab(m, h)
                else -> PhoneTab(m)
            }
        }
    }
}

@Composable
private fun OverlayTab(m: CameraModel, h: Haptics) {
    val l = m.look
    Slide("Opacity", "${(l.opacity * 100).roundToInt()}%", l.opacity, .1f..1f, 17) { h.tick(); m.restyle(l.copy(opacity = it)) }
    Line("Colour") {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LINE_COLORS.forEachIndexed { i, (name, c) -> Swatch(name, c, l.color == i) { h.click(); m.restyle(l.copy(color = i)) } }
        }
    }
    Line("Line thickness") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Pick("1 px", !l.thick) { h.click(); m.restyle(l.copy(thick = false)) }
            Pick("2 px", l.thick) { h.click(); m.restyle(l.copy(thick = true)) }
        }
    }
    Toggle("Focal point dots", l.dots) { h.click(); m.restyle(l.copy(dots = it)) }
}

@Composable
private fun AssistTab(m: CameraModel, h: Haptics) {
    val l = m.look
    Toggle("Histogram", l.histogram, "Drag to move, tap to shrink") { h.click(); m.restyle(l.copy(histogram = it)) }
    Toggle("Level", l.level, "Turns green when straight") { h.click(); m.restyle(l.copy(level = it)) }
    Toggle("Zebra stripes", l.zebra, "Marks areas that are too bright") { h.click(); m.restyle(l.copy(zebra = it)) }
    if (l.zebra) Slide("Zebra from", "${l.zebraAt}%", l.zebraAt.toFloat(), 70f..100f, 29) {
        h.tick(); m.restyle(l.copy(zebraAt = it.roundToInt()))
    }
    Toggle("Focus peaking", l.peaking, "Shows in manual focus") { h.click(); m.restyle(l.copy(peaking = it)) }
    if (l.peaking) {
        Line("Peaking colour") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf("Red", "Green", "Blue", "Yellow").forEachIndexed { i, n ->
                    Swatch(n, Color(0xFF000000 or CameraModel.PEAK_COLORS[i].toLong()), l.peakingColor == i) {
                        h.click(); m.restyle(l.copy(peakingColor = i))
                    }
                }
            }
        }
        Line("Peaking sensitivity") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Low", "Medium", "High").forEachIndexed { i, n ->
                    Pick(n, l.peakingSensitivity == i) { h.click(); m.restyle(l.copy(peakingSensitivity = i)) }
                }
            }
        }
    }
    Toggle("60 fps preview", m.settings.smooth60, "Off gives a brighter preview in the dark") { h.click(); m.setSmooth(it) }
    Toggle("Haptic feedback", l.haptics) { m.restyle(l.copy(haptics = it)); h.click() }
}

@Composable
private fun PhoneTab(m: CameraModel) {
    val context = LocalContext.current
    val report = m.report()
    Label("What this phone lets Cam Ratio do", Modifier.padding(vertical = 6.dp), color = Ink.dim, size = 13.sp)
    Text(report, color = Ink.text, fontSize = 11.sp, lineHeight = 16.sp, fontFamily = FontFamily.Monospace)
    var licences by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip("Share this report", true) { share(context, "Cam Ratio phone report", report) }
        Chip("Licences", false) { licences = !licences }
    }
    if (licences) {
        val text = remember { context.assets.open("licenses.txt").bufferedReader().use { it.readText() } }
        Text(text, Modifier.padding(top = 10.dp), color = Ink.dim, fontSize = 10.sp, lineHeight = 14.sp)
    }
}

private fun share(context: Context, title: String, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, title))
}

@Composable
fun CrashPanel(text: String, onClose: () -> Unit) {
    val context = LocalContext.current
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .7f)).press {}, Alignment.Center) {
        Column(Modifier.padding(28.dp).clip(RoundedCornerShape(16.dp)).background(Ink.panel).padding(20.dp)) {
            Label("Cam Ratio closed unexpectedly last time", size = 16.sp, weight = FontWeight.SemiBold, maxLines = 2)
            Label(
                "Share the details to get it fixed. Nothing is sent unless you share it.",
                Modifier.padding(vertical = 10.dp), color = Ink.dim, size = 13.sp, maxLines = 4,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Share details", true) { share(context, "Cam Ratio crash", text) }
                Chip("Not now", false, onClick = onClose)
            }
        }
    }
}

@Composable
private fun Line(name: String, note: String? = null, control: @Composable () -> Unit) =
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Label(name, size = 14.sp)
            if (note != null) Label(note, color = Ink.dim, size = 12.sp)
        }
        control()
    }

@Composable
private fun Toggle(name: String, on: Boolean, note: String? = null, onChange: (Boolean) -> Unit) = Line(name, note) {
    Switch(
        on, onChange, Modifier.semantics { contentDescription = name },
        colors = SwitchDefaults.colors(
            checkedTrackColor = Ink.amber, checkedThumbColor = Ink.black, uncheckedTrackColor = Ink.line,
            uncheckedThumbColor = Ink.dim, uncheckedBorderColor = Ink.line,
        ),
    )
}

@Composable
private fun Slide(name: String, shown: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, onChange: (Float) -> Unit) =
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Label(name, size = 14.sp)
            Label(shown, color = Ink.amber, size = 14.sp)
        }
        Slider(
            value, { if (it != value) onChange(it) }, Modifier.semantics { contentDescription = name }, valueRange = range, steps = steps,
            colors = SliderDefaults.colors(
                thumbColor = Ink.amber, activeTrackColor = Ink.amber, inactiveTrackColor = Ink.line,
                activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent,
            ),
        )
    }

@Composable
private fun Pick(text: String, on: Boolean, onClick: () -> Unit) = Box(
    Modifier.clip(RoundedCornerShape(8.dp)).background(if (on) Ink.amber else Ink.line).press(onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 8.dp),
) { Label(text, color = if (on) Ink.black else Ink.text) }

@Composable
private fun Swatch(name: String, c: Color, on: Boolean, onClick: () -> Unit) = Centered(
    Modifier.size(34.dp).clip(CircleShape).border(2.dp, if (on) Ink.amber else Color.Transparent, CircleShape)
        .press(onClick = onClick).semantics { contentDescription = name },
) { Box(Modifier.size(24.dp).clip(CircleShape).background(c).border(1.dp, Ink.dim, CircleShape)) }
