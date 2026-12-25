package app.camratio.ui

import android.content.Intent
import android.net.Uri
import android.opengl.GLSurfaceView
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.camratio.CameraModel
import app.camratio.Drive
import app.camratio.Mode
import app.camratio.Sweep
import app.camratio.camera.FocusState
import app.camratio.core.Exposure
import app.camratio.core.Focus
import app.camratio.core.Frame
import app.camratio.core.Lenses
import app.camratio.core.OverlayType
import app.camratio.core.Pt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/** What the strip between the viewfinder and the shutter button shows. */
enum class Strip { OVERLAYS, ISO, SHUTTER, EV, WB, FOCUS, ZOOM, RATIO, METER, DRIVE }

@Composable
fun CameraScreen(m: CameraModel, glView: GLSurfaceView) {
    val view = LocalView.current
    val haptics = remember(view) { Haptics(view) { m.look.haptics } }
    var strip by rememberSaveable { mutableStateOf(Strip.OVERLAYS) }
    var tools by rememberSaveable { mutableStateOf(false) }
    fun toggle(s: Strip) {
        haptics.click()
        strip = if (strip == s) Strip.OVERLAYS else s
    }

    // Icons turn the short way round.
    val turn = remember { Animatable(0f) }
    LaunchedEffect(m.attitude.orientation) {
        val to = -m.attitude.orientation.toFloat()
        val d = ((to - turn.value) % 360 + 540) % 360 - 180
        turn.animateTo(turn.value + d, tween(260))
    }

    // The live picture sits on its own surface and would show around the 3D photo.
    LaunchedEffect(m.photo3d != null) {
        glView.visibility = if (m.photo3d != null) android.view.View.INVISIBLE else android.view.View.VISIBLE
    }

    BackHandler(m.photo3d == null && (tools || m.clean || strip != Strip.OVERLAYS)) {
        when {
            tools -> tools = false
            m.clean -> m.setCleanView(false)
            else -> strip = Strip.OVERLAYS
        }
    }

    CompositionLocalProvider(LocalTurn provides { turn.value }) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Ink.black).windowInsetsPadding(WindowInsets.displayCutout)) {
            val finderHeight = min(maxWidth * 4 / 3, maxHeight - 278.dp)
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (m.clean) Spacer(Modifier.height(48.dp))
                else TopBar(m, haptics, strip, ::toggle, onTools = { tools = true })
                Viewfinder(m, glView, haptics, Modifier.size(finderHeight * 3 / 4, finderHeight)) { strip = Strip.ZOOM }
                if (!m.clean) {
                    if (m.mode == Mode.PRO) Params(m, strip, ::toggle) else SmartParams(m, strip, ::toggle)
                    Box(Modifier.fillMaxWidth().height(70.dp), Alignment.Center) { StripContent(m, strip, haptics) }
                }
                if (!m.clean) ModeBar(m, haptics) { strip = Strip.OVERLAYS }
                Spacer(Modifier.weight(1f))
                ShutterRow(m, haptics, strip, ::toggle)
                Spacer(Modifier.weight(1f))
            }
            m.message?.let { Toast(it, Modifier.align(Alignment.TopCenter).padding(top = 60.dp)) }
            m.photo3d?.let { Viewer3d(m, it) }
            if (tools) ToolsPanel(m, haptics, onClose = { tools = false })
            m.crash?.let { CrashPanel(it, m::dismissCrash) }
        }
    }
}

@Composable
private fun Toast(text: String, modifier: Modifier) = Box(
    modifier.padding(horizontal = 24.dp).clip(RoundedCornerShape(10.dp)).background(Ink.panel.copy(alpha = .94f))
        .padding(horizontal = 16.dp, vertical = 10.dp),
) { Label(text, size = 13.sp, maxLines = 3) }

@Composable
private fun TopBar(m: CameraModel, h: Haptics, strip: Strip, toggle: (Strip) -> Unit, onTools: () -> Unit) =
    Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        val each = Modifier.weight(1f).fillMaxHeight()
        if (m.mode == Mode.PRO) TopItem(m.format.label, "Photo format", each, on = m.format.raw) { h.click(); m.nextFormat() }
        TopItem(m.look.aspect.label, "Aspect ratio", each, on = strip == Strip.RATIO) { toggle(Strip.RATIO) }
        TopItem(m.settings.meter.label, "Metering", each, on = strip == Strip.METER) { toggle(Strip.METER) }
        TopItem("CLEAN", "Clean view", each) { h.click(); m.setCleanView(true) }
        TopItem("TOOLS", "Tools and overlay style", each) { h.click(); onTools() }
    }

@Composable
private fun TopItem(text: String, about: String, modifier: Modifier, on: Boolean = false, onClick: () -> Unit) =
    Centered(modifier.press(onClick = onClick).semantics { contentDescription = about }) {
        Label(text, Modifier.upright(), color = if (on) Ink.amber else Ink.text, size = 11.sp, weight = FontWeight.SemiBold)
    }

@Composable
private fun Viewfinder(m: CameraModel, glView: GLSurfaceView, h: Haptics, modifier: Modifier, onZoom: () -> Unit) {
    val zoom by rememberUpdatedState(m.settings.zoom)
    BoxWithConstraints(modifier) {
        val w = constraints.maxWidth.toFloat()
        val ht = constraints.maxHeight.toFloat()
        val frame = Frame.fit(w, ht, m.frameRatio)
        val active by rememberUpdatedState(frame)
        fun point(o: Offset) = Pt((o.x / w).coerceIn(0f, 1f), (o.y / ht).coerceIn(0f, 1f))
        fun inside(o: Offset) = o.x in active.left..active.right && o.y in active.top..active.bottom

        AndroidView({ glView.also { (it.parent as? ViewGroup)?.removeView(it) } }, Modifier.fillMaxSize())
        FrameOverlay(m.frameRatio, m.look, showLines = !m.clean, Modifier.fillMaxSize())

        Box(
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { if (m.clean) m.setCleanView(false) else if (inside(it)) { h.click(); m.tapAt(point(it)) } },
                        onLongPress = {
                            if (!m.clean && inside(it)) {
                                m.tapAt(point(it)); m.lockBoth(); h.confirm(); m.say("Focus and exposure locked")
                            }
                        },
                    )
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        var z = 0f
                        while (true) {
                            val e = awaitPointerEvent()
                            val fingers = e.changes.filter { it.pressed }
                            if (fingers.isEmpty()) break
                            if (fingers.size < 2) continue
                            if (z == 0f) z = zoom
                            z = (z * e.calculateZoom()).coerceIn(m.zoomStops.first(), m.zoomStops.last())
                            m.setZoom(z)
                            fingers.forEach { it.consume() }
                        }
                    }
                },
        )
        if (m.clean) return@BoxWithConstraints

        if (m.look.level) SpiritLevel(m.attitude, Modifier.align(Alignment.Center).size(180.dp))
        Markers(m, h, w, ht)
        if (m.look.histogram) m.stats?.let { s ->
            val small = m.look.histogramSmall
            val density = LocalDensity.current
            val hw = if (small) 44.dp else 116.dp
            val hh = if (small) 24.dp else 64.dp
            val maxX = w - with(density) { hw.toPx() }
            val maxY = ht - with(density) { hh.toPx() }
            val at = m.histogramAt ?: with(density) { Offset(maxX - 8.dp.toPx(), 8.dp.toPx()) }
            val now by rememberUpdatedState(at)
            Box(
                Modifier.offset { IntOffset(at.x.coerceIn(0f, maxX).roundToInt(), at.y.coerceIn(0f, maxY).roundToInt()) }
                    .size(hw, hh).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = .55f))
                    .semantics { contentDescription = "Histogram. Drag to move, tap to resize." }
                    .pointerInput(small) {
                        detectDragGestures { c, d ->
                            c.consume()
                            m.histogramAt = Offset((now.x + d.x).coerceIn(0f, maxX), (now.y + d.y).coerceIn(0f, maxY))
                        }
                    }
                    .press { h.click(); m.restyle(m.look.copy(histogramSmall = !small)) }.padding(4.dp),
            ) { Histogram(s.r, s.g, s.b, s.y, Modifier.fillMaxSize()) }
        }

        // Locks, bottom left and right; lens buttons in the middle.
        val s = m.settings
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(8.dp),
            Arrangement.SpaceBetween, Alignment.CenterVertically,
        ) {
            LockButton("AF-L", s.afLock) { h.click(); m.toggleAfLock() }
            LensButtons(m, h, onZoom)
            LockButton("AE-L", s.aeLock) { h.click(); m.toggleAeLock() }
        }
        if (s.aePoint != null || s.afPoint != null) {
            Box(Modifier.align(Alignment.TopStart).padding(8.dp)) {
                Small("RESET POINT", false) { h.click(); m.clearPoints() }
            }
        }
        m.sweep?.let { SweepGuide(it, Modifier.align(Alignment.TopCenter).padding(top = 90.dp, start = 24.dp, end = 24.dp).fillMaxWidth()) }
        if (m.holdMs > 500) Label(
            "Hold still", Modifier.align(Alignment.Center).clip(CircleShape).background(Color.Black.copy(alpha = .6f))
                .padding(horizontal = 18.dp, vertical = 10.dp), size = 16.sp, weight = FontWeight.SemiBold,
        )
        if (m.countdown > 0) Label(
            "${m.countdown}", Modifier.align(Alignment.Center).upright(), size = 96.sp, weight = FontWeight.Light,
        )
    }
}

@Composable
private fun Small(text: String, on: Boolean, onClick: () -> Unit) = Box(
    Modifier.clip(RoundedCornerShape(6.dp)).background(if (on) Ink.amber else Color.Black.copy(alpha = .5f))
        .press(onClick = onClick).padding(horizontal = 8.dp, vertical = 7.dp),
) { Label(text, color = if (on) Ink.black else Ink.text, size = 10.sp, weight = FontWeight.SemiBold) }

@Composable
private fun LockButton(text: String, on: Boolean, onClick: () -> Unit) = Centered(
    Modifier.size(42.dp).clip(CircleShape).background(if (on) Ink.amber else Color.Black.copy(alpha = .5f)).press(onClick = onClick),
) { Label(text, Modifier.upright(), color = if (on) Ink.black else Ink.text, size = 10.sp, weight = FontWeight.SemiBold) }

@Composable
private fun LensButtons(m: CameraModel, h: Haptics, onZoom: () -> Unit) = Row(
    Modifier.clip(CircleShape).background(Color.Black.copy(alpha = .5f)).padding(3.dp),
    Arrangement.spacedBy(2.dp), Alignment.CenterVertically,
) {
    val current = m.lenses.takeIf { it.isNotEmpty() }?.let { Lenses.pick(it, m.settings.zoom) }
    for (l in m.lenses) {
        val on = l == current
        Centered(
            Modifier.size(if (on) 44.dp else 38.dp).clip(CircleShape).background(if (on) Ink.panel else Color.Transparent)
                .press {
                    h.click()
                    // Tapping the lens in use opens the zoom dial.
                    if (on) onZoom() else m.setZoom(l.factor)
                }.semantics { contentDescription = "${l.label}x lens" },
        ) {
            Label(
                if (on) Lenses.factorLabel(m.settings.zoom) + "x" else l.label, Modifier.upright(),
                color = if (on) Ink.amber else Ink.text, size = 12.sp, weight = FontWeight.SemiBold,
            )
        }
    }
}

/** Square brackets for focus and a sun for exposure. The sun can be dragged off on its own. */
@Composable
private fun Markers(m: CameraModel, h: Haptics, w: Float, ht: Float) {
    val s = m.settings
    val density = LocalDensity.current
    fun place(p: Pt, half: Float) = IntOffset((p.x * w - half).roundToInt(), (p.y * ht - half).roundToInt())
    s.afPoint?.let { p ->
        val c = when {
            s.afLock -> Ink.amber
            m.live.focus == FocusState.LOCKED -> Ink.green
            m.live.focus == FocusState.FAILED -> Ink.red
            else -> Color.White
        }
        val half = with(density) { 34.dp.toPx() }
        Canvas(Modifier.offset { place(p, half) }.size(68.dp)) {
            val a = 14.dp.toPx()
            for (sx in 0..1) for (sy in 0..1) {
                val o = Offset(sx * size.width, sy * size.height)
                drawLine(c, o, o + Offset(if (sx == 0) a else -a, 0f), 2.dp.toPx())
                drawLine(c, o, o + Offset(0f, if (sy == 0) a else -a), 2.dp.toPx())
            }
        }
    }
    s.aePoint?.let { p ->
        val now by rememberUpdatedState(p)
        val half = with(density) { 22.dp.toPx() }
        Canvas(
            Modifier.offset { place(p, half) }.size(44.dp).semantics { contentDescription = "Exposure point" }
                .pointerInput(Unit) {
                    detectDragGestures(onDragEnd = { h.click() }) { c, d ->
                        c.consume()
                        m.moveExposurePoint(Pt((now.x + d.x / w).coerceIn(0f, 1f), (now.y + d.y / ht).coerceIn(0f, 1f)))
                    }
                },
        ) {
            val c = if (s.aeLock) Ink.amber else Color.White
            drawCircle(Color.Black.copy(alpha = .25f), 14.dp.toPx())
            drawCircle(c, 5.dp.toPx(), style = Stroke(1.5.dp.toPx()))
            for (i in 0 until 8) {
                val dir = Offset(kotlin.math.cos(i * Math.PI / 4).toFloat(), kotlin.math.sin(i * Math.PI / 4).toFloat())
                drawLine(c, center + dir * 8.dp.toPx(), center + dir * 11.dp.toPx(), 1.5.dp.toPx())
            }
        }
    }
}

@Composable
private fun Params(m: CameraModel, strip: Strip, toggle: (Strip) -> Unit) =
    Row(Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 4.dp)) {
        val s = m.settings
        val each = Modifier.weight(1f).fillMaxHeight()
        Param("ISO", if (m.live.iso > 0) "${s.iso ?: m.live.iso}" else "–", s.iso != null, strip == Strip.ISO, each) { toggle(Strip.ISO) }
        Param(
            "S", if (m.live.shutterNs > 0) Exposure.shutterLabel(s.shutterNs ?: m.live.shutterNs) else "–",
            s.shutterNs != null, strip == Strip.SHUTTER, each,
        ) { toggle(Strip.SHUTTER) }
        val meter = Exposure.evLabel((m.meterOffset.coerceIn(-5f, 5f) * 3).roundToInt())
        if (m.bothManual) Param("METER", meter, false, strip == Strip.EV, each) { toggle(Strip.EV) }
        else Param("EV", Exposure.evLabel(s.evThirds), s.evThirds != 0, strip == Strip.EV, each) { toggle(Strip.EV) }
        Param(
            "WB", s.kelvin?.let { "${it}K" } ?: if (s.wb.kelvin == null) "Auto" else s.wb.label,
            s.kelvin != null || s.wb.kelvin != null, strip == Strip.WB, each,
        ) { toggle(Strip.WB) }
        Param(
            "FOCUS", if (s.focusDiopters != null) Focus.label(s.focusDiopters) else "Auto",
            s.focusDiopters != null, strip == Strip.FOCUS, each,
        ) { toggle(Strip.FOCUS) }
    }

/** The automatic modes show what the camera chose, and leave brightness to change. */
@Composable
private fun SmartParams(m: CameraModel, strip: Strip, toggle: (Strip) -> Unit) =
    Row(Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        val ev = m.settings.evThirds
        Param("EV", Exposure.evLabel(ev), ev != 0, strip == Strip.EV, Modifier.weight(1f).fillMaxHeight()) { toggle(Strip.EV) }
        Label(
            m.mode.hint, Modifier.weight(3f), color = Ink.dim, size = 12.sp, maxLines = 2, align = TextAlign.Center,
        )
        Param("ZOOM", Lenses.factorLabel(m.settings.zoom) + "x", false, strip == Strip.ZOOM, Modifier.weight(1f).fillMaxHeight()) { toggle(Strip.ZOOM) }
    }

@Composable
private fun ModeBar(m: CameraModel, h: Haptics, onChange: () -> Unit) =
    Row(Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 6.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
        for (x in Mode.entries) {
            val on = x == m.mode
            Centered(
                Modifier.weight(1f).fillMaxHeight().press(enabled = !m.running) { h.click(); m.pick(x); onChange() }
                    .semantics { contentDescription = "${x.label} mode"; selected = on },
            ) {
                Box(
                    Modifier.clip(CircleShape).background(if (on) Ink.amber else Color.Transparent).padding(horizontal = 8.dp, vertical = 5.dp),
                ) { Label(x.label, color = if (on) Ink.black else Ink.text, size = 12.sp, weight = FontWeight.SemiBold) }
            }
        }
    }

/** Shows which way to turn, how far the panorama reaches, and whether the phone is drifting up or down. */
@Composable
private fun SweepGuide(s: Sweep, modifier: Modifier) = Column(
    modifier.clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = .6f)).padding(14.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    val off = abs(s.drift) > .7f
    Label(
        when {
            s.tooFast -> "Slower"
            s.drift > .7f -> "Tilt down a little"
            s.drift < -.7f -> "Tilt up a little"
            s.direction == 0 -> "Turn slowly left or right"
            else -> "Keep turning. Tap to finish"
        },
        color = if (s.tooFast || off) Ink.amber else Ink.text, size = 14.sp, weight = FontWeight.SemiBold,
    )
    Spacer(Modifier.height(10.dp))
    Canvas(Modifier.fillMaxWidth().height(44.dp)) {
        val mid = size.height / 2
        drawLine(Ink.dim, Offset(0f, mid), Offset(size.width, mid), 1.dp.toPx())
        val far = s.done.coerceIn(0f, 1f) * size.width
        val from = when (s.direction) { 1 -> 0f; -1 -> size.width; else -> size.width / 2 }
        val head = from + far * s.direction
        drawRect(Ink.amber.copy(alpha = .35f), Offset(minOf(from, head), 6.dp.toPx()), Size(abs(head - from), size.height - 12.dp.toPx()))
        // The arrow rides on the line when the phone is level.
        val y = mid - s.drift.coerceIn(-1f, 1f) * (mid - 8.dp.toPx())
        val a = 9.dp.toPx()
        val c = if (off) Ink.amber else Color.White
        for (way in if (s.direction == 0) listOf(-1, 1) else listOf(s.direction)) {
            val tip = Offset((head + way * a * 1.6f).coerceIn(0f, size.width), y)
            drawLine(c, tip, tip + Offset(-way * a, -a), 3.dp.toPx())
            drawLine(c, tip, tip + Offset(-way * a, a), 3.dp.toPx())
        }
    }
}

/** Amber means set by hand; white means the camera is choosing. */
@Composable
private fun Param(name: String, value: String, manual: Boolean, open: Boolean, modifier: Modifier, onClick: () -> Unit) =
    Centered(modifier.press(onClick = onClick)) {
        Column(Modifier.upright(), horizontalAlignment = Alignment.CenterHorizontally) {
            Label(name, color = if (open) Ink.amber else Ink.dim, size = 10.sp)
            Label(value, color = if (manual) Ink.amber else Ink.text, size = 14.sp, weight = FontWeight.SemiBold)
        }
        if (open) Box(Modifier.align(Alignment.BottomCenter).size(18.dp, 2.dp).background(Ink.amber))
    }

@Composable
private fun StripContent(m: CameraModel, strip: Strip, h: Haptics) {
    val s = m.settings
    val c = m.caps
    when (strip) {
        Strip.OVERLAYS -> Carousel(m, h)
        Strip.ISO -> {
            val list = remember(c) { c?.takeIf { it.manualSensor }?.let { Exposure.isoList(it.iso.lower, it.iso.upper) } }
            if (list == null) Unsupported("This lens does not offer manual ISO.") else AutoDial(
                s.iso == null, { h.click(); m.setIso(if (s.iso == null) list[Exposure.nearest(list, m.live.iso.coerceAtLeast(1))] else null) }, h, "ISO",
                list.size, Exposure.nearest(list, (s.iso ?: m.live.iso).coerceAtLeast(1)), { "${list[it]}" }, { it % 3 == 0 },
            ) { m.setIso(list[it]) }
        }
        Strip.SHUTTER -> {
            val list = remember(c) {
                c?.takeIf { it.manualSensor }?.let { Exposure.shutterList(it.exposure.lower, it.exposure.upper) }
            }
            if (list == null) Unsupported("This lens does not offer manual shutter speed.") else AutoDial(
                s.shutterNs == null,
                { h.click(); m.setShutter(if (s.shutterNs == null) list[Exposure.nearest(list, m.live.shutterNs.coerceAtLeast(1))] else null) }, h, "Shutter speed",
                list.size, Exposure.nearest(list, (s.shutterNs ?: m.live.shutterNs).coerceAtLeast(1)),
                { Exposure.shutterLabel(list[it]) }, { it % 3 == 0 },
            ) { m.setShutter(list[it]) }
        }
        Strip.EV ->
            if (m.bothManual) Unsupported("Set ISO or shutter to Auto to use exposure compensation.")
            else Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                AutoButton("0", s.evThirds == 0) { h.click(); m.setEv(0) }
                Dial(19, s.evThirds + 9, { Exposure.evLabel(it - 9) }, { it % 3 == 0 }, { m.setEv(it - 9) }, h,
                    "Exposure compensation", Modifier.weight(1f).fillMaxHeight(), spacing = 16.dp)
            }
        Strip.WB -> Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(28.dp).padding(horizontal = 6.dp), Arrangement.spacedBy(4.dp)) {
                for (p in app.camratio.core.WbPreset.entries) {
                    val on = s.kelvin == null && s.wb == p
                    Centered(
                        Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(6.dp))
                            .background(if (on) Ink.amber else Ink.panel).press { h.click(); m.setWb(p) },
                    ) { Label(p.label, color = if (on) Ink.black else Ink.text, size = 11.sp) }
                }
            }
            val k = s.kelvin ?: s.wb.kelvin ?: m.live.kelvin ?: 5000
            Dial(81, ((k - 2000) / 100).coerceIn(0, 80), { "${2000 + it * 100}K" }, { it % 10 == 0 },
                { m.setKelvin(2000 + it * 100) }, h, "White balance in kelvin", Modifier.fillMaxWidth().weight(1f),
                active = s.kelvin != null, spacing = 9.dp)
        }
        Strip.FOCUS ->
            if (c?.manualFocus != true) Unsupported("This lens has fixed focus.") else {
                val near = c.minFocus
                val slider = m.focusSlider ?: kotlin.math.sqrt((m.live.focusDiopters / near).coerceIn(0f, 1f))
                AutoDial(
                    m.focusSlider == null, { h.click(); m.setFocus(if (m.focusSlider == null) slider else null) }, h, "Focus distance",
                    101, (slider * 100).roundToInt(), { Focus.label(Focus.diopters(it / 100f, near)) }, { it % 10 == 0 }, 10,
                ) { m.setFocus(it / 100f) }
            }
        Strip.ZOOM -> {
            val stops = m.zoomStops
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                AutoButton("1x", s.zoom == 1f) { h.click(); m.setZoom(1f) }
                Dial(
                    stops.size, stops.indices.minBy { abs(ln(stops[it] / s.zoom)) }, { Lenses.factorLabel(stops[it]) + "x" },
                    { i -> m.lenses.any { it.factor == stops[i] } || i == stops.lastIndex }, { m.setZoom(stops[it]) }, h, "Zoom",
                    Modifier.weight(1f).fillMaxHeight(), spacing = 9.dp,
                )
            }
        }
        Strip.RATIO -> Options(app.camratio.core.Aspect.entries.map { it.label }, m.look.aspect.ordinal) {
            h.click(); m.restyle(m.look.copy(aspect = app.camratio.core.Aspect.entries[it]))
        }
        Strip.METER -> Options(app.camratio.core.MeterMode.entries.map { it.full.substringBefore(":") }, s.meter.ordinal) {
            h.click(); m.setMeter(app.camratio.core.MeterMode.entries[it])
        }
        Strip.DRIVE -> Column(Modifier.fillMaxSize(), Arrangement.Center) {
            Options(Drive.entries.map { it.label }, m.drive.ordinal, 36) { h.click(); m.pickDrive(Drive.entries[it]) }
            if (m.drive == Drive.INTERVAL) Row(
                Modifier.fillMaxWidth().height(36.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
            ) {
                Label("Every", color = Ink.dim, size = 11.sp)
                for (n in listOf(1, 2, 5, 10, 30, 60)) Small("${n}s", m.intervalSeconds == n) { h.click(); m.pickInterval(n) }
                Label("Photos", Modifier.padding(start = 8.dp), color = Ink.dim, size = 11.sp)
                for (n in listOf(10, 30, 100, 300, null)) Small(n?.toString() ?: "No limit", m.intervalCount == n) { h.click(); m.pickCount(n) }
            }
        }
    }
}

@Composable
private fun Unsupported(text: String) =
    Label(text, Modifier.padding(horizontal = 24.dp), color = Ink.dim, size = 13.sp, maxLines = 2)

@Composable
private fun Options(names: List<String>, selected: Int, height: Int = 76, onPick: (Int) -> Unit) = Row(
    Modifier.fillMaxWidth().height(height.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
    Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
) { names.forEachIndexed { i, n -> if (height < 50) Small(n, i == selected) { onPick(i) } else Chip(n, i == selected) { onPick(i) } } }

@Composable
private fun AutoButton(text: String, on: Boolean, onClick: () -> Unit) = Centered(
    Modifier.padding(horizontal = 10.dp).size(52.dp, 40.dp).clip(RoundedCornerShape(8.dp))
        .background(if (on) Ink.amber else Ink.panel).press(onClick = onClick),
) { Label(text, Modifier.upright(), color = if (on) Ink.black else Ink.text, weight = FontWeight.SemiBold) }

@Composable
private fun AutoDial(
    auto: Boolean, onAuto: () -> Unit, h: Haptics, name: String, count: Int, index: Int,
    label: (Int) -> String, major: (Int) -> Boolean, spacing: Int = 14, onIndex: (Int) -> Unit,
) = Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
    AutoButton("AUTO", auto, onAuto)
    Dial(count, index, label, major, onIndex, h, name, Modifier.weight(1f).fillMaxHeight(), active = !auto, spacing = spacing.dp)
}

@Composable
private fun Carousel(m: CameraModel, h: Haptics) = Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
    val look = m.look
    Row(
        Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), Arrangement.spacedBy(4.dp),
    ) {
        for (t in OverlayType.entries) {
            val on = t == look.overlay
            Column(
                Modifier.clip(RoundedCornerShape(8.dp)).background(if (on) Ink.panel else Color.Transparent)
                    .press { h.click(); m.restyle(look.copy(overlay = t)) }.width(58.dp).padding(vertical = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val flip = if (t == OverlayType.SPIRAL) look.spiralFlip else if (t == OverlayType.TRIANGLES) look.triangleFlip else 0
                OverlayThumb(t, flip, if (on) Ink.amber else Ink.dim, Modifier.size(28.dp, 37.dp))
                Spacer(Modifier.height(3.dp))
                Label(t.label, color = if (on) Ink.amber else Ink.dim, size = 11.sp)
            }
        }
    }
    if (look.overlay.flips > 1) Centered(
        Modifier.padding(horizontal = 6.dp).size(52.dp, 40.dp).clip(RoundedCornerShape(8.dp)).background(Ink.amber).press {
            h.click()
            m.restyle(
                if (look.overlay == OverlayType.SPIRAL) look.copy(spiralFlip = (look.spiralFlip + 1) % 4)
                else look.copy(triangleFlip = 1 - look.triangleFlip),
            )
        },
    ) { Label("FLIP", Modifier.upright(), color = Ink.black, weight = FontWeight.SemiBold) }
}

@Composable
private fun ShutterRow(m: CameraModel, h: Haptics, strip: Strip, toggle: (Strip) -> Unit) =
    Row(Modifier.fillMaxWidth().height(84.dp).padding(horizontal = 28.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        if (m.clean) Spacer(Modifier.size(52.dp)) else Thumbnail(m)
        ShutterButton(m, h)
        if (m.clean) Spacer(Modifier.size(52.dp)) else Centered(
            Modifier.size(56.dp).clip(CircleShape).background(if (strip == Strip.DRIVE) Ink.amber else Ink.panel)
                .press { toggle(Strip.DRIVE) }.semantics { contentDescription = "Drive mode: ${m.drive.label}" },
        ) {
            Column(Modifier.upright(), horizontalAlignment = Alignment.CenterHorizontally) {
                val c = if (strip == Strip.DRIVE) Ink.black else if (m.drive != Drive.SINGLE) Ink.amber else Ink.text
                Label(
                    when (m.drive) { Drive.SINGLE -> "1"; Drive.TIMER_3 -> "3s"; Drive.TIMER_10 -> "10s"; Drive.INTERVAL -> "${m.intervalSeconds}s" },
                    color = c, size = 15.sp, weight = FontWeight.SemiBold,
                )
                Label(when (m.drive) { Drive.SINGLE -> "SHOT"; Drive.INTERVAL -> "LAPSE"; else -> "TIMER" }, color = c, size = 9.sp)
            }
        }
    }

@Composable
private fun ShutterButton(m: CameraModel, h: Haptics) {
    val progress = remember { Animatable(0f) }
    val long = if (m.mode == Mode.PRO) m.settings.shutterNs?.takeIf { it > Exposure.SEC / 2 } else m.holdMs.takeIf { it > 300 }?.let { it * 1_000_000L }
    LaunchedEffect(m.capturing, m.holdMs > 0) {
        progress.snapTo(0f)
        if (m.capturing && long != null) progress.animateTo(1f, tween((long / 1_000_000).toInt(), easing = LinearEasing))
    }
    Centered(Modifier.size(78.dp).press { h.confirm(); m.shutter() }.semantics { contentDescription = "Shutter" }) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Ink.text, size.minDimension / 2 - 2.dp.toPx(), style = Stroke(3.dp.toPx()))
            if (progress.value > 0f) drawArc(
                Ink.amber, -90f, 360 * progress.value, false, Offset(2.dp.toPx(), 2.dp.toPx()),
                Size(size.width - 4.dp.toPx(), size.height - 4.dp.toPx()), style = Stroke(4.dp.toPx()),
            )
            if (m.running) {
                val q = 28.dp.toPx()
                drawRoundRect(Ink.red, center - Offset(q / 2, q / 2), Size(q, q), CornerRadius(5.dp.toPx()))
            } else drawCircle(if (m.capturing) Ink.dim else Ink.text, size.minDimension / 2 - 8.dp.toPx())
        }
        m.intervalDone?.let { Label("$it", Modifier.align(Alignment.Center).upright(), size = 11.sp, weight = FontWeight.Bold) }
    }
}

@Composable
private fun Thumbnail(m: CameraModel) {
    val context = LocalContext.current
    val uri = m.lastPhoto
    val picture by produceState<ImageBitmap?>(null, uri) {
        value = uri?.let { u ->
            withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.loadThumbnail(u, android.util.Size(200, 200), null).asImageBitmap() }.getOrNull()
            }
        }
    }
    Centered(
        Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(Ink.panel).border(1.dp, Ink.line, RoundedCornerShape(12.dp))
            .press(enabled = uri != null) { open(context, uri!!) { m.say("No gallery app can open this photo.") } }
            .semantics { contentDescription = "Last photo" },
    ) {
        picture?.let { Image(it, null, Modifier.fillMaxSize().upright(), contentScale = ContentScale.Crop) }
        if (m.working > 0) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .55f)))
            CircularProgressIndicator(Modifier.size(26.dp).semantics { contentDescription = "Making the photo" }, Ink.amber, 3.dp)
        }
    }
}

private fun open(context: android.content.Context, uri: Uri, failed: () -> Unit) {
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, context.contentResolver.getType(uri))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(view) }.onFailure { failed() }
}

@Composable
fun PermissionScreen(onAllow: () -> Unit) = Column(
    Modifier.fillMaxSize().background(Ink.black).padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally,
) {
    Label("Cam Ratio needs your camera", size = 20.sp, weight = FontWeight.SemiBold)
    Spacer(Modifier.height(10.dp))
    androidx.compose.material3.Text(
        "Photos are saved on this phone only. The app has no internet access.",
        color = Ink.dim, fontSize = 14.sp, textAlign = TextAlign.Center,
    )
    Spacer(Modifier.height(24.dp))
    Chip("Allow camera", true, onClick = onAllow)
}
