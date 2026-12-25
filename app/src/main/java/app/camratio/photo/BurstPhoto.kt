package app.camratio.photo

/** Turns a burst into a finished picture. [read] fills a buffer with frame n, so only a few are in memory at once. */
object BurstPhoto {
    /** Frames 0 until [normal] share one exposure. Any after that are [darkStops] darker. */
    fun develop(count: Int, normal: Int, darkStops: Float, look: Finishing, w: Int, h: Int, read: (Int, Yuv) -> Unit): Yuv {
        // The sharpest of the first few becomes the reference.
        val tries = minOf(3, normal)
        var best = Yuv(w, h)
        var spare = Yuv(w, h)
        read(0, best)
        var bestAt = 0
        var bestScore = BurstMerger.sharpness(best)
        for (i in 1 until tries) {
            read(i, spare)
            val s = BurstMerger.sharpness(spare)
            if (s > bestScore * 1.02) {
                bestScore = s
                bestAt = i
                val t = best; best = spare; spare = t
            }
        }
        val merger = BurstMerger(best)
        for (i in 0 until normal) if (i != bestAt) {
            read(i, spare)
            merger.add(spare)
        }
        val dark = if (count > normal) {
            read(normal, spare)
            val k = Math.pow(2.0, darkStops / 2.2)
            merger.lineUp(spare, ByteArray(256) { (it * k).toInt().coerceAtMost(255).toByte() })
        } else null
        return Finish.run(merger, w, h, dark, darkStops, look)
    }
}
