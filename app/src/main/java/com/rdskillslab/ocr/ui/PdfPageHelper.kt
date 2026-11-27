package com.rdskillslab.ocr.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

object PdfPageHelper {

    fun queryFileName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val name = cursor.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "document"
    }

    fun isPdfUri(context: Context, uri: Uri, fileName: String): Boolean {
        val mime = context.contentResolver.getType(uri)?.lowercase()
        if (mime == "application/pdf") return true
        return fileName.lowercase().endsWith(".pdf")
    }

    fun createCameraCaptureUri(context: Context): Uri {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val file = File(dir, "scan_${System.currentTimeMillis()}.jpg")
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    suspend fun getPageCount(context: Context, uri: Uri): Int = withContext(Dispatchers.IO) {
        val fd = context.contentResolver.openFileDescriptor(uri, "r") ?: return@withContext 0
        fd.use {
            PdfRenderer(it).use { renderer -> renderer.pageCount }
        }
    }

    suspend fun renderThumbnail(
        context: Context,
        uri: Uri,
        pageIndexZeroBased: Int,
        maxDim: Int = 260,
    ): Bitmap? = withContext(Dispatchers.IO) {
        val fd = context.contentResolver.openFileDescriptor(uri, "r") ?: return@withContext null
        fd.use {
            PdfRenderer(it).use { renderer ->
                if (pageIndexZeroBased !in 0 until renderer.pageCount) return@withContext null
                renderer.openPage(pageIndexZeroBased).use { page ->
                    val scale = maxDim.toFloat() / max(page.width, page.height).coerceAtLeast(1)
                    val w = max(1, (page.width * scale).roundToInt())
                    val h = max(1, (page.height * scale).roundToInt())
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }
        }
    }

    /**
     * Parses 1-based page range string such as "1-3, 5, 7-9" into sorted distinct 0-based indices.
     */
    fun parsePageRange(input: String, totalPages: Int): List<Int> {
        if (totalPages <= 0) return emptyList()
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return emptyList()
        val out = sortedSetOf<Int>()
        for (part in trimmed.split(",")) {
            val token = part.trim()
            if (token.isEmpty()) continue
            val dashIdx = token.indexOf('-')
            if (dashIdx >= 0) {
                val aStr = token.substring(0, dashIdx).trim()
                val bStr = token.substring(dashIdx + 1).trim()
                val a = aStr.toIntOrNull() ?: continue
                val b = bStr.toIntOrNull() ?: continue
                val lo = minOf(a, b).coerceIn(1, totalPages)
                val hi = maxOf(a, b).coerceIn(1, totalPages)
                for (p in lo..hi) out.add(p - 1)
            } else {
                val p = token.toIntOrNull() ?: continue
                if (p in 1..totalPages) out.add(p - 1)
            }
        }
        return out.toList()
    }

    fun formatPageSelection(pagesZeroBased: List<Int>): String {
        if (pagesZeroBased.isEmpty()) return ""
        val sorted = pagesZeroBased.distinct().sorted()
        val ranges = ArrayList<String>()
        var start = sorted[0] + 1
        var prev = start
        for (i in 1 until sorted.size) {
            val cur = sorted[i] + 1
            if (cur == prev + 1) {
                prev = cur
            } else {
                ranges.add(if (start == prev) "$start" else "$start-$prev")
                start = cur
                prev = cur
            }
        }
        ranges.add(if (start == prev) "$start" else "$start-$prev")
        return ranges.joinToString(", ")
    }
}
