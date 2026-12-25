package app.camratio.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import android.util.Log
import app.camratio.core.Frame
import app.camratio.photo.BurstPhoto
import app.camratio.photo.Finishing
import app.camratio.photo.Yuv
import app.camratio.photo.bands
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.sqrt

/** Turns camera frames into finished pictures. Slow work, never call it from the screen's thread. */
object Darkroom {
    /** Merges the burst and returns a JPEG, cropped to [ratio] (as viewed) but not yet turned. [turn] is from sensor to upright. */
    fun develop(b: Burst, look: Finishing, ratio: Float, turn: Int): ByteArray {
        val jpegs = if (b.images[0].format == ImageFormat.JPEG) b.images.map { bytes(it.planes[0].buffer) } else null
        val size = jpegs?.let { size(it[0]) } ?: (b.images[0].width to b.images[0].height)
        val w = size.first and 1.inv()
        val h = size.second and 1.inv()
        fun read(i: Int, into: Yuv) = if (jpegs != null) fromJpeg(jpegs[i], into) else copy(b.images[i], into)
        val done = try {
            BurstPhoto.develop(b.images.size, b.normal, b.darkStops, look, w, h, ::read)
        } catch (e: OutOfMemoryError) {
            // Better one plain frame than no photo.
            Log.w("CamRatio", "not enough memory to merge", e)
            Yuv(w, h).also { read(0, it) }
        }
        val c = Frame.crop(w, h, ratio, turn % 180 != 0) ?: intArrayOf(0, 0, w, h)
        val rect = Rect(c[0] and 1.inv(), c[1] and 1.inv(), c[2] and 1.inv(), c[3] and 1.inv())
        // YuvImage wants brightness and colour in one block.
        val all = ByteArray(w * h * 3 / 2)
        System.arraycopy(done.y, 0, all, 0, w * h)
        System.arraycopy(done.vu, 0, all, w * h, w * h / 2)
        val out = ByteArrayOutputStream(rect.width() * rect.height() / 3)
        check(YuvImage(all, ImageFormat.NV21, w, h, null).compressToJpeg(rect, 96, out)) { "JPEG failed" }
        return out.toByteArray()
    }

    /** The JPEG as an upright picture of at most [maxPixels]. */
    fun upright(jpeg: ByteArray, turn: Int, maxPixels: Long): Bitmap {
        val (w, h) = size(jpeg)
        val scale = sqrt(maxPixels.toDouble() / (w.toLong() * h)).coerceAtMost(1.0).toFloat()
        val o = BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit((1 / scale).toInt().coerceAtLeast(1)) }
        val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o) ?: error("Could not read the picture back")
        val k = (w * scale) / b.width
        if (turn == 0 && k > .99f) return b
        val m = Matrix().apply { if (k < .99f) postScale(k, k); postRotate(turn.toFloat()) }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true).also { if (it !== b) b.recycle() }
    }

    private fun size(jpeg: ByteArray): Pair<Int, Int> {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
        return o.outWidth to o.outHeight
    }

    private fun bytes(b: ByteBuffer) = ByteArray(b.remaining()).also(b::get)

    private fun copy(image: Image, to: Yuv) {
        val (yp, up, vp) = image.planes
        bands(to.h, 128) { a, b ->
            val y = yp.buffer.duplicate()
            for (r in a until b) {
                y.position(r * yp.rowStride)
                y.get(to.y, r * to.w, to.w)
            }
        }
        // Colour comes in several layouts. Read both planes row by row, whatever the spacing.
        val n = to.w / 2
        bands(to.h / 2, 64) { a, b ->
            val u = up.buffer.duplicate()
            val v = vp.buffer.duplicate()
            val span = (n - 1) * up.pixelStride + 1
            val ur = ByteArray(span)
            val vr = ByteArray(span)
            for (r in a until b) {
                u.position(r * up.rowStride)
                u.get(ur)
                v.position(r * vp.rowStride)
                v.get(vr)
                var o = r * to.w
                var i = 0
                repeat(n) {
                    to.vu[o++] = vr[i]
                    to.vu[o++] = ur[i]
                    i += up.pixelStride
                }
            }
        }
    }

    private fun fromJpeg(jpeg: ByteArray, to: Yuv) {
        val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: error("Broken frame")
        val rows = 2
        val px = IntArray(to.w * rows)
        for (r in 0 until to.h step rows) {
            b.getPixels(px, 0, to.w, 0, r, to.w, rows)
            for (i in px.indices) {
                val c = px[i]
                val red = c shr 16 and 255
                val green = c shr 8 and 255
                val blue = c and 255
                to.y[r * to.w + i] = ((19595 * red + 38470 * green + 7471 * blue + 32768) shr 16).toByte()
                if (i < to.w && i and 1 == 0) {
                    val o = r / 2 * to.w + i
                    to.vu[o] = (((32768 * red - 27439 * green - 5329 * blue + 32768) shr 16) + 128).coerceIn(0, 255).toByte()
                    to.vu[o + 1] = (((-11059 * red - 21709 * green + 32768 * blue + 32768) shr 16) + 128).coerceIn(0, 255).toByte()
                }
            }
        }
        b.recycle()
    }
}
