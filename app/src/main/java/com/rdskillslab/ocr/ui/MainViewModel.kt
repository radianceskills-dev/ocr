package com.rdskillslab.ocr.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rdskillslab.ocr.engine.EngineMode
import com.rdskillslab.ocr.engine.IndraOcrEngine
import com.rdskillslab.ocr.engine.IndraModelStore
import com.rdskillslab.ocr.engine.ModelDownloadState
import com.rdskillslab.ocr.engine.ModelTier
import com.rdskillslab.ocr.engine.OcrPageResult
import com.rdskillslab.ocr.engine.PageOcrEngine
import com.rdskillslab.ocr.export.ExportFormat
import com.rdskillslab.ocr.export.OcrExporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class MainUiState(
    val engineMode: EngineMode = EngineMode.INDRA,

    // Indra packs
    val coreReady: Boolean = false,
    val multilingualReady: Boolean = false,
    val mathReady: Boolean = false,
    val orientReady: Boolean = false,
    val coreBytes: Long = 0L,
    val multilingualBytes: Long = 0L,
    val mathBytes: Long = 0L,
    val orientBytes: Long = 0L,

    val downloadedBytes: Long = 0L,
    val downloadState: ModelDownloadState = ModelDownloadState(),

    // Engine & layout preferences
    val autoOrient: Boolean = true,
    val keepFurniture: Boolean = false,
    val scriptOverride: String = "auto",
    val enableMath: Boolean = true,
    val pdfDpi: Int = 200,
    val threads: Int = 4,

    // Active document
    val selectedUri: Uri? = null,
    val fileName: String = "",
    val isPdf: Boolean = false,
    val pdfPageCount: Int = 0,
    val selectedPdfPages: List<Int> = emptyList(),
    val customRangeText: String = "",
    val thumbnails: Map<Int, Bitmap> = emptyMap(),
    val inspectPreviews: Map<Int, Bitmap> = emptyMap(), // 1-based page number -> preview bitmap
    val imagePreview: Bitmap? = null,
    val sourceExpanded: Boolean = true,

    // OCR execution & output
    val isRunning: Boolean = false,
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    val progressStage: String = "",
    val results: List<OcrPageResult> = emptyList(),
    val statusMessage: String? = null,
    val error: String? = null,

    /** Whether the user has accepted the EULA (incl. model use restrictions). */
    val termsAccepted: Boolean = false,
) {
    /** Whether the installed packs satisfy the selected engine mode. */
    val setupComplete: Boolean
        get() = coreReady
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val modelStore = IndraModelStore(application)

    private val _uiState = MutableStateFlow(
        MainUiState(
            engineMode = EngineMode.fromId(prefs.getString(KEY_ENGINE_MODE, null)),
            autoOrient = prefs.getBoolean(KEY_AUTO_ORIENT, true),
            keepFurniture = prefs.getBoolean(KEY_KEEP_FURNITURE, false),
            scriptOverride = prefs.getString(KEY_SCRIPT_OVERRIDE, "auto") ?: "auto",
            enableMath = prefs.getBoolean(KEY_ENABLE_MATH, true),
            pdfDpi = prefs.getInt(KEY_PDF_DPI, 200),
            threads = prefs.getInt(KEY_THREADS, 4),
            termsAccepted = prefs.getBoolean(KEY_TERMS_ACCEPTED, false),
        )
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var engine: PageOcrEngine? = null
    private var engineConfigKey: String = ""
    private var ocrJob: Job? = null
    private var downloadJob: Job? = null
    private var thumbJob: Job? = null

    init {
        refreshModelStatus()
        // All weights ship inside the APK: extract them to filesDir on first launch.
        viewModelScope.launch {
            try {
                modelStore.installAll()
                refreshModelStatus()
            } catch (_: CancellationException) {
                refreshModelStatus()
            } catch (e: Exception) {
                refreshModelStatus()
                _uiState.update { it.copy(error = "Model install failed: ${e.message}") }
            }
        }
        viewModelScope.launch {
            modelStore.downloadState.collect { dl ->
                if (dl.isDownloading) {
                    _uiState.update { it.copy(downloadState = dl) }
                }
                if (!dl.isDownloading) refreshModelStatus()
            }
        }
    }

    fun refreshModelStatus() {
        _uiState.update {
            it.copy(
                coreReady = modelStore.isTierReady(ModelTier.CORE),
                multilingualReady = modelStore.isTierReady(ModelTier.MULTILINGUAL),
                mathReady = modelStore.isTierReady(ModelTier.MATH),
                orientReady = modelStore.isTierReady(ModelTier.CORE),
                coreBytes = modelStore.tierBytes(ModelTier.CORE),
                multilingualBytes = modelStore.tierBytes(ModelTier.MULTILINGUAL),
                mathBytes = modelStore.tierBytes(ModelTier.MATH),
                orientBytes = 0L,
                downloadedBytes = modelStore.downloadedBytes(),
            )
        }
    }

    fun setEngineMode(mode: EngineMode) {
        prefs.edit().putString(KEY_ENGINE_MODE, mode.id).apply()
        closeEngine()
        _uiState.update { it.copy(engineMode = mode, results = emptyList()) }
    }

    fun setAutoOrient(value: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_ORIENT, value).apply()
        _uiState.update { it.copy(autoOrient = value) }
    }

    fun setKeepFurniture(value: Boolean) {
        prefs.edit().putBoolean(KEY_KEEP_FURNITURE, value).apply()
        _uiState.update { it.copy(keepFurniture = value) }
    }

    fun setScriptOverride(value: String) {
        prefs.edit().putString(KEY_SCRIPT_OVERRIDE, value).apply()
        _uiState.update { it.copy(scriptOverride = value) }
    }

    fun setEnableMath(value: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLE_MATH, value).apply()
        _uiState.update { it.copy(enableMath = value) }
    }

    fun setPdfDpi(dpi: Int) {
        prefs.edit().putInt(KEY_PDF_DPI, dpi).apply()
        _uiState.update { it.copy(pdfDpi = dpi) }
    }

    fun setThreads(threads: Int) {
        prefs.edit().putInt(KEY_THREADS, threads).apply()
        _uiState.update { it.copy(threads = threads) }
    }

    /** Records first-launch acceptance of the EULA (incl. Attachment A restrictions). */
    fun acceptTerms() {
        prefs.edit().putBoolean(KEY_TERMS_ACCEPTED, true).apply()
        _uiState.update { it.copy(termsAccepted = true) }
    }

    fun onFileSelected(uri: Uri) {
        val ctx = getApplication<Application>()
        thumbJob?.cancel()
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        viewModelScope.launch {
            try {
                val name = PdfPageHelper.queryFileName(ctx, uri)
                val isPdf = PdfPageHelper.isPdfUri(ctx, uri, name)
                if (isPdf) {
                    val count = PdfPageHelper.getPageCount(ctx, uri)
                    val defaultPages = if (count > 0) (0 until minOf(count, 3)).toList() else emptyList()
                    _uiState.update {
                        it.copy(
                            selectedUri = uri,
                            fileName = name,
                            isPdf = true,
                            pdfPageCount = count,
                            selectedPdfPages = defaultPages,
                            customRangeText = PdfPageHelper.formatPageSelection(defaultPages),
                            thumbnails = emptyMap(),
                            inspectPreviews = emptyMap(),
                            imagePreview = null,
                            sourceExpanded = true,
                            results = emptyList(),
                            error = null,
                        )
                    }
                    loadThumbnails(uri, count)
                } else {
                    val bmp = decodeSoftwareBitmap(ctx, uri)
                        ?: throw IllegalStateException("Unable to decode selected image")
                    _uiState.update {
                        it.copy(
                            selectedUri = uri,
                            fileName = name,
                            isPdf = false,
                            pdfPageCount = 0,
                            selectedPdfPages = emptyList(),
                            customRangeText = "",
                            thumbnails = emptyMap(),
                            inspectPreviews = mapOf(1 to bmp),
                            imagePreview = bmp,
                            sourceExpanded = true,
                            results = emptyList(),
                            error = null,
                        )
                    }
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(error = "Failed to open file: ${e.message}") }
            }
        }
    }

    fun clearDocument() {
        ocrJob?.cancel()
        thumbJob?.cancel()
        _uiState.update {
            it.copy(
                selectedUri = null,
                fileName = "",
                isPdf = false,
                pdfPageCount = 0,
                selectedPdfPages = emptyList(),
                customRangeText = "",
                thumbnails = emptyMap(),
                inspectPreviews = emptyMap(),
                imagePreview = null,
                sourceExpanded = true,
                isRunning = false,
                results = emptyList(),
                progressDone = 0,
                progressTotal = 0,
                progressStage = "",
            )
        }
    }

    fun setSourceExpanded(expanded: Boolean) {
        _uiState.update { it.copy(sourceExpanded = expanded) }
    }

    private fun loadThumbnails(uri: Uri, count: Int) {
        val ctx = getApplication<Application>()
        val limit = minOf(count, 24)
        thumbJob = viewModelScope.launch {
            for (i in 0 until limit) {
                val bmp = PdfPageHelper.renderThumbnail(ctx, uri, i) ?: continue
                _uiState.update { st ->
                    if (st.selectedUri != uri) st else st.copy(thumbnails = st.thumbnails + (i to bmp))
                }
            }
        }
    }

    fun requestThumbnail(pageZeroBased: Int) {
        val st = _uiState.value
        val uri = st.selectedUri ?: return
        if (!st.isPdf || st.thumbnails.containsKey(pageZeroBased)) return
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            val bmp = PdfPageHelper.renderThumbnail(ctx, uri, pageZeroBased) ?: return@launch
            _uiState.update { cur ->
                if (cur.selectedUri != uri) cur else cur.copy(thumbnails = cur.thumbnails + (pageZeroBased to bmp))
            }
        }
    }

    fun ensureInspectPreview(pageNumber1Based: Int) {
        val st = _uiState.value
        val uri = st.selectedUri ?: return
        if (!st.isPdf || st.inspectPreviews.containsKey(pageNumber1Based)) return
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            val bmp = PdfPageHelper.renderThumbnail(ctx, uri, pageNumber1Based - 1, maxDim = 1100)
                ?: return@launch
            _uiState.update { cur ->
                if (cur.selectedUri != uri) cur
                else cur.copy(inspectPreviews = cur.inspectPreviews + (pageNumber1Based to bmp))
            }
        }
    }

    fun togglePdfPage(pageZeroBased: Int) {
        _uiState.update { st ->
            val next = if (pageZeroBased in st.selectedPdfPages) {
                st.selectedPdfPages - pageZeroBased
            } else {
                (st.selectedPdfPages + pageZeroBased).sorted()
            }
            st.copy(
                selectedPdfPages = next,
                customRangeText = PdfPageHelper.formatPageSelection(next),
            )
        }
    }

    fun selectAllPages() {
        _uiState.update { st ->
            val next = (0 until st.pdfPageCount).toList()
            st.copy(selectedPdfPages = next, customRangeText = PdfPageHelper.formatPageSelection(next))
        }
    }

    fun selectFirstNPages(n: Int) {
        _uiState.update { st ->
            val next = (0 until minOf(st.pdfPageCount, n)).toList()
            st.copy(selectedPdfPages = next, customRangeText = PdfPageHelper.formatPageSelection(next))
        }
    }

    fun clearPdfSelection() {
        _uiState.update { it.copy(selectedPdfPages = emptyList(), customRangeText = "") }
    }

    fun updateCustomRangeText(text: String) {
        _uiState.update { it.copy(customRangeText = text) }
    }

    fun applyCustomRange() {
        _uiState.update { st ->
            val parsed = PdfPageHelper.parsePageRange(st.customRangeText, st.pdfPageCount)
            st.copy(
                selectedPdfPages = parsed,
                customRangeText = PdfPageHelper.formatPageSelection(parsed),
            )
        }
    }

    fun runOcr() {
        val st = _uiState.value
        val uri = st.selectedUri ?: return
        if (!st.setupComplete) {
            _uiState.update { it.copy(error = "Download the required model packs first.") }
            return
        }
        if (st.isPdf && st.selectedPdfPages.isEmpty()) {
            _uiState.update { it.copy(error = "Select at least one PDF page.") }
            return
        }

        val ctx = getApplication<Application>()
        ocrJob?.cancel()
        ocrJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRunning = true,
                    progressDone = 0,
                    progressTotal = if (st.isPdf) st.selectedPdfPages.size else 1,
                    progressStage = "Initializing ONNX engine…",
                    error = null,
                )
            }
            try {
                val ocrEngine = getOrCreateEngine(st)
                val res = if (st.isPdf) {
                    ocrEngine.recognizePdfPages(
                        context = ctx,
                        uri = uri,
                        pagesZeroBased = st.selectedPdfPages,
                        dpi = st.pdfDpi.toFloat(),
                        turn = st.autoOrient,
                    ) { done, total, stage ->
                        _uiState.update {
                            it.copy(
                                progressDone = done,
                                progressTotal = total,
                                progressStage = stage,
                            )
                        }
                    }
                } else {
                    val bmp = st.imagePreview ?: decodeSoftwareBitmap(ctx, uri)
                        ?: throw IllegalStateException("Unable to decode image")
                    val pageRes = ocrEngine.recognizeBitmap(
                        bitmap = bmp,
                        pageNumber = 1,
                        turn = st.autoOrient,
                    ) { stage ->
                        _uiState.update { it.copy(progressStage = stage) }
                    }
                    listOf(pageRes)
                }
                _uiState.update {
                    it.copy(
                        isRunning = false,
                        progressDone = it.progressTotal,
                        progressStage = "Done",
                        results = res,
                        sourceExpanded = false,
                    )
                }
            } catch (_: CancellationException) {
                _uiState.update { it.copy(isRunning = false, progressStage = "Cancelled") }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isRunning = false,
                        progressStage = "",
                        error = e.message ?: "OCR failed",
                    )
                }
            }
        }
    }

    fun cancelOcr() {
        ocrJob?.cancel()
        _uiState.update { it.copy(isRunning = false, progressStage = "Cancelled") }
    }

    fun buildExportContent(format: ExportFormat, pageIdx: Int = -1): String {
        val st = _uiState.value
        val targetPages = if (pageIdx < 0) st.results else listOfNotNull(st.results.getOrNull(pageIdx))
        return OcrExporter.buildContent(targetPages, st.fileName, format)
    }

    fun suggestedFileName(format: ExportFormat): String =
        OcrExporter.suggestedFileName(_uiState.value.fileName, format)

    fun saveToDownloads(format: ExportFormat, pageIdx: Int = -1) {
        val ctx = getApplication<Application>()
        val name = suggestedFileName(format)
        val content = buildExportContent(format, pageIdx)
        viewModelScope.launch(Dispatchers.IO) {
            OcrExporter.saveToDownloads(ctx, name, format.mimeType, content)
                .onSuccess {
                    _uiState.update { it.copy(statusMessage = "Saved $name to Downloads/OCR") }
                }
                .onFailure { e ->
                    _uiState.update { it.copy(error = e.message ?: "Save failed") }
                }
        }
    }

    fun saveToUri(uri: Uri, format: ExportFormat, pageIdx: Int = -1) {
        val ctx = getApplication<Application>()
        val name = suggestedFileName(format)
        val content = buildExportContent(format, pageIdx)
        viewModelScope.launch(Dispatchers.IO) {
            OcrExporter.writeToUri(ctx, uri, content)
                .onSuccess {
                    _uiState.update { it.copy(statusMessage = "Saved $name") }
                }
                .onFailure { e ->
                    _uiState.update { it.copy(error = e.message ?: "Save failed") }
                }
        }
    }

    fun shareExport(format: ExportFormat, pageIdx: Int = -1) {
        val ctx = getApplication<Application>()
        val name = suggestedFileName(format)
        val content = buildExportContent(format, pageIdx)
        runCatching {
            OcrExporter.shareFile(ctx, name, format.mimeType, content)
        }.onFailure { e ->
            _uiState.update { it.copy(error = "Share failed: ${e.message}") }
        }
    }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private suspend fun getOrCreateEngine(st: MainUiState): PageOcrEngine = withContext(Dispatchers.IO) {
        val enableMath = st.mathReady && st.enableMath
        val key = "${st.threads}|$enableMath|${st.keepFurniture}|${st.scriptOverride}|${st.coreReady}|${st.multilingualReady}|${st.mathReady}"
        val cur = engine
        if (cur != null && engineConfigKey == key) {
            return@withContext cur
        }
        cur?.close()
        val created = IndraOcrEngine(
            modelDir = modelStore.modelDir,
            threads = st.threads,
            enableMath = enableMath,
            keepFurniture = st.keepFurniture,
            scriptOverride = st.scriptOverride.takeIf { it != "auto" },
        )
        engine = created
        engineConfigKey = key
        created
    }

    private fun closeEngine() {
        engine?.close()
        engine = null
        engineConfigKey = ""
    }

    private suspend fun decodeSoftwareBitmap(ctx: Application, uri: Uri): Bitmap? =
        withContext(Dispatchers.IO) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(ctx.contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = false
                }
            } else {
                @Suppress("DEPRECATION")
                ctx.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }
        }

    override fun onCleared() {
        super.onCleared()
        ocrJob?.cancel()
        downloadJob?.cancel()
        thumbJob?.cancel()
        closeEngine()
    }

    companion object {
        private const val PREFS_NAME = "ocr_prefs"
        private const val KEY_ENGINE_MODE = "engine_mode"
        private const val KEY_AUTO_ORIENT = "auto_orient"
        private const val KEY_KEEP_FURNITURE = "keep_furniture"
        private const val KEY_SCRIPT_OVERRIDE = "script_override"
        private const val KEY_ENABLE_MATH = "enable_math"
        private const val KEY_PDF_DPI = "pdf_dpi"
        private const val KEY_THREADS = "threads"
        private const val KEY_TERMS_ACCEPTED = "terms_accepted_v1"
    }
}
