package com.rdskillslab.ocr.engine

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class LineCrop(
    val data: FloatArray, // [height * width]
    val height: Int,
    val width: Int,
)

data class PaddedBatch(
    val data: FloatArray, // [B * 1 * H * W]
    val batchSize: Int,
    val height: Int,
    val maxWidth: Int,
    val widths: LongArray,
)

object RecPreproc {
    const val LINE_HEIGHT = 32
    const val PAD_Y = 0.2f
    const val PAD_X = 0.3f
    const val WIDTH_MULTIPLE = 8

    private fun percentiles2_50_98(gray: GrayImage, x0: Int, y0: Int, x1: Int, y1: Int): Triple<Double, Double, Double> {
        val hist = IntArray(256)
        var n = 0
        for (y in y0 until y1) {
            val row = y * gray.width
            for (x in x0 until x1) {
                hist[gray.pixels[row + x].toInt() and 0xFF]++
                n++
            }
        }
        if (n == 0) return Triple(0.0, 255.0, 255.0)
        val cum = IntArray(256)
        var running = 0
        for (v in 0..255) {
            running += hist[v]
            cum[v] = running
        }
        fun searchRight(target: Int): Int {
            var lo = 0
            var hi = 256
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (cum[mid] <= target) lo = mid + 1 else hi = mid
            }
            return lo
        }
        fun pct(q: Double): Double {
            val x = q * (n - 1)
            val i = floor(x).toInt()
            val g = x - i
            val lo = searchRight(i).toDouble()
            val hi = searchRight(min(i + 1, n - 1)).toDouble()
            val d = hi - lo
            return if (g >= 0.5) hi - d * (1.0 - g) else lo + d * g
        }
        return Triple(pct(0.02), pct(0.5), pct(0.98))
    }

    fun isDarkLine(gray: GrayImage, box: FloatArray): Boolean {
        val x0 = max(0, box[0].toInt())
        val y0 = max(0, box[1].toInt())
        val x1 = min(gray.width, box[2].toInt() + 1)
        val y1 = min(gray.height, box[3].toInt() + 1)
        if (x1 <= x0 || y1 <= y0) return false
        val (lo, med, hi) = percentiles2_50_98(gray, x0, y0, x1, y1)
        return (hi - med) > 2.0 * (med - lo) + 8.0
    }

    fun cropLine(
        gray: GrayImage,
        box: FloatArray,
        height: Int = LINE_HEIGHT,
        padY: Float = PAD_Y,
        padX: Float = PAD_X,
        maxWidth: Int = 4096,
        window: Int = 1,
        darkOverride: Boolean? = null,
    ): LineCrop {
        val effPadY = (window * (1.0f + 2.0f * padY) - 1.0f) / 2.0f
        val effHeight = height * window

        val x0 = box[0]
        val y0 = box[1]
        val x1 = box[2]
        val y1 = box[3]
        val h = max(1.0f, y1 - y0)
        val bigX0 = x0 - padX * h
        val bigX1 = x1 + padX * h
        val bigY0 = y0 - effPadY * h
        val bigY1 = y1 + effPadY * h

        val ix0 = floor(bigX0).toInt()
        val iy0 = floor(bigY0).toInt()
        val ix1 = ceil(bigX1).toInt()
        val iy1 = ceil(bigY1).toInt()
        val cw = max(1, ix1 - ix0)
        val ch = max(1, iy1 - iy0)

        val sx0 = max(0, ix0)
        val sy0 = max(0, iy0)
        val sx1 = min(gray.width, ix1)
        val sy1 = min(gray.height, iy1)

        val dark = darkOverride ?: isDarkLine(gray, box)
        val fillByte: Byte = if (dark) 0 else (-1).toByte() // 0 or 255
        val cropPixels = ByteArray(cw * ch) { fillByte }
        if (sx1 > sx0 && sy1 > sy0) {
            val copyW = sx1 - sx0
            for (sy in sy0 until sy1) {
                val srcOff = sy * gray.width + sx0
                val dstOff = (sy - iy0) * cw + (sx0 - ix0)
                System.arraycopy(gray.pixels, srcOff, cropPixels, dstOff, copyW)
            }
        }
        val cropGray = GrayImage(cw, ch, cropPixels)
        val outW = max(WIDTH_MULTIPLE, min(maxWidth, (cw.toDouble() * effHeight / ch).roundToInt()))
        val resized = ImageOps.resize(cropGray, outW, effHeight, forceBilinear = ch <= effHeight)
        val ink = FloatArray(effHeight * outW)
        for (i in ink.indices) {
            val v = (resized.pixels[i].toInt() and 0xFF) / 255.0f
            ink[i] = if (dark) v else (1.0f - v)
        }
        return LineCrop(ink, effHeight, outW)
    }

    fun widthBatches(
        widths: IntArray,
        maxBatch: Int = 64,
        maxRatio: Float = 1.3f,
        minWidth: Int = 64,
        maxArea: Int = 64 * 640,
    ): List<IntArray> {
        val order = widths.indices.sortedBy { widths[it] }
        val batches = ArrayList<MutableList<Int>>()
        for (i in order) {
            val last = batches.lastOrNull()
            val curW = max(widths[i], minWidth)
            if (last != null &&
                last.size < maxBatch &&
                curW <= maxRatio * max(widths[last[0]], minWidth) &&
                (last.size + 1) * curW <= maxArea
            ) {
                last.add(i)
            } else {
                batches.add(mutableListOf(i))
            }
        }
        return batches.map { it.toIntArray() }
    }

    fun padBatch(lines: List<LineCrop>, multiple: Int = WIDTH_MULTIPLE): PaddedBatch {
        val h = lines[0].height
        val rawMaxW = lines.maxOf { it.width }
        val wm = ceil(rawMaxW.toDouble() / multiple).toInt() * multiple
        val b = lines.size
        val out = FloatArray(b * h * wm)
        val widths = LongArray(b)
        for (i in lines.indices) {
            val crop = lines[i]
            widths[i] = crop.width.toLong()
            val batchOff = i * h * wm
            for (y in 0 until h) {
                System.arraycopy(crop.data, y * crop.width, out, batchOff + y * wm, crop.width)
            }
        }
        return PaddedBatch(out, b, h, wm, widths)
    }
}
