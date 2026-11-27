package com.rdskillslab.ocr.engine

import android.graphics.Bitmap
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class ConnectedComponents(
    val count: Int, // includes background 0; components are 1..count-1
    val labels: IntArray,
    val areas: IntArray,
    val lefts: IntArray,
    val tops: IntArray,
    val widths: IntArray,
    val heights: IntArray,
)

object ImageOps {

    /** Convert an Android [Bitmap] to [GrayImage] using BT.601 luminance. */
    fun bitmapToGray(bitmap: Bitmap): GrayImage {
        val w = bitmap.width
        val h = bitmap.height
        val argb = IntArray(w * h)
        bitmap.getPixels(argb, 0, w, 0, 0, w, h)
        val out = ByteArray(w * h)
        for (i in argb.indices) {
            val c = argb[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            // OpenCV RGB2GRAY: 0.299*R + 0.587*G + 0.114*B
            val y = (77 * r + 150 * g + 29 * b + 128) ushr 8
            out[i] = y.coerceIn(0, 255).toByte()
        }
        return GrayImage(w, h, out)
    }

    /**
     * Resize grayscale image. Uses area averaging when shrinking (matching cv2.INTER_AREA)
     * and bilinear interpolation when enlarging (matching cv2.INTER_LINEAR).
     */
    fun resize(src: GrayImage, dstW: Int, dstH: Int, forceBilinear: Boolean = false): GrayImage {
        if (src.width == dstW && src.height == dstH) return src
        return if (!forceBilinear && dstW < src.width && dstH < src.height) {
            resizeArea(src, dstW, dstH)
        } else {
            resizeBilinear(src, dstW, dstH)
        }
    }

    fun resizeBilinear(src: GrayImage, dstW: Int, dstH: Int): GrayImage {
        val out = ByteArray(dstW * dstH)
        val scaleX = src.width.toFloat() / dstW
        val scaleY = src.height.toFloat() / dstH
        val maxX = src.width - 1
        val maxY = src.height - 1
        for (y in 0 until dstH) {
            val fy = ((y + 0.5f) * scaleY - 0.5f).coerceIn(0f, maxY.toFloat())
            val y0 = floor(fy).toInt()
            val y1 = min(y0 + 1, maxY)
            val wy = fy - y0
            val row0 = y0 * src.width
            val row1 = y1 * src.width
            val dstRow = y * dstW
            for (x in 0 until dstW) {
                val fx = ((x + 0.5f) * scaleX - 0.5f).coerceIn(0f, maxX.toFloat())
                val x0 = floor(fx).toInt()
                val x1 = min(x0 + 1, maxX)
                val wx = fx - x0
                val p00 = src.pixels[row0 + x0].toInt() and 0xFF
                val p10 = src.pixels[row0 + x1].toInt() and 0xFF
                val p01 = src.pixels[row1 + x0].toInt() and 0xFF
                val p11 = src.pixels[row1 + x1].toInt() and 0xFF
                val top = p00 + (p10 - p00) * wx
                val bot = p01 + (p11 - p01) * wx
                out[dstRow + x] = (top + (bot - top) * wy).roundToInt().coerceIn(0, 255).toByte()
            }
        }
        return GrayImage(dstW, dstH, out)
    }

    fun resizeArea(src: GrayImage, dstW: Int, dstH: Int): GrayImage {
        val out = ByteArray(dstW * dstH)
        val scaleX = src.width.toDouble() / dstW
        val scaleY = src.height.toDouble() / dstH
        for (y in 0 until dstH) {
            val sy0 = y * scaleY
            val sy1 = (y + 1) * scaleY
            val iy0 = floor(sy0).toInt().coerceIn(0, src.height - 1)
            val iy1 = ceil(sy1).toInt().coerceIn(iy0 + 1, src.height)
            val dstRow = y * dstW
            for (x in 0 until dstW) {
                val sx0 = x * scaleX
                val sx1 = (x + 1) * scaleX
                val ix0 = floor(sx0).toInt().coerceIn(0, src.width - 1)
                val ix1 = ceil(sx1).toInt().coerceIn(ix0 + 1, src.width)
                var sum = 0.0
                var weightSum = 0.0
                for (sy in iy0 until iy1) {
                    val wy = min(sy + 1.0, sy1) - max(sy.toDouble(), sy0)
                    val sRow = sy * src.width
                    for (sx in ix0 until ix1) {
                        val wx = min(sx + 1.0, sx1) - max(sx.toDouble(), sx0)
                        val w = wx * wy
                        sum += (src.pixels[sRow + sx].toInt() and 0xFF) * w
                        weightSum += w
                    }
                }
                val v = if (weightSum > 0.0) (sum / weightSum).roundToInt() else 0
                out[dstRow + x] = v.coerceIn(0, 255).toByte()
            }
        }
        return GrayImage(dstW, dstH, out)
    }

    fun resizeBilinearFloat(
        src: FloatArray,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int,
    ): FloatArray {
        if (srcW == dstW && srcH == dstH) return src
        val out = FloatArray(dstW * dstH)
        val scaleX = srcW.toFloat() / dstW
        val scaleY = srcH.toFloat() / dstH
        val maxX = srcW - 1
        val maxY = srcH - 1
        for (y in 0 until dstH) {
            val fy = ((y + 0.5f) * scaleY - 0.5f).coerceIn(0f, maxY.toFloat())
            val y0 = floor(fy).toInt()
            val y1 = min(y0 + 1, maxY)
            val wy = fy - y0
            val row0 = y0 * srcW
            val row1 = y1 * srcW
            val dstRow = y * dstW
            for (x in 0 until dstW) {
                val fx = ((x + 0.5f) * scaleX - 0.5f).coerceIn(0f, maxX.toFloat())
                val x0 = floor(fx).toInt()
                val x1 = min(x0 + 1, maxX)
                val wx = fx - x0
                val p00 = src[row0 + x0]
                val p10 = src[row0 + x1]
                val p01 = src[row1 + x0]
                val p11 = src[row1 + x1]
                val top = p00 + (p10 - p00) * wx
                val bot = p01 + (p11 - p01) * wx
                out[dstRow + x] = top + (bot - top) * wy
            }
        }
        return out
    }

    /** Rotate counter-clockwise by k * 90 degrees (matching np.rot90). */
    fun rotate90CCW(src: GrayImage, k: Int): GrayImage {
        val norm = ((k % 4) + 4) % 4
        if (norm == 0) return src
        val w = src.width
        val h = src.height
        return when (norm) {
            1 -> {
                val out = ByteArray(w * h)
                for (y in 0 until h) {
                    val sRow = y * w
                    for (x in 0 until w) {
                        val nx = y
                        val ny = w - 1 - x
                        out[ny * h + nx] = src.pixels[sRow + x]
                    }
                }
                GrayImage(h, w, out)
            }
            2 -> {
                val out = ByteArray(w * h)
                for (i in src.pixels.indices) {
                    out[w * h - 1 - i] = src.pixels[i]
                }
                GrayImage(w, h, out)
            }
            else -> { // 3 (270 CCW = 90 CW)
                val out = ByteArray(w * h)
                for (y in 0 until h) {
                    val sRow = y * w
                    for (x in 0 until w) {
                        val nx = h - 1 - y
                        val ny = x
                        out[ny * h + nx] = src.pixels[sRow + x]
                    }
                }
                GrayImage(h, w, out)
            }
        }
    }

    /**
     * Rotate counter-clockwise about image center by [degreesCCW] with bilinear
     * interpolation and BORDER_REPLICATE (matching cv2.warpAffine + getRotationMatrix2D).
     */
    fun rotateAngle(src: GrayImage, degreesCCW: Float): GrayImage {
        val w = src.width
        val h = src.height
        val rad = Math.toRadians(degreesCCW.toDouble())
        val cosA = cos(rad)
        val sinA = sin(rad)
        val cx = w / 2.0
        val cy = h / 2.0
        val out = ByteArray(w * h)
        val maxX = w - 1
        val maxY = h - 1
        for (y in 0 until h) {
            val dy = y - cy
            val dstRow = y * w
            for (x in 0 until w) {
                val dx = x - cx
                // Inverse mapping for CCW rotation in screen coords (y down):
                // cv2.getRotationMatrix2D((cx, cy), angle_ccw, 1.0) maps src -> dst by +angle_ccw in math coords (y up),
                // so dst -> src is: sx = cx + dx*cos - dy*sin, sy = cy + dx*sin + dy*cos
                val sx = (cx + dx * cosA - dy * sinA).toFloat().coerceIn(0f, maxX.toFloat())
                val sy = (cy + dx * sinA + dy * cosA).toFloat().coerceIn(0f, maxY.toFloat())
                val x0 = floor(sx).toInt()
                val y0 = floor(sy).toInt()
                val x1 = min(x0 + 1, maxX)
                val y1 = min(y0 + 1, maxY)
                val wx = sx - x0
                val wy = sy - y0
                val p00 = src.pixels[y0 * w + x0].toInt() and 0xFF
                val p10 = src.pixels[y0 * w + x1].toInt() and 0xFF
                val p01 = src.pixels[y1 * w + x0].toInt() and 0xFF
                val p11 = src.pixels[y1 * w + x1].toInt() and 0xFF
                val top = p00 + (p10 - p00) * wx
                val bot = p01 + (p11 - p01) * wx
                out[dstRow + x] = (top + (bot - top) * wy).roundToInt().coerceIn(0, 255).toByte()
            }
        }
        return GrayImage(w, h, out)
    }

    /**
     * Connected components on a binary [mask] (non-zero = foreground) with 4- or 8-connectivity.
     */
    fun connectedComponents(mask: ByteArray, w: Int, h: Int, connectivity8: Boolean = false): ConnectedComponents {
        val n = w * h
        val labels = IntArray(n)
        val queue = IntArray(n)
        val areasList = ArrayList<Int>()
        val leftsList = ArrayList<Int>()
        val topsList = ArrayList<Int>()
        val widthsList = ArrayList<Int>()
        val heightsList = ArrayList<Int>()
        // Index 0 = background placeholder
        areasList.add(0)
        leftsList.add(0)
        topsList.add(0)
        widthsList.add(0)
        heightsList.add(0)

        var currentLabel = 0
        for (start in 0 until n) {
            if (mask[start].toInt() == 0 || labels[start] != 0) continue
            currentLabel++
            labels[start] = currentLabel
            var head = 0
            var tail = 0
            queue[tail++] = start
            var minX = start % w
            var maxX = minX
            var minY = start / w
            var maxY = minY
            var area = 0
            while (head < tail) {
                val p = queue[head++]
                area++
                val px = p % w
                val py = p / w
                if (px < minX) minX = px
                if (px > maxX) maxX = px
                if (py < minY) minY = py
                if (py > maxY) maxY = py

                if (px > 0) {
                    val np = p - 1
                    if (mask[np].toInt() != 0 && labels[np] == 0) { labels[np] = currentLabel; queue[tail++] = np }
                }
                if (px + 1 < w) {
                    val np = p + 1
                    if (mask[np].toInt() != 0 && labels[np] == 0) { labels[np] = currentLabel; queue[tail++] = np }
                }
                if (py > 0) {
                    val np = p - w
                    if (mask[np].toInt() != 0 && labels[np] == 0) { labels[np] = currentLabel; queue[tail++] = np }
                }
                if (py + 1 < h) {
                    val np = p + w
                    if (mask[np].toInt() != 0 && labels[np] == 0) { labels[np] = currentLabel; queue[tail++] = np }
                }
                if (connectivity8) {
                    if (px > 0 && py > 0) {
                        val np = p - w - 1
                        if (mask[np].toInt() != 0 && labels[np] == 0) { labels[np] = currentLabel; queue[tail++] = np }
                    }
                    if (px + 1 < w && py > 0) {
                        val np = p - w + 1
                        if (mask[np].toInt() != 0 && labels[np] == 0) { labels[np] = currentLabel; queue[tail++] = np }
                    }
                    if (px > 0 && py + 1 < h) {
                        val np = p + w - 1
                        if (mask[np].toInt() != 0 && labels[np] == 0) { labels[np] = currentLabel; queue[tail++] = np }
                    }
                    if (px + 1 < w && py + 1 < h) {
                        val np = p + w + 1
                        if (mask[np].toInt() != 0 && labels[np] == 0) { labels[np] = currentLabel; queue[tail++] = np }
                    }
                }
            }
            areasList.add(area)
            leftsList.add(minX)
            topsList.add(minY)
            widthsList.add(maxX - minX + 1)
            heightsList.add(maxY - minY + 1)
        }
        return ConnectedComponents(
            count = currentLabel + 1,
            labels = labels,
            areas = areasList.toIntArray(),
            lefts = leftsList.toIntArray(),
            tops = topsList.toIntArray(),
            widths = widthsList.toIntArray(),
            heights = heightsList.toIntArray(),
        )
    }
}
