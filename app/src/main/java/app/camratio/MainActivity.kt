package app.camratio

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.camratio.gl.PreviewRenderer
import app.camratio.ui.CameraScreen
import app.camratio.ui.PermissionScreen

class MainActivity : ComponentActivity() {
    private val model: CameraModel by viewModels()
    private lateinit var glView: GLSurfaceView
    private var allowed by mutableStateOf(false)
    private var askedBefore = false

    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        if (it) model.resume()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val clear = android.graphics.Color.TRANSPARENT
        enableEdgeToEdge(SystemBarStyle.dark(clear), SystemBarStyle.dark(clear))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            preserveEGLContextOnPause = true
            val renderer = PreviewRenderer(this, model::onSurface, model::onStats)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
            model.renderer = renderer
        }
        allowed = granted()
        setContent {
            if (allowed) CameraScreen(model, glView) else PermissionScreen(::requestCamera)
        }
        if (!allowed) requestCamera()
    }

    private fun granted() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun requestCamera() {
        // After two refusals Android stops showing its prompt, so send the person to the app's settings.
        if (askedBefore && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        } else ask.launch(Manifest.permission.CAMERA)
        askedBefore = true
    }

    override fun onResume() {
        super.onResume()
        allowed = granted()
        glView.onResume()
        if (allowed) model.resume()
    }

    override fun onPause() {
        model.pause()
        glView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        model.renderer = null
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) window.insetsController?.apply {
            hide(WindowInsets.Type.systemBars())
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (allowed && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event.repeatCount == 0) model.shutter()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
