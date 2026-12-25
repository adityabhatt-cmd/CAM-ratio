package app.camratio

import android.app.Application
import android.os.Build
import java.io.File
import java.util.Date

/** Keeps the last crash on the phone, so it can be shared after the app opens again. Nothing is sent anywhere. */
class CamRatioApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                crashFile.writeText(
                    "Cam Ratio ${BuildConfig.VERSION_NAME}, ${Build.MANUFACTURER} ${Build.MODEL}, " +
                        "Android ${Build.VERSION.RELEASE}\n${Date()}\nThread: ${thread.name}\n\n${error.stackTraceToString()}",
                )
            }
            next?.uncaughtException(thread, error)
        }
    }

    val crashFile get() = File(filesDir, "last-crash.txt")
}
