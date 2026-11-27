package com.rdskillslab.ocr.engine

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.coroutineContext

enum class OcriaTier(
    val label: String,
    val description: String,
    val approxSizeMb: Float,
    val files: List<String>,
) {
    OCRIA_CORE(
        label = "OCRia Core OCR",
        description = "OCRia-nano-1 detection, script router, and Latin/CJK/RTL/World recognizers",
        approxSizeMb = 13.4f,
        files = listOf(
            "det.onnx", "det.meta.json", "router.onnx",
            "rec_latin.onnx", "rec_latin.charset.json",
            "rec_cjk.onnx", "rec_cjk.charset.json",
            "rec_rtl.onnx", "rec_rtl.charset.json", "rec_rtl.meta.json",
            "rec_world.onnx", "rec_world.charset.json",
        ),
    ),
    OCRIA_LAYOUT(
        label = "OCRia Layout & Tables",
        description = "TableNet layout analysis: tables, headings, lists, and block classes",
        approxSizeMb = 17.2f,
        files = listOf("tablenet.onnx"),
    ),
}

/**
 * OCRia-nano-1 model store. All weights ship inside the APK (assets/models/ocria) and are
 * extracted to filesDir on first launch — nothing is downloaded from the network.
 * Weights provenance: llamaindex/OCRia-nano-1 @ 53d45fe6803a568deedb081550c2fdb97cc99f97.
 */
class OcriaModelStore(context: Context) {
    private val appContext = context.applicationContext
    val modelDir: File = File(appContext.filesDir, "ocria-models")

    private val _state = MutableStateFlow(ModelDownloadState())
    val state: StateFlow<ModelDownloadState> = _state.asStateFlow()

    fun isTierReady(tier: OcriaTier): Boolean =
        tier.files.all { File(modelDir, it).let { f -> f.isFile && f.length() > 0L } }

    fun isCoreReady(): Boolean = isTierReady(OcriaTier.OCRIA_CORE)
    fun isLayoutReady(): Boolean = isTierReady(OcriaTier.OCRIA_LAYOUT)

    fun downloadedBytes(): Long =
        modelDir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }?.sumOf { it.length() } ?: 0L

    fun tierBytes(tier: OcriaTier): Long =
        tier.files.sumOf { File(modelDir, it).takeIf { f -> f.isFile }?.length() ?: 0L }

    fun deleteTier(tier: OcriaTier) {
        tier.files.forEach { File(modelDir, it).delete() }
    }

    fun clearAll() {
        modelDir.listFiles()?.forEach { it.delete() }
    }

    /** Extract every bundled tier (missing files only, unless forceSync). */
    suspend fun installAll(forceSync: Boolean = false): Result<Unit> =
        downloadTiers(OcriaTier.entries.toSet(), forceSync)

    /** Extract the given tiers from bundled assets. Kept name-compatible with the old downloader. */
    suspend fun downloadTiers(tiers: Set<OcriaTier>, forceSync: Boolean = false): Result<Unit> = withContext(Dispatchers.IO) {
        val needed = tiers.flatMap { it.files }.distinct().filter {
            if (forceSync) true
            else {
                val f = File(modelDir, it)
                !f.isFile || f.length() == 0L
            }
        }
        if (needed.isEmpty()) {
            _state.value = ModelDownloadState()
            return@withContext Result.success(Unit)
        }
        modelDir.mkdirs()
        try {
            needed.forEachIndexed { idx, fileName ->
                coroutineContext.ensureActive()
                extractAsset(fileName, idx + 1, needed.size)
            }
            File(modelDir, ".model_version").writeText(BUNDLED_VERSION)
            _state.value = ModelDownloadState()
            Result.success(Unit)
        } catch (e: CancellationException) {
            _state.value = ModelDownloadState()
            throw e
        } catch (e: Exception) {
            _state.value = _state.value.copy(isDownloading = false, error = e.message ?: "Model install failed")
            Result.failure(e)
        }
    }

    private suspend fun extractAsset(fileName: String, fileIndex: Int, totalFiles: Int) {
        val assetPath = "models/ocria/$fileName"
        val total = runCatching { appContext.assets.openFd(assetPath).use { it.length } }.getOrDefault(-1L)
        val tmp = File(modelDir, ".$fileName.tmp")
        _state.value = ModelDownloadState(true, fileName, fileIndex, totalFiles, 0L, total)
        try {
            var readTotal = 0L
            appContext.assets.open(assetPath).use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        readTotal += n
                        _state.value = ModelDownloadState(true, fileName, fileIndex, totalFiles, readTotal, total)
                    }
                    output.fd.sync()
                }
            }
            val dst = File(modelDir, fileName)
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) throw IllegalStateException("Failed to finalize $fileName")
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    companion object {
        const val BUNDLED_VERSION = "ocria-53d45fe6"
    }
}
