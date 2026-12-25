package app.camratio.core

import kotlin.math.abs

enum class WbPreset(val label: String, val kelvin: Int?) {
    AUTO("Auto", null),
    DAYLIGHT("Daylight", 5500),
    CLOUDY("Cloudy", 6500),
    TUNGSTEN("Tungsten", 2850),
    FLUORESCENT("Fluor.", 4000),
}

/** Colour maths for phones that have no direct Kelvin control. 3x3 matrices are row by row. */
object WhiteBalance {
    /** CIE xy of a light source: Planckian below 4000 K, daylight above, blended in between. */
    fun kelvinToXy(k: Int): Pair<Double, Double> {
        val t = k.toDouble()
        fun planck(): Pair<Double, Double> { // Kim et al. approximation
            val x = if (t <= 4000) -.2661239e9 / (t * t * t) - .2343589e6 / (t * t) + .8776956e3 / t + .179910
            else -3.0258469e9 / (t * t * t) + 2.1070379e6 / (t * t) + .2226347e3 / t + .240390
            val y = when {
                t <= 2222 -> -1.1063814 * x * x * x - 1.34811020 * x * x + 2.18555832 * x - .20219683
                t <= 4000 -> -.9549476 * x * x * x - 1.37418593 * x * x + 2.09137015 * x - .16748867
                else -> 3.0817580 * x * x * x - 5.87338670 * x * x + 3.75112997 * x - .37001483
            }
            return x to y
        }
        fun daylight(): Pair<Double, Double> {
            val x = if (t <= 7000) -4.6070e9 / (t * t * t) + 2.9678e6 / (t * t) + .09911e3 / t + .244063
            else -2.0064e9 / (t * t * t) + 1.9018e6 / (t * t) + .24748e3 / t + .237040
            return x to (-3.000 * x * x + 2.870 * x - .275)
        }
        if (t <= 4000) return planck()
        if (t >= 5000) return daylight()
        val a = planck()
        val b = daylight()
        val m = (t - 4000) / 1000
        return (a.first + (b.first - a.first) * m) to (a.second + (b.second - a.second) * m)
    }

    fun mul(m: DoubleArray, v: DoubleArray) =
        DoubleArray(3) { m[it * 3] * v[0] + m[it * 3 + 1] * v[1] + m[it * 3 + 2] * v[2] }

    fun mul3(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { i ->
        (0..2).sumOf { a[i / 3 * 3 + it] * b[it * 3 + i % 3] }
    }

    /** Mix of the two factory calibrations, by reciprocal temperature as the DNG format defines. */
    fun interpolate(warm: DoubleArray, warmK: Int, cool: DoubleArray, coolK: Int, k: Int): DoubleArray {
        if (abs(warmK - coolK) < 50) return cool
        val g = ((1.0 / k - 1.0 / coolK) / (1.0 / warmK - 1.0 / coolK)).coerceIn(0.0, 1.0)
        return DoubleArray(9) { warm[it] * g + cool[it] * (1 - g) }
    }

    /** Red, green and blue gains that make light of [k] kelvin look neutral. [xyzToCamera] is the sensor's matrix. */
    fun gains(xyzToCamera: DoubleArray, k: Int): FloatArray {
        val (x, y) = kelvinToXy(k)
        val neutral = mul(xyzToCamera, doubleArrayOf(x / y, 1.0, (1 - x - y) / y))
        val g = DoubleArray(3) { 1 / neutral[it].coerceAtLeast(.02) }
        val min = g.min()
        return FloatArray(3) { (g[it] / min).toFloat().coerceIn(1f, 8f) }
    }

    /** XYZ with a D50 white to linear sRGB. */
    val d50ToSrgb = doubleArrayOf(
        3.1338561, -1.6168667, -.4906146,
        -.9787684, 1.9161415, .0334540,
        .0719453, -.2289914, 1.4052427,
    )
}
