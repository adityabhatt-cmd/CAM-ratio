package app.camratio.gl

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import app.camratio.core.Box
import app.camratio.core.FrameStats
import app.camratio.core.MeterMode
import app.camratio.core.Metering
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** What the renderer should draw and measure. Swapped as a whole, so a frame never sees half a change. */
data class RenderSettings(
    val zebra: Float? = null,
    val peaking: Int? = null,
    /** Edge strength that counts as sharp: lower marks more. */
    val peakingThreshold: Float = .16f,
    val frame: Box = Box(0f, 0f, 1f, 1f),
    val meter: MeterMode = MeterMode.MATRIX,
    val meterX: Float = .5f,
    val meterY: Float = .5f,
)

/**
 * Camera picture -> texture -> screen. Zebra and peaking are painted only in the last step, and the
 * histogram is read from the clean texture before that.
 */
class PreviewRenderer(
    private val view: GLSurfaceView,
    private val onSurface: (Surface) -> Unit,
    private val onStats: (FrameStats) -> Unit,
) : GLSurfaceView.Renderer {
    @Volatile var settings = RenderSettings()
    @Volatile var gain = 1f

    @Volatile private var texture: SurfaceTexture? = null
    @Volatile private var bufferSize: Size? = null
    private var surface: Surface? = null
    private var camera = 0
    private val matrix = FloatArray(16)
    private var width = 0
    private var height = 0

    private var copy = 0
    private var show = 0
    private var frameTex = 0
    private var frameFbo = 0
    private var statTex = 0
    private var statFbo = 0
    private val pbo = IntArray(2)
    private var tick = 0
    private val bytes = ByteArray(STAT_W * STAT_H * 4)
    private var hasFrame = false

    /** One upright picture from the preview, for panoramas. */
    class Grab(val w: Int, val h: Int, val done: (IntArray) -> Unit)
    @Volatile private var wanted: Grab? = null
    private var grabTex = 0
    private var grabFbo = 0
    private var grabSize = 0 to 0

    fun grab(g: Grab?) {
        wanted = g
        if (g != null) view.requestRender()
    }

    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    fun setBufferSize(size: Size) {
        bufferSize = size
        texture?.setDefaultBufferSize(size.width, size.height)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        copy = program(VERTEX, COPY)
        show = program(VERTEX, SHOW)
        camera = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camera)
        filter(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        target(STAT_W, STAT_H).let { (t, f) -> statTex = t; statFbo = f }
        frameTex = 0
        grabTex = 0
        hasFrame = false
        tick = 0
        GLES30.glGenBuffers(2, pbo, 0)
        for (b in pbo) {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, b)
            GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, bytes.size, null, GLES30.GL_STREAM_READ)
        }
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)

        surface?.release()
        texture?.release()
        val st = SurfaceTexture(camera)
        bufferSize?.let { st.setDefaultBufferSize(it.width, it.height) }
        st.setOnFrameAvailableListener { view.requestRender() }
        texture = st
        surface = Surface(st).also(onSurface)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w
        height = h
        if (frameTex != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(frameTex), 0)
            GLES30.glDeleteFramebuffers(1, intArrayOf(frameFbo), 0)
        }
        target(w, h).let { (t, f) -> frameTex = t; frameFbo = f }
        hasFrame = false
    }

    override fun onDrawFrame(gl: GL10?) {
        val st = texture ?: return
        val s = settings
        st.updateTexImage()
        st.getTransformMatrix(matrix)
        if (st.timestamp != 0L) hasFrame = true
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        if (!hasFrame) return GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        // 1. camera to a normal texture, with long-exposure gain
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frameFbo)
        GLES30.glViewport(0, 0, width, height)
        drawCamera()

        wanted?.let { wanted = null; take(it) }

        // 2. small copy for the histogram and light meter, read back two rounds later so nothing waits
        if (tick % STAT_EVERY == 0) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, statFbo)
            GLES30.glViewport(0, 0, STAT_W, STAT_H)
            drawCamera()
            readStats(s, tick / STAT_EVERY)
        }
        tick++

        // 3. to the screen
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(show)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, frameTex)
        GLES30.glUniform1i(at(show, "tex"), 0)
        GLES30.glUniform2f(at(show, "px"), 1f / width, 1f / height)
        GLES30.glUniform1f(at(show, "zebra"), s.zebra ?: 9f)
        GLES30.glUniform1f(at(show, "phase"), (SystemClock.uptimeMillis() % 1000) / 1000f)
        val c = s.peaking ?: 0
        GLES30.glUniform4f(
            at(show, "peak"), (c shr 16 and 255) / 255f, (c shr 8 and 255) / 255f, (c and 255) / 255f,
            if (s.peaking == null) 9f else s.peakingThreshold,
        )
        draw(show)
    }

    private fun take(g: Grab) {
        val started = SystemClock.elapsedRealtime()
        if (grabTex == 0 || grabSize != g.w to g.h) {
            if (grabTex != 0) {
                GLES30.glDeleteTextures(1, intArrayOf(grabTex), 0)
                GLES30.glDeleteFramebuffers(1, intArrayOf(grabFbo), 0)
            }
            target(g.w, g.h).let { (t, f) -> grabTex = t; grabFbo = f }
            grabSize = g.w to g.h
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, grabFbo)
        GLES30.glViewport(0, 0, g.w, g.h)
        drawCamera()
        val raw = ByteBuffer.allocateDirect(g.w * g.h * 4).order(ByteOrder.LITTLE_ENDIAN)
        GLES30.glReadPixels(0, 0, g.w, g.h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, raw)
        val px = IntArray(g.w * g.h)
        val ints = raw.asIntBuffer()
        // OpenGL starts at the bottom row, and stores colours as A B G R.
        for (y in 0 until g.h) {
            ints.position((g.h - 1 - y) * g.w)
            ints.get(px, y * g.w, g.w)
        }
        for (i in px.indices) {
            val c = px[i]
            px[i] = (255 shl 24) or (c and 0xFF shl 16) or (c and 0xFF00) or (c shr 16 and 0xFF)
        }
        Log.i("CamRatio", "grabbed ${g.w}x${g.h} in ${SystemClock.elapsedRealtime() - started} ms")
        g.done(px)
    }

    private fun drawCamera() {
        GLES30.glUseProgram(copy)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camera)
        GLES30.glUniform1i(at(copy, "tex"), 0)
        GLES30.glUniformMatrix4fv(at(copy, "matrix"), 1, false, matrix, 0)
        GLES30.glUniform1f(at(copy, "gain"), gain)
        draw(copy)
    }

    private fun readStats(s: RenderSettings, round: Int) {
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbo[round % 2])
        if (round >= 2) {
            val map = GLES30.glMapBufferRange(GLES30.GL_PIXEL_PACK_BUFFER, 0, bytes.size, GLES30.GL_MAP_READ_BIT)
            if (map != null) {
                (map as ByteBuffer).get(bytes)
                GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
                onStats(Metering.analyse(bytes, STAT_W, STAT_H, s.frame, s.meter, s.meterX, s.meterY))
            }
        }
        GLES30.glReadPixels(0, 0, STAT_W, STAT_H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, 0)
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
    }

    private fun draw(program: Int) {
        val p = GLES30.glGetAttribLocation(program, "pos")
        GLES30.glEnableVertexAttribArray(p)
        GLES30.glVertexAttribPointer(p, 2, GLES30.GL_FLOAT, false, 0, quad)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun at(program: Int, name: String) = GLES30.glGetUniformLocation(program, name)

    private fun filter(kind: Int) {
        GLES30.glTexParameteri(kind, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(kind, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(kind, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(kind, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    private fun target(w: Int, h: Int): Pair<Int, Int> {
        val id = IntArray(2)
        GLES30.glGenTextures(1, id, 0)
        GLES30.glGenFramebuffers(1, id, 1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[0])
        filter(GLES30.GL_TEXTURE_2D)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, id[1])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, id[0], 0,
        )
        return id[0] to id[1]
    }

    private fun program(vertex: String, fragment: String): Int {
        val p = GLES30.glCreateProgram()
        for ((kind, code) in listOf(GLES30.GL_VERTEX_SHADER to vertex, GLES30.GL_FRAGMENT_SHADER to fragment)) {
            val sh = GLES30.glCreateShader(kind)
            GLES30.glShaderSource(sh, code)
            GLES30.glCompileShader(sh)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(sh, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] == 1) { "Shader failed: ${GLES30.glGetShaderInfoLog(sh)}" }
            GLES30.glAttachShader(p, sh)
        }
        GLES30.glLinkProgram(p)
        return p
    }

    private companion object {
        const val STAT_W = 90
        const val STAT_H = 120
        const val STAT_EVERY = 4

        const val VERTEX = """
            attribute vec2 pos;
            varying vec2 uv;
            void main() { uv = pos * .5 + .5; gl_Position = vec4(pos, 0., 1.); }
        """
        const val COPY = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            varying vec2 uv;
            uniform samplerExternalOES tex;
            uniform mat4 matrix;
            uniform float gain;
            void main() {
                vec3 c = texture2D(tex, (matrix * vec4(uv, 0., 1.)).xy).rgb;
                if (gain > 1.) c = pow(min(pow(c, vec3(2.2)) * gain, 1.), vec3(1. / 2.2));
                gl_FragColor = vec4(c, 1.);
            }
        """
        const val SHOW = """
            precision highp float;
            varying vec2 uv;
            uniform sampler2D tex;
            uniform vec2 px;
            uniform float zebra;
            uniform float phase;
            uniform vec4 peak;
            float luma(vec2 d) { return dot(texture2D(tex, uv + d * px).rgb, vec3(.2126, .7152, .0722)); }
            void main() {
                vec3 c = texture2D(tex, uv).rgb;
                if (peak.a < 5.) {
                    // Difference over 1 px compared with 3 px: sharp edges change fast, soft ones do not.
                    float gx = luma(vec2(1., 0.)) - luma(vec2(-1., 0.));
                    float gy = luma(vec2(0., 1.)) - luma(vec2(0., -1.));
                    float wx = luma(vec2(3., 0.)) - luma(vec2(-3., 0.));
                    float wy = luma(vec2(0., 3.)) - luma(vec2(0., -3.));
                    float fine = length(vec2(gx, gy));
                    float wide = length(vec2(wx, wy));
                    if (fine > peak.a * .5 && fine > wide * .45) c = peak.rgb;
                }
                if (dot(texture2D(tex, uv).rgb, vec3(.2126, .7152, .0722)) >= zebra - .003) {
                    float s = mod((gl_FragCoord.x + gl_FragCoord.y) / 22. + phase, 1.);
                    c = s < .5 ? vec3(0.) : c;
                }
                gl_FragColor = vec4(c, 1.);
            }
        """
    }
}
