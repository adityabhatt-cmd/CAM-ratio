package app.camratio.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.hardware.camera2.DngCreator
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import app.camratio.core.Frame
import java.io.ByteArrayInputStream
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Writes photos to DCIM/CamRatio. Overlays are never part of the picture data, so they cannot end up in a file. */
class PhotoSaver(private val context: Context) {
    /** [ratio] is width/height as viewed. The JPEG is cropped to it; the RAW file always keeps the full sensor. */
    fun save(shot: Shot, ratio: Float, turn: Int): List<Uri> = try {
        val name = "CamRatio_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        listOfNotNull(
            shot.jpeg?.let { image ->
                val buffer = image.planes[0].buffer
                val bytes = ByteArray(buffer.remaining()).also(buffer::get)
                image.close()
                write("$name.jpg", "image/jpeg") { out -> writeJpeg(bytes, ratio, out) }
            },
            shot.raw?.let { image ->
                write("$name.dng", "image/x-adobe-dng") { out ->
                    DngCreator(shot.chars, shot.result).use {
                        it.setOrientation(exifOrientation((sensorTurn(shot) + turn) % 360))
                        it.writeImage(out, image)
                    }
                }
            },
        )
    } finally {
        runCatching { shot.jpeg?.close() }
        runCatching { shot.raw?.close() }
    }

    private fun sensorTurn(shot: Shot) =
        shot.chars.get(android.hardware.camera2.CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

    private fun exifOrientation(degrees: Int) = when (degrees) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    private fun writeJpeg(bytes: ByteArray, ratio: Float, out: OutputStream) {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        val from = ExifInterface(ByteArrayInputStream(bytes))
        val sideways = from.rotationDegrees % 180 != 0
        // Untouched when the shape already fits, so no quality is lost.
        val crop = Frame.crop(size.outWidth, size.outHeight, ratio, sideways) ?: return out.write(bytes)
        val temp = File.createTempFile("crop", ".jpg", context.cacheDir)
        try {
            @Suppress("DEPRECATION") // the newer call needs Android 12
            val decoder = BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
            val part = decoder.decodeRegion(Rect(crop[0], crop[1], crop[2], crop[3]), BitmapFactory.Options())
            decoder.recycle()
            temp.outputStream().use { part.compress(Bitmap.CompressFormat.JPEG, 97, it) }
            val to = ExifInterface(temp)
            for (tag in keep) from.getAttribute(tag)?.let { to.setAttribute(tag, it) }
            to.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, part.width.toString())
            to.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, part.height.toString())
            to.saveAttributes()
            part.recycle()
            temp.inputStream().use { it.copyTo(out) }
        } finally {
            temp.delete()
        }
    }

    private fun write(name: String, mime: String, body: (OutputStream) -> Unit): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/CamRatio")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Storage refused the photo")
        try {
            resolver.openOutputStream(uri)!!.buffered().use(body)
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null) // never leave a half-written photo in the gallery
            throw e
        }
        return uri
    }

    private companion object {
        val keep = listOf(
            ExifInterface.TAG_ORIENTATION, ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
            ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_SUBSEC_TIME,
            ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, ExifInterface.TAG_APERTURE_VALUE,
            ExifInterface.TAG_SHUTTER_SPEED_VALUE, ExifInterface.TAG_BRIGHTNESS_VALUE,
            ExifInterface.TAG_EXPOSURE_BIAS_VALUE, ExifInterface.TAG_EXPOSURE_PROGRAM, ExifInterface.TAG_EXPOSURE_MODE,
            ExifInterface.TAG_METERING_MODE, ExifInterface.TAG_WHITE_BALANCE, ExifInterface.TAG_FLASH,
            ExifInterface.TAG_COLOR_SPACE, ExifInterface.TAG_DIGITAL_ZOOM_RATIO,
        )
    }
}
