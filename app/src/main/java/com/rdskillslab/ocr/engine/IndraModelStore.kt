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

enum class ModelTier(
    val label: String,
    val description: String,
    val approxSizeMb: Float,
    val files: List<String>,
) {
    CORE(
        label = "Indra Core OCR",
        description = "Line detection, script routing, orientation, reading order & layout (v1.2.0)",
        approxSizeMb = 4.5f,
        files = listOf("det.onnx", "rec.onnx", "script.onnx", "orient.onnx", "rotcls.onnx", "order.onnx", "meta.json"),
    ),
    MULTILINGUAL(
        label = "Indra Multilingual",
        description = "CJK, RTL, and world scripts (95 languages incl. Myanmar, Thai, Indic)",
        approxSizeMb = 19.7f,
        files = listOf("rec_cjk.onnx", "rec_rtl.onnx", "rec_world.onnx"),
    ),
    HANDWRITING(
        label = "Handwriting (Latin)",
        description = "Handwriting classifier + recognizer for Latin-script handwritten pages",
        approxSizeMb = 5.0f,
        files = listOf("hw.onnx", "rec_hw.onnx"),
    ),
    TABLES(
        label = "Native Tables",
        description = "Indra v1.2.0 table structure: cell relations, separator maps, header refinement",
        approxSizeMb = 7.3f,
        files = listOf("tsr_rel.onnx", "tsr_split.onnx", "tsr_refine.onnx", "table_verify.json"),
    ),
    MATH(
        label = "Math & LaTeX",
        description = "Inline and display formula detection with LaTeX transcription",
        approxSizeMb = 32.0f,
        files = listOf(
            "mathcls.onnx", "math_enc.onnx", "math_dec_init.onnx", "math_dec_step.onnx",
            "math_dec_step_kv.onnx", "math_meta.json", "math_accept.json", "math_gate.json",
            "math_span.onnx", "math_span.json", "math_span_img.onnx", "math_span_img.json",
        ),
    ),
}

data class ModelDownloadState(
    val isDownloading: Boolean = false,
    val currentFile: String = "",
    val fileIndex: Int = 0,
    val totalFiles: Int = 0,
    val bytesRead: Long = 0L,
    val totalBytes: Long = 0L,
    val error: String? = null,
)

/**
 * Indra model store. All weights ship inside the APK (assets/models/indra) and are extracted
 * to filesDir on first launch — nothing is downloaded from the network.
 * Weights provenance: datalab-to/indra-ocr @ v1.2.0.
 */
class IndraModelStore(context: Context) {
    private val appContext = context.applicationContext
    val modelDir: File = File(appContext.filesDir, "indra-models")

    private val _downloadState = MutableStateFlow(ModelDownloadState())
    val downloadState: StateFlow<ModelDownloadState> = _downloadState.asStateFlow()

    fun isTierReady(tier: ModelTier): Boolean =
        tier.files.all { File(modelDir, it).let { f -> f.isFile && f.length() > 0L } }

    fun isCoreReady(): Boolean =
        listOf("det.onnx", "rec.onnx", "script.onnx", "meta.json").all { File(modelDir, it).let { f -> f.isFile && f.length() > 0L } }

    fun downloadedBytes(): Long =
        modelDir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }?.sumOf { it.length() } ?: 0L

    fun tierBytes(tier: ModelTier): Long =
        tier.files.sumOf { File(modelDir, it).takeIf { f -> f.isFile }?.length() ?: 0L }

    fun deleteTier(tier: ModelTier) {
        tier.files.forEach { File(modelDir, it).delete() }
    }

    fun clearAll() {
        modelDir.listFiles()?.forEach { it.delete() }
    }

    /** Extract every bundled tier (missing files only, unless forceSync). */
    suspend fun installAll(forceSync: Boolean = false) =
        downloadTiers(ModelTier.entries.toSet(), forceSync)

    /** Extract the given tiers from bundled assets. Kept name-compatible with the old downloader. */
    suspend fun downloadTiers(tiers: Set<ModelTier>, forceSync: Boolean = false) = withContext(Dispatchers.IO) {
        val needed = tiers.flatMap { it.files }.distinct().filter {
            if (forceSync) true
            else {
                val f = File(modelDir, it)
                !f.isFile || f.length() == 0L
            }
        }
        if (needed.isEmpty()) {
            _downloadState.value = ModelDownloadState()
            return@withContext
        }
        modelDir.mkdirs()
        try {
            needed.forEachIndexed { idx, fileName ->
                coroutineContext.ensureActive()
                extractAsset(fileName, idx + 1, needed.size)
            }
            File(modelDir, ".model_version").writeText(MODEL_VERSION)
            _downloadState.value = ModelDownloadState()
        } catch (e: CancellationException) {
            _downloadState.value = ModelDownloadState()
            throw e
        } catch (e: Exception) {
            _downloadState.value = _downloadState.value.copy(
                isDownloading = false,
                error = e.message ?: "Model install failed",
            )
            throw e
        }
    }

    private suspend fun extractAsset(fileName: String, fileIndex: Int, totalFiles: Int) {
        val assetPath = "models/indra/$fileName"
        val total = runCatching { appContext.assets.openFd(assetPath).use { it.length } }.getOrDefault(-1L)
        val tmp = File(modelDir, ".$fileName.tmp")
        _downloadState.value = ModelDownloadState(true, fileName, fileIndex, totalFiles, 0L, total)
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
                        _downloadState.value = ModelDownloadState(true, fileName, fileIndex, totalFiles, readTotal, total)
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
        const val MODEL_VERSION = "v1.2.0"
    }
}
