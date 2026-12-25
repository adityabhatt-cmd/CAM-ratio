package app.camratio

import android.app.ActivityManager
import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import app.camratio.camera.Burst
import app.camratio.camera.BurstLimits
import app.camratio.camera.CameraEngine
import app.camratio.camera.Darkroom
import app.camratio.camera.PhotoSaver
import app.camratio.core.Pt
import app.camratio.core.tapInPhoto
import app.camratio.gl.ClipEncoder
import app.camratio.gl.Photo3d
import app.camratio.photo.DepthEstimator
import app.camratio.photo.Finishing
import app.camratio.photo.PanoStitcher
import app.camratio.photo.Portrait
import java.io.File
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Everything about one press of the shutter that the finished photo needs. */
data class Take(
    val mode: Mode, val turn: Int, val sensorTurn: Int, val ratio: Float, val tap: Pt?, val equivMm: Float,
    val focal: Float, val aperture: Float, val at: Date = Date(),
)

/** Makes and saves the finished photos of the automatic modes. One at a time, to keep memory low. */
class Studio(private val app: Application, private val saver: PhotoSaver) {
    private val memory = app.getSystemService(ActivityManager::class.java)
    private val heapMb = memory.largeMemoryClass
    private val ramGb = ActivityManager.MemoryInfo().also(memory::getMemoryInfo).totalMem / 1e9f
    private val cores = Runtime.getRuntime().availableProcessors()
    private val basic = ramGb < 3.7f || heapMb < 384 || cores < 6

    val limits = BurstLimits(
        frames = if (basic) 5 else if (ramGb < 7) 8 else 12,
        pixels = if (heapMb < 256) 5_100_000 else if (basic) 8_400_000 else 13_000_000,
    )
    private val editPixels = if (basic) 6_000_000L else 12_600_000L
    private val depth = DepthEstimator(app, small = basic)
    private val bench = Mutex()

    /** [picture3d] is set for 3D photos. */
    class Made(val saved: List<Uri>, val picture3d: Photo3d? = null, val name: String = "")

    /** [freed] runs as soon as the camera can take the next burst. */
    suspend fun make(burst: Burst, take: Take, engine: CameraEngine, freed: () -> Unit): Made = withContext(Dispatchers.Default) {
        bench.withLock {
            val upright = (take.sensorTurn + take.turn) % 360
            val started = System.nanoTime()
            val jpeg = try {
                Darkroom.develop(burst, if (take.mode == Mode.NIGHT) Finishing.NIGHT else Finishing.DAY, take.ratio, upright)
            } finally {
                engine.giveBack(burst)
                freed()
            }
            Log.i("CamRatio", "${take.mode}: ${burst.images.size} frames in ${(System.nanoTime() - started) / 1_000_000} ms")
            val info = PhotoSaver.Info(upright, burst.iso, burst.ns, take.focal, take.aperture, take.equivMm, take.at)
            val base = when (take.mode) { Mode.NIGHT -> "_NIGHT"; Mode.PORTRAIT -> "_ORIGINAL"; else -> "" }
            val original = saver.saveJpeg(saver.name(base, take.at), info) { it.write(jpeg) }
            when (take.mode) {
                Mode.PORTRAIT -> Made(listOf(portrait(jpeg, upright, take, info), original))
                Mode.THREE_D -> {
                    val b = Darkroom.upright(jpeg, upright, 2_600_000)
                    Made(listOf(original), Photo3d(b, depth.run(b)), saver.name("_3D", take.at))
                }
                else -> Made(listOf(original))
            }
        }
    }

    private fun portrait(jpeg: ByteArray, upright: Int, take: Take, info: PhotoSaver.Info): Uri {
        val b = Darkroom.upright(jpeg, upright, editPixels)
        val map = depth.run(b)
        val w = b.width and 1.inv()
        val h = b.height and 1.inv()
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        b.recycle()
        val tap = take.tap?.let { tapInPhoto(it, take.turn, w.toFloat() / h) }
        Portrait.blur(px, w, h, map, tap)
        return save(px, w, h, saver.name("_PORTRAIT", take.at), info.copy(turn = 0))
    }

    suspend fun clip(photo: Photo3d, name: String): Uri = withContext(Dispatchers.Default) {
        val file = File.createTempFile("clip", ".mp4", app.cacheDir)
        try {
            ClipEncoder.make(photo, file)
            saver.saveVideo(name, file)
        } finally {
            file.delete()
        }
    }

    /** Sharp enough for a big print, small enough for this phone. */
    fun panoWidth(preview: Int) = if (BuildConfig.DEPTH_SIDE > 0) 360 else minOf(preview, if (basic) 720 else 1080)

    suspend fun panorama(s: PanoStitcher, take: Take): Uri? = withContext(Dispatchers.Default) {
        bench.withLock {
            val r = s.finish() ?: return@withLock null
            save(r.px, r.w, r.h, saver.name("_PANO", take.at), PhotoSaver.Info(0, focal = take.focal, aperture = take.aperture, taken = take.at))
        }
    }

    private fun save(px: IntArray, w: Int, h: Int, name: String, info: PhotoSaver.Info): Uri {
        val b = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        try {
            return saver.saveJpeg(name, info) { check(b.compress(Bitmap.CompressFormat.JPEG, 96, it)) { "JPEG failed" } }
        } finally {
            b.recycle()
        }
    }

    fun report() = "Burst: up to ${limits.frames} frames of ${limits.pixels / 1_000_000} MP (memory ${"%.1f".format(ramGb)} GB, app limit $heapMb MB, $cores cores)"
}
