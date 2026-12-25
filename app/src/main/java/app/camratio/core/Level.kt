package app.camratio.core

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sqrt

/** How the phone is held, from the gravity sensor. Angles are in degrees. */
data class Attitude(
    /** 0, 90, 180 or 270: clockwise turn from upright. */
    val orientation: Int = 0,
    /** Tilt away from [orientation], clockwise positive. */
    val roll: Float = 0f,
    /** Camera above (+) or below (-) the horizon. */
    val pitch: Float = 0f,
) {
    val landscape get() = orientation % 180 != 0
    val levelRoll get() = abs(roll) < LEVEL
    val levelPitch get() = abs(pitch) < LEVEL
    val level get() = levelRoll && levelPitch

    companion object { const val LEVEL = .6f }
}

object Level {
    fun from(gx: Float, gy: Float, gz: Float, last: Attitude): Attitude {
        val g = sqrt(gx * gx + gy * gy + gz * gz)
        if (g < 1f) return last
        val pitch = Math.toDegrees(asin((-gz / g).coerceIn(-1f, 1f)).toDouble()).toFloat()
        // Pointing nearly straight up or down, roll means nothing. Keep the last orientation.
        if (abs(pitch) > 70) return Attitude(last.orientation, 0f, pitch)
        val turn = (Math.toDegrees(atan2(-gx, gy).toDouble()).toFloat() + 360) % 360
        // Needs to pass 55 degrees, not 45, before the screen icons turn.
        val stay = abs(delta(turn, last.orientation)) < 55
        val orientation = if (stay) last.orientation else (((turn + 45) / 90).toInt() % 4) * 90
        return Attitude(orientation, delta(turn, orientation), pitch)
    }

    private fun delta(turn: Float, orientation: Int): Float {
        val d = (turn - orientation + 540) % 360 - 180
        return d
    }
}
