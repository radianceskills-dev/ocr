package com.rdskillslab.ocr.engine

typealias Quad = Array<FloatArray>

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure-Kotlin page skew estimation (row-sharpness search) shared by Indra and Hybrid modes.
 * Extracted from IndraOcrEngine so OCRia modes can deskew without any Indra weights.
 */
object Deskew {

    const val DESKEW_MIN = 0.3f

    private fun rowSharpness(ink: GrayImage, degrees: Float): Double {
        val rot = if (degrees == 0f) ink else ImageOps.rotateAngle(ink, degrees)
        val w = rot.width
        val h = rot.height
        val rowSums = LongArray(h)
        for (y in 0 until h) {
            var s = 0L
            val off = y * w
            for (x in 0 until w) s += (rot.pixels[off + x].toInt() and 0xFF)
            rowSums[y] = s
        }
        var total = 0.0
        for (y in 1 until h) {
            val d = (rowSums[y] - rowSums[y - 1]).toDouble()
            total += d * d
        }
        return total
    }

    private fun inkThumb(gray: GrayImage, side: Int): GrayImage {
        val s = side.toFloat() / max(gray.height, gray.width)
        val nw = max(1, (gray.width * s).roundToInt())
        val nh = max(1, (gray.height * s).roundToInt())
        val small = ImageOps.resize(gray, nw, nh)
        val inv = ByteArray(small.pixels.size) { i -> (255 - (small.pixels[i].toInt() and 0xFF)).toByte() }
        return GrayImage(nw, nh, inv)
    }

    /** Estimated counter-clockwise deskew angle in degrees (0 when the page is blank). */
    fun estimateSkew(gray: GrayImage, side: Int = 800): Float {
        val fine = inkThumb(gray, side)
        if (fine.mean() < 0.003 * 255.0) return 0f
        val coarse = inkThumb(gray, side / 2)
        val coarseAngles = ArrayList<Float>()
        var a = -45.0f
        while (a <= 45.001f) {
            coarseAngles.add(a)
            a += 2.0f
        }
        val coarseScores = coarseAngles.map { rowSharpness(coarse, it) }
        val top2 = coarseScores.indices.sortedByDescending { coarseScores[it] }.take(2)
        val starts = linkedSetOf(0.0f)
        for (i in top2) starts.add(coarseAngles[i])

        val seen = LinkedHashMap<Float, Double>()
        for (a0 in starts) {
            var ang = a0 - 2.0f
            while (ang <= a0 + 2.001f) {
                val rounded = (ang * 10f).roundToInt() / 10f
                if (!seen.containsKey(rounded)) {
                    seen[rounded] = rowSharpness(fine, rounded)
                }
                ang += 0.5f
            }
        }
        val a1 = seen.entries.maxByOrNull { it.value }?.key ?: 0f
        var bestAng = a1
        var bestScore = Double.NEGATIVE_INFINITY
        var ang = a1 - 0.5f
        while (ang <= a1 + 0.501f) {
            val rounded = (ang * 10f).roundToInt() / 10f
            val sc = rowSharpness(fine, rounded)
            if (sc > bestScore) {
                bestScore = sc
                bestAng = rounded
            }
            ang += 0.1f
        }
        return bestAng
    }

    /** Maps one point from a deskewed frame back into the pre-rotation frame (same size). */
    fun unrotatePoint(x: Float, y: Float, degrees: Float, w: Float, h: Float): FloatArray {
        val rad = Math.toRadians((-degrees).toDouble())
        val cosA = Math.cos(rad)
        val sinA = Math.sin(rad)
        val cx = w / 2.0
        val cy = h / 2.0
        val dx = x - cx
        val dy = y - cy
        return floatArrayOf(
            (cx + dx * cosA + dy * sinA).toFloat().coerceIn(0f, w),
            (cy - dx * sinA + dy * cosA).toFloat().coerceIn(0f, h),
        )
    }

    fun unrotateQuad(q: Quad, degrees: Float, w: Float, h: Float): Quad =
        Array(4) { i -> unrotatePoint(q[i][0], q[i][1], degrees, w, h) }
}
