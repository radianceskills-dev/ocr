package com.rdskillslab.ocr.engine

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri

/**
 * Common OCR engine contract for IndraOcrEngine (Datalab Indra v1.2.0, 100% offline).
 */
interface PageOcrEngine : AutoCloseable {
    suspend fun recognizeBitmap(
        bitmap: Bitmap,
        pageNumber: Int = 1,
        turn: Boolean = true,
        onStage: ((String) -> Unit)? = null,
    ): OcrPageResult

    suspend fun recognizePdfPages(
        context: Context,
        uri: Uri,
        pagesZeroBased: List<Int>,
        dpi: Float = 200f,
        turn: Boolean = true,
        onProgress: ((done: Int, total: Int, stage: String) -> Unit)? = null,
    ): List<OcrPageResult>
}
