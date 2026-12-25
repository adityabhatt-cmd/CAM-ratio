package app.camratio.photo

import java.util.stream.IntStream

/** A picture as the camera delivers it: full-size brightness, half-size colour as V,U pairs (NV21). */
class Yuv(val w: Int, val h: Int, val y: ByteArray = ByteArray(w * h), val vu: ByteArray = ByteArray(w * h / 2)) {
    init { require(w % 2 == 0 && h % 2 == 0) { "Size must be even" } }
}

/** Runs [body] for bands of rows on all processor cores. */
inline fun bands(rows: Int, size: Int = 32, crossinline body: (from: Int, to: Int) -> Unit) {
    IntStream.range(0, (rows + size - 1) / size).parallel().forEach { body(it * size, minOf(rows, (it + 1) * size)) }
}

internal fun ByteArray.u(i: Int) = this[i].toInt() and 255

/** Half-size copy, each pixel the mean of four. */
internal fun halve(src: ByteArray, w: Int, h: Int): ByteArray {
    val hw = w / 2
    val hh = h / 2
    val out = ByteArray(hw * hh)
    bands(hh) { a, b ->
        for (y in a until b) {
            var i = y * 2 * w
            var o = y * hw
            repeat(hw) {
                out[o++] = ((src.u(i) + src.u(i + 1) + src.u(i + w) + src.u(i + w + 1) + 2) shr 2).toByte()
                i += 2
            }
        }
    }
    return out
}
