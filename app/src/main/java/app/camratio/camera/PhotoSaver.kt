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

    /** What to note inside a photo that the app put together itself. */
    data class Info(
        val turn: Int, val iso: Int = 0, val ns: Long = 0, val focal: Float = 0f, val aperture: Float = 0f, val equivMm: Float = 0f,
        val taken: Date = Date(),
    )

    fun name(kind: String, at: Date) = "CamRatio_${SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(at)}$kind"

    /** Saves a finished JPEG with its details. [Info.turn] is how far a gallery must turn it to be upright. */
    fun saveJpeg(name: String, info: Info, body: (OutputStream) -> Unit): Uri {
        val temp = File.createTempFile("photo", ".jpg", context.cacheDir)
        try {
            temp.outputStream().buffered().use(body)
            ExifInterface(temp).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, exifOrientation(info.turn).toString())
                setAttribute(ExifInterface.TAG_MAKE, android.os.Build.MANUFACTURER)
                setAttribute(ExifInterface.TAG_MODEL, android.os.Build.MODEL)
                setAttribute(ExifInterface.TAG_SOFTWARE, "Cam Ratio")
                val at = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(info.taken)
                val zone = SimpleDateFormat("XXX", Locale.US).format(info.taken)
                for (t in listOf(ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED)) setAttribute(t, at)
                for (t in listOf(ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL)) setAttribute(t, zone)
                if (info.iso > 0) setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, info.iso.toString())
                if (info.ns > 0) setAttribute(ExifInterface.TAG_EXPOSURE_TIME, (info.ns / 1e9).toString())
                if (info.focal > 0) setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "${(info.focal * 1000).toInt()}/1000")
                if (info.aperture > 0) setAttribute(ExifInterface.TAG_F_NUMBER, info.aperture.toString())
                if (info.equivMm > 0) setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, Math.round(info.equivMm).toString())
                saveAttributes()
            }
            return write("$name.jpg", "image/jpeg") { out -> temp.inputStream().use { it.copyTo(out) } }
        } finally {
            temp.delete()
        }
    }

    fun saveVideo(name: String, file: File): Uri =
        write("$name.mp4", "video/mp4", MediaStore.Video.Media.EXTERNAL_CONTENT_URI) { out -> file.inputStream().use { it.copyTo(out) } }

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

    private fun write(name: String, mime: String, into: Uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI, body: (OutputStream) -> Unit): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/CamRatio")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(into, values) ?: error("Storage refused the photo")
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
