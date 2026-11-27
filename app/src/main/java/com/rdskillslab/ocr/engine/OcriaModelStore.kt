package com.rdskillslab.ocr.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

enum class OcriaTier(
    val label: String,
    val description: String,
    val approxSizeMb: Float,
    val files: List<String>,
) {
    OCRIA_CORE(
        label = "OCRia Core",
        description = "Text detection, script router & 4 recognizers (Latin, CJK, RTL, World)",
        approxSizeMb = 13.4f,
        files = listOf(
            "det.onnx",
            "det.meta.json",
            "router.onnx",
            "rec_latin.onnx",
            "rec_latin.charset.json",
            "rec_cjk.onnx",
            "rec_cjk.charset.json",
            "rec_rtl.onnx",
            "rec_rtl.charset.json",
            "rec_rtl.meta.json",
            "rec_world.onnx",
            "rec_world.charset.json",
        ),
    ),
    OCRIA_LAYOUT(
        label = "OCRia Layout & Tables",
        description = "TableNet transformer for tables (colspan/rowspan), headings, formulas & headers/footers",
        approxSizeMb = 17.2f,
        files = listOf(
            "tablenet.onnx",
        ),
    ),
}

/**
 * Manages on-device downloads of LlamaIndex OCRia-nano-1 ONNX weights from HuggingFace.
 * Pinned to verified commit 53d45fe6803a568deedb081550c2fdb97cc99f97 so upstream changes
 * cannot silently alter tensor signatures.
 */
class OcriaModelStore(context: Context) {

    companion object {
        const val MODEL_COMMIT = "53d45fe6803a568deedb081550c2fdb97cc99f97"
        const val HF_BASE =
            "https://huggingface.co/llamaindex/OCRia-nano-1/resolve/$MODEL_COMMIT/"
        private const val VERSION_MARKER = ".model_version"
    }

    val modelDir: File = File(context.filesDir, "ocria-models").apply { mkdirs() }

    private val _state = MutableStateFlow(ModelDownloadState())
    val state: StateFlow<ModelDownloadState> = _state.asStateFlow()

    fun fileFor(name: String): File = File(modelDir, name)

    fun isTierReady(tier: OcriaTier): Boolean =
        tier.files.all { f ->
            val file = fileFor(f)
            file.exists() && file.length() > 16L
        }

    fun isCoreReady(): Boolean = isTierReady(OcriaTier.OCRIA_CORE)

    fun isLayoutReady(): Boolean = isTierReady(OcriaTier.OCRIA_LAYOUT)

    fun downloadedBytes(): Long =
        modelDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".tmp") && it.name != VERSION_MARKER }
            ?.sumOf { it.length() } ?: 0L

    fun tierBytes(tier: OcriaTier): Long =
        tier.files.sumOf { name ->
            val f = fileFor(name)
            if (f.exists()) f.length() else 0L
        }

    fun deleteTier(tier: OcriaTier) {
        tier.files.forEach { fileFor(it).delete() }
    }

    fun clearAll() {
        modelDir.listFiles()?.forEach { it.delete() }
    }

    suspend fun downloadTiers(
        tiers: Set<OcriaTier>,
        forceSync: Boolean = false,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val allFiles = tiers.flatMap { it.files }.distinct()
            val pending = if (forceSync) {
                allFiles
            } else {
                allFiles.filter { name ->
                    val f = fileFor(name)
                    !f.exists() || f.length() <= 16L
                }
            }
            if (pending.isEmpty()) {
                writeVersionMarker()
                _state.value = ModelDownloadState()
                return@withContext Result.success(Unit)
            }
            _state.value = ModelDownloadState(
                isDownloading = true,
                totalFiles = pending.size,
                fileIndex = 0,
            )
            for ((idx, name) in pending.withIndex()) {
                ensureActive()
                downloadOne(name, idx + 1, pending.size)
            }
            writeVersionMarker()
            _state.value = ModelDownloadState()
            Result.success(Unit)
        } catch (e: kotlinx.coroutines.CancellationException) {
            _state.value = ModelDownloadState()
            throw e
        } catch (e: Exception) {
            _state.value = ModelDownloadState(error = e.message ?: e.toString())
            Result.failure(e)
        }
    }

    private fun writeVersionMarker() {
        try {
            File(modelDir, VERSION_MARKER).writeText(MODEL_COMMIT)
        } catch (_: Exception) {
        }
    }

    private suspend fun downloadOne(name: String, fileIndex: Int, totalFiles: Int) =
        withContext(Dispatchers.IO) {
            val dest = fileFor(name)
            val tmp = File(modelDir, "$name.tmp")
            val url = URL(HF_BASE + name)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 20_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "RDSkillsLab-OCR/1.0")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code downloading $name")
                }
                val total = conn.contentLengthLong
                _state.value = ModelDownloadState(
                    isDownloading = true,
                    currentFile = name,
                    fileIndex = fileIndex,
                    totalFiles = totalFiles,
                    bytesRead = 0L,
                    totalBytes = total,
                )
                conn.inputStream.use { input ->
                    FileOutputStream(tmp).use { output ->
                        val buf = ByteArray(64 * 1024)
                        var readTotal = 0L
                        var lastEmit = 0L
                        while (true) {
                            ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            readTotal += n
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 120L) {
                                lastEmit = now
                                _state.value = _state.value.copy(
                                    bytesRead = readTotal,
                                    totalBytes = total,
                                )
                            }
                        }
                    }
                }
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) {
                    throw IllegalStateException("Failed to move downloaded file $name")
                }
            } catch (t: Throwable) {
                tmp.delete()
                throw t
            } finally {
                conn.disconnect()
            }
        }
}
