package app.camratio.gl

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.view.Surface
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Films a 3D photo from a slowly circling viewpoint, so it can be shared with anyone as a normal video. */
object ClipEncoder {
    private const val FPS = 30
    private const val FRAMES = 105

    fun make(photo: Photo3d, out: File) {
        val wide = photo.picture.width > photo.picture.height
        val ratio = photo.picture.width.toFloat() / photo.picture.height
        var failure: Exception? = null
        for (short in intArrayOf(1080, 720)) {
            val w = if (wide) (short * ratio).toInt() / 16 * 16 else short / 16 * 16
            val h = if (wide) short / 16 * 16 else (short / ratio).toInt() / 16 * 16
            try {
                return film(photo, out, w, h)
            } catch (e: Exception) {
                failure = e // some phones have no encoder for the larger size
                out.delete()
            }
        }
        throw failure!!
    }

    private fun film(photo: Photo3d, out: File, w: Int, h: Int) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, w * h * 7)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        var egl: Egl? = null
        var muxer: MediaMuxer? = null
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            codec.start()
            egl = Egl(surface)
            val scene = ParallaxScene(photo).apply { setup() }
            muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val info = MediaCodec.BufferInfo()
            var track = -1
            fun drain(end: Boolean) {
                while (true) {
                    val i = codec.dequeueOutputBuffer(info, if (end) 100_000 else 0)
                    if (i == MediaCodec.INFO_TRY_AGAIN_LATER) { if (end) continue else return }
                    if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                    }
                    if (i < 0) continue
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0 && track >= 0) {
                        muxer.writeSampleData(track, codec.getOutputBuffer(i)!!, info)
                    }
                    codec.releaseOutputBuffer(i, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
            for (f in 0 until FRAMES) {
                val t = 2 * PI * f / FRAMES
                scene.draw(sin(t).toFloat(), cos(t).toFloat() * .45f, w, h)
                egl.show(f * 1_000_000_000L / FPS)
                drain(false)
            }
            codec.signalEndOfInputStream()
            drain(true)
            muxer.stop()
        } finally {
            runCatching { egl?.close() }
            runCatching { codec.stop() }
            codec.release()
            runCatching { muxer?.release() }
        }
    }

    private class Egl(private val surface: Surface) {
        private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        private val context: android.opengl.EGLContext
        private val window: android.opengl.EGLSurface

        init {
            val v = IntArray(2)
            check(EGL14.eglInitialize(display, v, 0, v, 1)) { "No EGL" }
            val configs = arrayOfNulls<EGLConfig>(1)
            val n = IntArray(1)
            EGL14.eglChooseConfig(
                display,
                intArrayOf(
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
                ),
                0, configs, 0, 1, n, 0,
            )
            check(n[0] > 0) { "No video surface" }
            context = EGL14.eglCreateContext(
                display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
            )
            window = EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
            check(EGL14.eglMakeCurrent(display, window, window, context)) { "No video context" }
        }

        fun show(ns: Long) {
            EGLExt.eglPresentationTimeANDROID(display, window, ns)
            check(EGL14.eglSwapBuffers(display, window)) { "Frame lost" }
        }

        fun close() {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, window)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
            surface.release()
        }
    }
}
