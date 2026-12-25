package app.camratio.ui

import android.opengl.GLSurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.camratio.CameraModel
import app.camratio.camera.Motion
import app.camratio.gl.ParallaxRenderer
import app.camratio.gl.ParallaxScene
import app.camratio.gl.Photo3d

/** Turns phone tilt and finger drags into a viewpoint, and drifts back to the middle when nothing moves. */
private class Viewpoint(private val motion: Motion) {
    private var yaw = motion.yaw
    private var pitch = motion.pitch
    private var x = 0f
    private var y = 0f
    @Volatile var dragX = 0f
    @Volatile var dragY = 0f
    @Volatile var dragging = false

    fun now(): Pair<Float, Float> {
        yaw += (motion.yaw - yaw) * .012f
        pitch += (motion.pitch - pitch) * .012f
        if (!dragging) { dragX *= .94f; dragY *= .94f }
        val tx = ((motion.yaw - yaw) * 3.2f + dragX).coerceIn(-1f, 1f)
        val ty = ((motion.pitch - pitch) * 3.2f + dragY).coerceIn(-1f, 1f)
        x += (tx - x) * .25f
        y += (ty - y) * .25f
        return x to y
    }
}

@Composable
fun Viewer3d(m: CameraModel, photo: Photo3d) {
    BackHandler { m.close3d() }
    Column(
        Modifier.fillMaxSize().background(Ink.black).press {}.padding(vertical = 20.dp),
        Arrangement.SpaceBetween, Alignment.CenterHorizontally,
    ) {
        Label(
            if (m.motion.canAim) "Tilt the phone or drag to look around" else "Drag to look around",
            Modifier.padding(top = 24.dp), color = Ink.dim, size = 14.sp,
        )
        key(photo) {
            val point = remember { Viewpoint(m.motion) }
            Box(
                Modifier.weight(1f, fill = false).padding(12.dp)
                    .aspectRatio(photo.picture.width.toFloat() / photo.picture.height)
                    .semantics { contentDescription = "3D photo" }
                    .pointerInput(Unit) {
                        detectDragGestures({ point.dragging = true }, { point.dragging = false }, { point.dragging = false }) { c, d ->
                            c.consume()
                            point.dragX = (point.dragX + d.x / size.width * 2.5f).coerceIn(-1f, 1f)
                            point.dragY = (point.dragY - d.y / size.height * 2.5f).coerceIn(-1f, 1f)
                        }
                    },
            ) {
                val context = LocalContext.current
                val view = remember {
                    GLSurfaceView(context).apply {
                        setEGLContextClientVersion(2)
                        setZOrderMediaOverlay(true) // above the camera preview
                        setRenderer(ParallaxRenderer(ParallaxScene(photo), point::now))
                    }
                }
                DisposableEffect(view) { onDispose { view.onPause() } }
                AndroidView({ view }, Modifier.fillMaxSize())
            }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.Center, Alignment.CenterVertically) {
            Chip("Back to camera", true) { m.close3d() }
        }
    }
}
