package com.rdskillslab.ocr.engine

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Conservative scan cleanup applied to the work-frame grayscale before detection.
 *
 * Only acts on pages whose robust dynamic range is compressed (faint / low-contrast scans):
 * a gentle global contrast stretch that maps the 2nd percentile toward white and the 98th
 * toward black, bringing faint ink closer to the recognizers' training distribution. Pages
 * that already span the full range (clean scans, digital renders) are returned unchanged, so
 * this is a no-op for them and cannot regress good input.
 */
object ScanPreproc {

    /** Robust percentiles (q in 0..1) from a 256-bin histogram, matching RecPreproc's method. */
    private fun percentiles(gray: GrayImage, qs: DoubleArray): DoubleArray {
        val hist = IntArray(256)
        for (p in gray.pixels) hist[p.toInt() and 0xFF]++
        val n = gray.pixels.size
        if (n == 0) return DoubleArray(qs.size) { 0.0 }
        val cum = IntArray(256)
        var running = 0
        for (v in 0..255) { running += hist[v]; cum[v] = running }
        fun searchRight(target: Int): Int {
            var lo = 0; var hi = 256
            while (lo < hi) { val mid = (lo + hi) ushr 1; if (cum[mid] <= target) lo = mid + 1 else hi = mid }
            return lo
        }
        return DoubleArray(qs.size) { qi ->
            val x = qs[qi] * (n - 1)
            val i = floor(x).toInt()
            val g = x - i
            val lo = searchRight(i).toDouble()
            val hi = searchRight(min(i + 1, n - 1)).toDouble()
            val d = hi - lo
            if (g >= 0.5) hi - d * (1.0 - g) else lo + d * g
        }
    }

    /**
     * Return a contrast-normalized copy when the page is faint (p98 - p2 < [faintRange]),
     * otherwise the original [gray] unchanged.
     */
    fun normalize(gray: GrayImage, faintRange: Int = 170): GrayImage {
        val (p2, p98) = percentiles(gray, doubleArrayOf(0.02, 0.98)).let { it[0] to it[1] }
        val range = p98 - p2
        if (range >= faintRange || range < 8.0) return gray
        // Map p2 (ink) -> 20 (near black), p98 (background) -> 235 (near white), clamped.
        val lo = p2
        val hi = p98
        val scale = (235.0 - 20.0) / (hi - lo)
        val out = ByteArray(gray.pixels.size)
        for (i in gray.pixels.indices) {
            val v = gray.pixels[i].toInt() and 0xFF
            val mapped = (20.0 + (v - lo) * scale).roundToInt()
            out[i] = max(0, min(255, mapped)).toByte()
        }
        return GrayImage(gray.width, gray.height, out)
    }
}
