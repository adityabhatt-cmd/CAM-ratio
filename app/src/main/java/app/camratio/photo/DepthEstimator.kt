package app.camratio.photo

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import app.camratio.BuildConfig
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Works out depth from a single picture with the Depth Anything V2 Small model, on the phone itself.
 * It needs no second lens and no depth sensor, so it runs on any phone.
 */
class DepthEstimator(private val context: Context, private val small: Boolean) {
    private var session: OrtSession? = null

    @Synchronized
    fun run(upright: Bitmap): DepthMap {
        val env = OrtEnvironment.getEnvironment().apply { setTelemetry(false) }
        val s = session ?: open(env).also { session = it }
        val long = BuildConfig.DEPTH_SIDE.takeIf { it > 0 }?.toFloat() ?: if (small) 392f else 518f
        val k = long / max(upright.width, upright.height)
        val w = (upright.width * k / 14).roundToInt().coerceAtLeast(4) * 14
        val h = (upright.height * k / 14).roundToInt().coerceAtLeast(4) * 14
        val px = IntArray(w * h)
        // Halving steps first: one big jump would skip pixels and hide thin objects.
        var b = upright
        while (b.width > w * 3) b = Bitmap.createScaledBitmap(b, b.width / 2, b.height / 2, true)
        Bitmap.createScaledBitmap(b, w, h, true).copy(Bitmap.Config.ARGB_8888, false).getPixels(px, 0, w, 0, 0, w, h)
        val input = FloatArray(w * h * 3)
        for (i in px.indices) {
            input[i] = ((px[i] shr 16 and 255) / 255f - .485f) / .229f
            input[i + w * h] = ((px[i] shr 8 and 255) / 255f - .456f) / .224f
            input[i + 2 * w * h] = ((px[i] and 255) / 255f - .406f) / .225f
        }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, h.toLong(), w.toLong())).use { t ->
            s.run(mapOf(s.inputNames.first() to t)).use { r ->
                val out = r[0] as OnnxTensor
                val shape = out.info.shape
                val raw = FloatArray(out.floatBuffer.remaining()).also { out.floatBuffer.get(it) }
                return DepthMap.of(raw, shape[shape.size - 1].toInt(), shape[shape.size - 2].toInt())
            }
        }
    }

    private fun open(env: OrtEnvironment): OrtSession {
        val file = File(context.noBackupFilesDir, "depth-v2s.onnx")
        if (!file.exists()) {
            val part = File(file.path + ".part")
            context.assets.open("depth.onnx").use { i -> part.outputStream().use { i.copyTo(it) } }
            part.renameTo(file)
        }
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        }
        return env.createSession(file.path, options)
    }
}
