package app.camratio.gl

import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import app.camratio.photo.DepthMap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max

/** A photo with its depth, ready to be drawn from slightly different viewpoints. */
class Photo3d(val picture: Bitmap, val depth: DepthMap)

/** Draws a [Photo3d]. Needs a current OpenGL context; the screen and the clip encoder both use it. */
class ParallaxScene(private val photo: Photo3d) {
    private var program = 0
    private var picture = 0
    private var depth = 0
    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    fun setup() {
        program = GLES20.glCreateProgram()
        for ((kind, code) in listOf(GLES20.GL_VERTEX_SHADER to VERTEX, GLES20.GL_FRAGMENT_SHADER to FRAGMENT)) {
            val s = GLES20.glCreateShader(kind)
            GLES20.glShaderSource(s, code)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] == 1) { "Shader failed: ${GLES20.glGetShaderInfoLog(s)}" }
            GLES20.glAttachShader(program, s)
        }
        GLES20.glLinkProgram(program)
        val id = IntArray(2)
        GLES20.glGenTextures(2, id, 0)
        picture = id[0]
        depth = id[1]
        bind(picture)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, photo.picture, 0)
        bind(depth)
        val d = spread(photo.depth)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, photo.depth.w, photo.depth.h, 0,
            GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, d,
        )
    }

    private fun bind(t: Int) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t)
        for ((k, v) in listOf(
            GLES20.GL_TEXTURE_MIN_FILTER to GLES20.GL_LINEAR, GLES20.GL_TEXTURE_MAG_FILTER to GLES20.GL_LINEAR,
            GLES20.GL_TEXTURE_WRAP_S to GLES20.GL_CLAMP_TO_EDGE, GLES20.GL_TEXTURE_WRAP_T to GLES20.GL_CLAMP_TO_EDGE,
        )) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, k, v)
    }

    /** Near things grow by a pixel or two, so their edges move with them and not with the background. */
    private fun spread(d: DepthMap): ByteBuffer {
        val out = ByteBuffer.allocateDirect(d.w * d.h)
        for (y in 0 until d.h) for (x in 0 until d.w) {
            var m = 0f
            for (v in -2..2) for (u in -2..2) {
                val xx = x + u
                val yy = y + v
                if (xx in 0 until d.w && yy in 0 until d.h) m = max(m, d.v[yy * d.w + xx])
            }
            out.put((m * 255).toInt().toByte())
        }
        out.position(0)
        return out
    }

    /** [x] and [y] move the viewpoint, -1..1. */
    fun draw(x: Float, y: Float, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, picture)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depth)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "tex"), 0)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "deep"), 1)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "move"), x * .045f, y * .045f)
        val p = GLES20.glGetAttribLocation(program, "pos")
        GLES20.glEnableVertexAttribArray(p)
        GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private companion object {
        const val VERTEX = """
            attribute vec2 pos;
            varying vec2 uv;
            void main() { uv = vec2(pos.x, -pos.y) * .47 + .5; gl_Position = vec4(pos, 0., 1.); }
        """
        const val FRAGMENT = """
            precision highp float;
            varying vec2 uv;
            uniform sampler2D tex;
            uniform sampler2D deep;
            uniform vec2 move;
            vec2 at(float layer) { return uv - (layer - .45) * move; }
            void main() {
                // Walk from the nearest layer to the farthest until the picture is as near as the layer.
                float last = 1.;
                float layer = 1.;
                for (int i = 0; i < 40; i++) {
                    layer = 1. - float(i) / 40.;
                    if (texture2D(deep, at(layer)).r >= layer) break;
                    last = layer;
                }
                float a = layer;
                float b = last;
                for (int i = 0; i < 4; i++) {
                    float m = (a + b) * .5;
                    if (texture2D(deep, at(m)).r >= m) a = m; else b = m;
                }
                gl_FragColor = vec4(texture2D(tex, at(a)).rgb, 1.);
            }
        """
    }
}

/** Shows a [Photo3d] on screen; [view] gives the current viewpoint. */
class ParallaxRenderer(private val scene: ParallaxScene, private val view: () -> Pair<Float, Float>) : GLSurfaceView.Renderer {
    private var w = 1
    private var h = 1
    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) = scene.setup()
    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) { w = width; h = height }
    override fun onDrawFrame(gl: GL10?) = view().let { (x, y) -> scene.draw(x, y, w, h) }
}
