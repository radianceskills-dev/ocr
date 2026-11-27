package com.rdskillslab.ocr.engine

/**
 * Compact 8-bit grayscale image (row-major, unsigned 0..255 in [pixels]).
 */
class GrayImage(
    val width: Int,
    val height: Int,
    val pixels: ByteArray,
) {
    init {
        require(width > 0 && height > 0) { "Invalid image dimensions: ${width}x${height}" }
        require(pixels.size == width * height) {
            "Pixel buffer size ${pixels.size} != ${width * height}"
        }
    }

    inline fun at(x: Int, y: Int): Int = pixels[y * width + x].toInt() and 0xFF

    fun mean(): Double {
        var sum = 0L
        for (b in pixels) sum += (b.toInt() and 0xFF)
        return sum.toDouble() / pixels.size
    }
}
