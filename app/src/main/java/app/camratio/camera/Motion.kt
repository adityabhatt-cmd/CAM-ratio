package app.camratio.camera

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import app.camratio.BuildConfig
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sqrt

/** Where the camera points and how much it shakes. */
class Motion(private val sensors: SensorManager) : SensorEventListener {
    private val gyro = sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val turning = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        ?: sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    val canAim get() = turning != null

    /** Radians, clockwise positive. Keeps counting past a full turn. The simulator cannot turn, so its build pretends to. */
    val yaw get() = if (BuildConfig.DEPTH_SIDE > 0) SystemClock.elapsedRealtime() % 1_000_000 * 6e-6f else measured
    @Volatile private var measured = 0f
    /** Radians, up positive. */
    @Volatile var pitch = 0f; private set
    /** Radians a second, smoothed. */
    @Volatile var speed = 0f; private set
    private var hasYaw = false
    private var movedAt = 0L
    private var seenAt = 0L

    /** Resting on something or on a tripod: no hand is this still. */
    val steady get() = gyro != null && seenAt > 0 && movedAt < seenAt - 700

    fun start() {
        movedAt = SystemClock.elapsedRealtime()
        seenAt = 0
        gyro?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    /** Aiming is only needed for panoramas and 3D, and costs a little battery. */
    fun aim(on: Boolean) {
        if (turning == null) return
        sensors.unregisterListener(this, turning)
        hasYaw = false
        if (on) sensors.registerListener(this, turning, SensorManager.SENSOR_DELAY_GAME)
    }

    fun stop() = sensors.unregisterListener(this)

    override fun onSensorChanged(e: SensorEvent) {
        if (e.sensor.type == Sensor.TYPE_GYROSCOPE) {
            seenAt = SystemClock.elapsedRealtime()
            val rate = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
            speed += (rate - speed) * .3f
            if (rate > STILL) movedAt = seenAt
            return
        }
        val m = FloatArray(9)
        SensorManager.getRotationMatrixFromVector(m, e.values)
        // The camera looks along the phone's -z axis.
        val east = -m[2]
        val north = -m[5]
        pitch = asin((-m[8]).coerceIn(-1f, 1f))
        if (abs(pitch) > 1.3f) return // straight up or down there is no left or right
        val now = atan2(east, north)
        if (!hasYaw) {
            measured = now
            hasYaw = true
            return
        }
        var d = (now - measured) % (2 * PI.toFloat())
        if (d > PI) d -= 2 * PI.toFloat()
        if (d < -PI) d += 2 * PI.toFloat()
        measured += d
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit

    private companion object { const val STILL = .012f }
}
