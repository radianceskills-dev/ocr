package com.rdskillslab.ocr.engine

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Row-major 8-bit image (ch = 1 grayscale or ch = 3 RGB) used by OCRia-nano-1.
 */
class RgbImage(
    val w: Int,
    val h: Int,
    val ch: Int,
    val data: ByteArray,
) {
    fun toGray(): RgbImage {
        if (ch == 1) return this
        val out = ByteArray(w * h)
        var si = 0
        for (i in 0 until w * h) {
            val r = data[si].toInt() and 0xFF
            val g = data[si + 1].toInt() and 0xFF
            val b = data[si + 2].toInt() and 0xFF
            si += 3
            val y = ((r * 299 + g * 587 + b * 114 + 500) / 1000).coerceIn(0, 255)
            out[i] = y.toByte()
        }
        return RgbImage(w, h, 1, out)
    }

    fun toRgb(): RgbImage {
        if (ch == 3) return this
        val out = ByteArray(w * h * 3)
        var di = 0
        for (i in 0 until w * h) {
            val v = data[i]
            out[di] = v
            out[di + 1] = v
            out[di + 2] = v
            di += 3
        }
        return RgbImage(w, h, 3, out)
    }

    /**
     * Counter-clockwise 90-degree rotation `k` times (matching NumPy / LiteParse `rot90`).
     * k=1 -> 90 CCW (newW=h, newH=w), k=2 -> 180, k=3 -> 90 CW.
     */
    fun rot90(k: Int): RgbImage {
        val r = ((k % 4) + 4) % 4
        if (r == 0) return this
        return when (r) {
            1 -> {
                val nw = h
                val nh = w
                val out = ByteArray(nw * nh * ch)
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        val nx = y
                        val ny = w - 1 - x
                        val src = (y * w + x) * ch
                        val dst = (ny * nw + nx) * ch
                        for (c in 0 until ch) out[dst + c] = data[src + c]
                    }
                }
                RgbImage(nw, nh, ch, out)
            }
            2 -> {
                val out = ByteArray(w * h * ch)
                for (y in 0 until h) {
                    val ny = h - 1 - y
                    for (x in 0 until w) {
                        val nx = w - 1 - x
                        val src = (y * w + x) * ch
                        val dst = (ny * w + nx) * ch
                        for (c in 0 until ch) out[dst + c] = data[src + c]
                    }
                }
                RgbImage(w, h, ch, out)
            }
            else -> {
                val nw = h
                val nh = w
                val out = ByteArray(nw * nh * ch)
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        val nx = h - 1 - y
                        val ny = x
                        val src = (y * w + x) * ch
                        val dst = (ny * nw + nx) * ch
                        for (c in 0 until ch) out[dst + c] = data[src + c]
                    }
                }
                RgbImage(nw, nh, ch, out)
            }
        }
    }

    fun meanGray(): RgbImage {
        if (ch == 1) return this
        val out = ByteArray(w * h)
        var si = 0
        for (i in 0 until w * h) {
            val r = data[si].toInt() and 0xFF
            val g = data[si + 1].toInt() and 0xFF
            val b = data[si + 2].toInt() and 0xFF
            si += 3
            out[i] = ((r + g + b) / 3).toByte()
        }
        return RgbImage(w, h, 1, out)
    }

    fun toGrayImage(): GrayImage {
        val g = toGray()
        return GrayImage(g.w, g.h, g.data)
    }

    companion object {
        fun fromBitmap(bitmap: Bitmap): RgbImage {
            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val data = ByteArray(w * h * 3)
            var di = 0
            for (i in pixels.indices) {
                val p = pixels[i]
                data[di] = ((p ushr 16) and 0xFF).toByte()
                data[di + 1] = ((p ushr 8) and 0xFF).toByte()
                data[di + 2] = (p and 0xFF).toByte()
                di += 3
            }
            return RgbImage(w, h, 3, data)
        }

        fun fromGrayImage(gray: GrayImage): RgbImage =
            RgbImage(gray.width, gray.height, 1, gray.pixels)
    }
}

data class ConnectedComp(
    val pixels: IntArray, // packed (y shl 16) or x — supports up to 65535x65535
    val x0: Int,
    val y0: Int,
    val x1: Int,
    val y1: Int,
)

data class RotatedRect(
    val cx: Float,
    val cy: Float,
    var w: Float,
    var h: Float,
    val angleDeg: Float,
)

/**
 * Pure-JVM image geometry & resampling helpers matching OpenCV / LiteParse `ocria/img.rs`.
 */
object OcriaImageOps {

    fun resizeArea(img: RgbImage, nw: Int, nh: Int): RgbImage {
        if (nw == img.w && nh == img.h) return img
        if (nw > img.w && nh > img.h) return resizeLinear(img, nw, nh)
        val ch = img.ch
        val out = ByteArray(nw * nh * ch)
        val sx = img.w.toDouble() / nw.toDouble()
        val sy = img.h.toDouble() / nh.toDouble()

        val xStarts = IntArray(nw)
        val xEnds = IntArray(nw)
        val xLeftW = DoubleArray(nw)
        val xRightW = DoubleArray(nw)
        for (dx in 0 until nw) {
            val fx0 = dx * sx
            val fx1 = (dx + 1) * sx
            val ix0 = floor(fx0).toInt().coerceIn(0, img.w - 1)
            val ix1 = ceil(fx1).toInt().coerceIn(ix0 + 1, img.w)
            xStarts[dx] = ix0
            xEnds[dx] = ix1
            xLeftW[dx] = if (ix1 - ix0 == 1) fx1 - fx0 else (ix0 + 1) - fx0
            xRightW[dx] = fx1 - (ix1 - 1)
        }

        val acc = DoubleArray(ch)
        for (dy in 0 until nh) {
            val fy0 = dy * sy
            val fy1 = (dy + 1) * sy
            val iy0 = floor(fy0).toInt().coerceIn(0, img.h - 1)
            val iy1 = ceil(fy1).toInt().coerceIn(iy0 + 1, img.h)
            val invArea = 1.0 / (sx * sy)
            for (dx in 0 until nw) {
                for (c in 0 until ch) acc[c] = 0.0
                val ix0 = xStarts[dx]
                val ix1 = xEnds[dx]
                for (iy in iy0 until iy1) {
                    val wy = when {
                        iy1 - iy0 == 1 -> fy1 - fy0
                        iy == iy0 -> (iy0 + 1) - fy0
                        iy == iy1 - 1 -> fy1 - (iy1 - 1)
                        else -> 1.0
                    }
                    val rowBase = iy * img.w
                    for (ix in ix0 until ix1) {
                        val wx = when {
                            ix1 - ix0 == 1 -> xLeftW[dx]
                            ix == ix0 -> xLeftW[dx]
                            ix == ix1 - 1 -> xRightW[dx]
                            else -> 1.0
                        }
                        val wgt = wx * wy
                        val si = (rowBase + ix) * ch
                        for (c in 0 until ch) {
                            acc[c] += (img.data[si + c].toInt() and 0xFF) * wgt
                        }
                    }
                }
                val di = (dy * nw + dx) * ch
                for (c in 0 until ch) {
                    out[di + c] = (acc[c] * invArea).roundToInt().coerceIn(0, 255).toByte()
                }
            }
        }
        return RgbImage(nw, nh, ch, out)
    }

    fun resizeLinear(img: RgbImage, nw: Int, nh: Int): RgbImage {
        if (nw == img.w && nh == img.h) return img
        val ch = img.ch
        val out = ByteArray(nw * nh * ch)
        val sx = img.w.toDouble() / nw.toDouble()
        val sy = img.h.toDouble() / nh.toDouble()
        for (dy in 0 until nh) {
            val fy = ((dy + 0.5) * sy - 0.5).coerceIn(0.0, (img.h - 1).toDouble())
            val y0 = floor(fy).toInt()
            val y1 = min(y0 + 1, img.h - 1)
            val wy = fy - y0
            val wy0 = 1.0 - wy
            for (dx in 0 until nw) {
                val fx = ((dx + 0.5) * sx - 0.5).coerceIn(0.0, (img.w - 1).toDouble())
                val x0 = floor(fx).toInt()
                val x1 = min(x0 + 1, img.w - 1)
                val wx = fx - x0
                val wx0 = 1.0 - wx
                val i00 = (y0 * img.w + x0) * ch
                val i01 = (y0 * img.w + x1) * ch
                val i10 = (y1 * img.w + x0) * ch
                val i11 = (y1 * img.w + x1) * ch
                val di = (dy * nw + dx) * ch
                for (c in 0 until ch) {
                    val v = wy0 * (wx0 * (img.data[i00 + c].toInt() and 0xFF) + wx * (img.data[i01 + c].toInt() and 0xFF)) +
                        wy * (wx0 * (img.data[i10 + c].toInt() and 0xFF) + wx * (img.data[i11 + c].toInt() and 0xFF))
                    out[di + c] = v.roundToInt().coerceIn(0, 255).toByte()
                }
            }
        }
        return RgbImage(nw, nh, ch, out)
    }

    /** 4-connected components on a boolean mask. */
    fun components4(mask: BooleanArray, w: Int, h: Int): List<ConnectedComp> {
        val visited = BooleanArray(w * h)
        val queue = IntArray(w * h)
        val comps = ArrayList<ConnectedComp>()
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                val start = rowOff + x
                if (!mask[start] || visited[start]) continue
                visited[start] = true
                var head = 0
                var tail = 0
                queue[tail++] = start
                var x0 = x
                var x1 = x
                var y0 = y
                var y1 = y
                while (head < tail) {
                    val idx = queue[head++]
                    val cy = idx / w
                    val cx = idx - cy * w
                    if (cx < x0) x0 = cx
                    if (cx > x1) x1 = cx
                    if (cy < y0) y0 = cy
                    if (cy > y1) y1 = cy
                    if (cx > 0) {
                        val n = idx - 1
                        if (mask[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cx + 1 < w) {
                        val n = idx + 1
                        if (mask[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cy > 0) {
                        val n = idx - w
                        if (mask[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cy + 1 < h) {
                        val n = idx + w
                        if (mask[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                }
                val packed = IntArray(tail)
                for (i in 0 until tail) {
                    val idx = queue[i]
                    val cy = idx / w
                    val cx = idx - cy * w
                    packed[i] = (cy shl 16) or (cx and 0xFFFF)
                }
                comps.add(ConnectedComp(packed, x0, y0, x1, y1))
            }
        }
        return comps
    }

    /** Otsu threshold over an 8-bit grayscale rectangle. */
    fun otsuRect(gray: RgbImage, xa: Int, ya: Int, xb: Int, yb: Int): Int {
        val hist = IntArray(256)
        var total = 0
        for (y in ya until yb) {
            val rowOff = y * gray.w
            for (x in xa until xb) {
                hist[gray.data[rowOff + x].toInt() and 0xFF]++
                total++
            }
        }
        if (total == 0) return 128
        var sumAll = 0.0
        for (i in 0 until 256) sumAll += i.toDouble() * hist[i]
        var sumB = 0.0
        var wB = 0
        var maxVar = -1.0
        var thresh = 0
        for (t in 0 until 256) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t.toDouble() * hist[t]
            val mB = sumB / wB
            val mF = (sumAll - sumB) / wF
            val diff = mB - mF
            val between = wB.toDouble() * wF.toDouble() * diff * diff
            if (between > maxVar) {
                maxVar = between
                thresh = t
            }
        }
        return thresh
    }

    /** Convex hull (Andrew's monotone chain) + minimum-area enclosing rectangle. */
    fun minAreaRect(pts: List<Pair<Float, Float>>): RotatedRect {
        if (pts.isEmpty()) return RotatedRect(0f, 0f, 0f, 0f, 0f)
        val sorted = pts.sortedWith(compareBy<Pair<Float, Float>> { it.first }.thenBy { it.second })
        val hull = ArrayList<Pair<Float, Float>>(sorted.size)
        fun cross(o: Pair<Float, Float>, a: Pair<Float, Float>, b: Pair<Float, Float>): Double =
            (a.first - o.first).toDouble() * (b.second - o.second).toDouble() -
                (a.second - o.second).toDouble() * (b.first - o.first).toDouble()

        for (p in sorted) {
            while (hull.size >= 2 && cross(hull[hull.size - 2], hull[hull.size - 1], p) <= 0.0) {
                hull.removeAt(hull.size - 1)
            }
            hull.add(p)
        }
        val lowerSize = hull.size
        for (i in sorted.size - 2 downTo 0) {
            val p = sorted[i]
            while (hull.size > lowerSize && cross(hull[hull.size - 2], hull[hull.size - 1], p) <= 0.0) {
                hull.removeAt(hull.size - 1)
            }
            hull.add(p)
        }
        if (hull.size > 1) hull.removeAt(hull.size - 1)
        if (hull.size == 1) return RotatedRect(hull[0].first, hull[0].second, 0f, 0f, 0f)

        var bestArea = Double.POSITIVE_INFINITY
        var best = RotatedRect(0f, 0f, 0f, 0f, 0f)
        val m = hull.size
        for (i in 0 until m) {
            val p0 = hull[i]
            val p1 = hull[(i + 1) % m]
            val dx = (p1.first - p0.first).toDouble()
            val dy = (p1.second - p0.second).toDouble()
            val len = kotlin.math.hypot(dx, dy)
            if (len < 1e-9) continue
            val ux = dx / len
            val uy = dy / len
            val vx = -uy
            val vy = ux
            var minU = Double.POSITIVE_INFINITY
            var maxU = Double.NEGATIVE_INFINITY
            var minV = Double.POSITIVE_INFINITY
            var maxV = Double.NEGATIVE_INFINITY
            for (q in hull) {
                val u = q.first * ux + q.second * uy
                val v = q.first * vx + q.second * vy
                if (u < minU) minU = u
                if (u > maxU) maxU = u
                if (v < minV) minV = v
                if (v > maxV) maxV = v
            }
            val rw = maxU - minU
            val rh = maxV - minV
            val area = rw * rh
            if (area < bestArea) {
                bestArea = area
                val cu = 0.5 * (minU + maxU)
                val cv = 0.5 * (minV + maxV)
                val cx = (cu * ux + cv * vx).toFloat()
                val cy = (cu * uy + cv * vy).toFloat()
                val angleDeg = Math.toDegrees(kotlin.math.atan2(uy, ux)).toFloat()
                best = RotatedRect(cx, cy, rw.toFloat(), rh.toFloat(), angleDeg)
            }
        }
        return best
    }

    fun boxPoints(r: RotatedRect): Array<FloatArray> {
        val rad = Math.toRadians(r.angleDeg.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val hw = r.w * 0.5f
        val hh = r.h * 0.5f
        val ux = c * hw
        val uy = s * hw
        val vx = -s * hh
        val vy = c * hh
        return arrayOf(
            floatArrayOf(r.cx - ux - vx, r.cy - uy - vy),
            floatArrayOf(r.cx + ux - vx, r.cy + uy - vy),
            floatArrayOf(r.cx + ux + vx, r.cy + uy + vy),
            floatArrayOf(r.cx - ux + vx, r.cy - uy + vy),
        )
    }

    /** Computes 3x3 homography mapping src[0..3] -> dst[0..3]. */
    fun perspectiveTransform(src: Array<FloatArray>, dst: Array<FloatArray>): DoubleArray {
        val a = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val sx = src[i][0].toDouble()
            val sy = src[i][1].toDouble()
            val dx = dst[i][0].toDouble()
            val dy = dst[i][1].toDouble()
            val r0 = i * 2
            a[r0][0] = sx; a[r0][1] = sy; a[r0][2] = 1.0
            a[r0][6] = -dx * sx; a[r0][7] = -dx * sy; a[r0][8] = dx
            val r1 = r0 + 1
            a[r1][3] = sx; a[r1][4] = sy; a[r1][5] = 1.0
            a[r1][6] = -dy * sx; a[r1][7] = -dy * sy; a[r1][8] = dy
        }
        // Gaussian elimination with partial pivoting
        for (col in 0 until 8) {
            var pivot = col
            var maxVal = abs(a[col][col])
            for (row in col + 1 until 8) {
                val v = abs(a[row][col])
                if (v > maxVal) {
                    maxVal = v
                    pivot = row
                }
            }
            if (pivot != col) {
                val tmp = a[col]; a[col] = a[pivot]; a[pivot] = tmp
            }
            val diag = a[col][col]
            if (abs(diag) < 1e-12) continue
            for (j in col until 9) a[col][j] /= diag
            for (row in 0 until 8) {
                if (row == col) continue
                val f = a[row][col]
                if (f != 0.0) {
                    for (j in col until 9) a[row][j] -= f * a[col][j]
                }
            }
        }
        return doubleArrayOf(
            a[0][8], a[1][8], a[2][8],
            a[3][8], a[4][8], a[5][8],
            a[6][8], a[7][8], 1.0,
        )
    }

    private fun invert3x3(m: DoubleArray): DoubleArray {
        val a = m[0]; val b = m[1]; val c = m[2]
        val d = m[3]; val e = m[4]; val f = m[5]
        val g = m[6]; val h = m[7]; val k = m[8]
        val c00 = e * k - f * h
        val c01 = -(d * k - f * g)
        val c02 = d * h - e * g
        val c10 = -(b * k - c * h)
        val c11 = a * k - c * g
        val c12 = -(a * h - b * g)
        val c20 = b * f - c * e
        val c21 = -(a * f - c * d)
        val c22 = a * e - b * d
        val det = a * c00 + b * c01 + c * c02
        val inv = if (abs(det) < 1e-12) 1.0 else 1.0 / det
        return doubleArrayOf(
            c00 * inv, c10 * inv, c20 * inv,
            c01 * inv, c11 * inv, c21 * inv,
            c02 * inv, c12 * inv, c22 * inv,
        )
    }

    private fun cubicWeights(t: Double, out: DoubleArray) {
        val a = -0.75
        val t1 = 1.0 + t
        val t2 = t
        val t3 = 1.0 - t
        val t4 = 2.0 - t
        out[0] = ((a * t1 - 5.0 * a) * t1 + 8.0 * a) * t1 - 4.0 * a
        out[1] = ((a + 2.0) * t2 - (a + 3.0)) * t2 * t2 + 1.0
        out[2] = ((a + 2.0) * t3 - (a + 3.0)) * t3 * t3 + 1.0
        out[3] = ((a * t4 - 5.0 * a) * t4 + 8.0 * a) * t4 - 4.0 * a
    }

    /** Perspective warp with OpenCV Catmull-Rom bicubic interpolation & border replication. */
    fun warpPerspectiveCubic(
        img: RgbImage,
        mSrcToDst: DoubleArray,
        outW: Int,
        outH: Int,
    ): RgbImage {
        val inv = invert3x3(mSrcToDst)
        val ch = img.ch
        val out = ByteArray(outW * outH * ch)
        val wx = DoubleArray(4)
        val wy = DoubleArray(4)
        val maxX = img.w - 1
        val maxY = img.h - 1
        for (dy in 0 until outH) {
            val y = dy.toDouble()
            for (dx in 0 until outW) {
                val x = dx.toDouble()
                val denom = inv[6] * x + inv[7] * y + inv[8]
                val sx = (inv[0] * x + inv[1] * y + inv[2]) / denom
                val sy = (inv[3] * x + inv[4] * y + inv[5]) / denom
                val ix = floor(sx).toInt()
                val iy = floor(sy).toInt()
                cubicWeights(sx - ix, wx)
                cubicWeights(sy - iy, wy)
                val di = (dy * outW + dx) * ch
                for (c in 0 until ch) {
                    var sum = 0.0
                    for (ky in 0 until 4) {
                        val py = (iy - 1 + ky).coerceIn(0, maxY)
                        val rowBase = py * img.w
                        var rowSum = 0.0
                        for (kx in 0 until 4) {
                            val px = (ix - 1 + kx).coerceIn(0, maxX)
                            rowSum += wx[kx] * (img.data[(rowBase + px) * ch + c].toInt() and 0xFF)
                        }
                        sum += wy[ky] * rowSum
                    }
                    out[di + c] = sum.roundToInt().coerceIn(0, 255).toByte()
                }
            }
        }
        return RgbImage(outW, outH, ch, out)
    }
}
