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
import com.rdskillslab.ocr.engine.HybridOcrEngine
import com.rdskillslab.ocr.engine.IndraModelStore
import com.rdskillslab.ocr.engine.ModelDownloadState
import com.rdskillslab.ocr.engine.ModelTier
import com.rdskillslab.ocr.engine.OcriaModelStore
import com.rdskillslab.ocr.engine.OcriaTier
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
    val engineMode: EngineMode = EngineMode.HYBRID,

    // Indra packs
    val coreReady: Boolean = false,
    val multilingualReady: Boolean = false,
    val mathReady: Boolean = false,
    val orientReady: Boolean = false,
    val coreBytes: Long = 0L,
    val multilingualBytes: Long = 0L,
    val mathBytes: Long = 0L,
    val orientBytes: Long = 0L,

    // OCRia packs
    val ocriaCoreReady: Boolean = false,
    val ocriaLayoutReady: Boolean = false,
    val ocriaCoreBytes: Long = 0L,
    val ocriaLayoutBytes: Long = 0L,

    val downloadedBytes: Long = 0L,
    val wantMultilingual: Boolean = false,
    val wantMath: Boolean = true,
    val wantOrient: Boolean = true,
    val wantOcriaLayout: Boolean = false,
    val downloadState: ModelDownloadState = ModelDownloadState(),

    // Engine & layout preferences
    val autoOrient: Boolean = true,
    val keepFurniture: Boolean = false,
    val enableMath: Boolean = true,
    val indraFallback: Boolean = false,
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
) {
    /** Whether the installed packs satisfy the selected engine mode. */
    val setupComplete: Boolean
        get() = when (engineMode) {
            EngineMode.HYBRID, EngineMode.OCRIA_ONLY -> ocriaCoreReady
            EngineMode.INDRA_FULL -> coreReady
        }
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val modelStore = IndraModelStore(application)
    private val ocriaStore = OcriaModelStore(application)

    private val _uiState = MutableStateFlow(
        MainUiState(
            engineMode = EngineMode.fromId(prefs.getString(KEY_ENGINE_MODE, null)),
            autoOrient = prefs.getBoolean(KEY_AUTO_ORIENT, true),
            keepFurniture = prefs.getBoolean(KEY_KEEP_FURNITURE, false),
            enableMath = prefs.getBoolean(KEY_ENABLE_MATH, true),
            indraFallback = prefs.getBoolean(KEY_INDRA_FALLBACK, false),
            pdfDpi = prefs.getInt(KEY_PDF_DPI, 200),
            threads = prefs.getInt(KEY_THREADS, 4),
            wantOrient = prefs.getBoolean(KEY_WANT_ORIENT, true),
            wantOcriaLayout = prefs.getBoolean(KEY_WANT_OCRIA_LAYOUT, false),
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
                ocriaStore.installAll().getOrThrow()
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
                if (dl.isDownloading || ocriaStore.state.value.isDownloading) {
                    _uiState.update { it.copy(downloadState = dl) }
                }
                if (!dl.isDownloading) refreshModelStatus()
            }
        }
        viewModelScope.launch {
            ocriaStore.state.collect { dl ->
                _uiState.update {
                    it.copy(downloadState = if (dl.isDownloading) dl else it.downloadState.takeIf { s -> s.isDownloading } ?: dl)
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
                orientReady = modelStore.isOrientReady(),
                coreBytes = modelStore.tierBytes(ModelTier.CORE),
                multilingualBytes = modelStore.tierBytes(ModelTier.MULTILINGUAL),
                mathBytes = modelStore.tierBytes(ModelTier.MATH),
                orientBytes = modelStore.tierBytes(ModelTier.ORIENT),
                ocriaCoreReady = ocriaStore.isCoreReady(),
                ocriaLayoutReady = ocriaStore.isLayoutReady(),
                ocriaCoreBytes = ocriaStore.tierBytes(OcriaTier.OCRIA_CORE),
                ocriaLayoutBytes = ocriaStore.tierBytes(OcriaTier.OCRIA_LAYOUT),
                downloadedBytes = modelStore.downloadedBytes() + ocriaStore.downloadedBytes(),
            )
        }
    }

    fun setEngineMode(mode: EngineMode) {
        prefs.edit().putString(KEY_ENGINE_MODE, mode.id).apply()
        closeEngine()
        _uiState.update { it.copy(engineMode = mode, results = emptyList()) }
    }

    fun setWantMultilingual(want: Boolean) {
        _uiState.update { it.copy(wantMultilingual = want) }
    }

    fun setWantMath(want: Boolean) {
        _uiState.update { it.copy(wantMath = want) }
    }

    fun setWantOrient(want: Boolean) {
        prefs.edit().putBoolean(KEY_WANT_ORIENT, want).apply()
        _uiState.update { it.copy(wantOrient = want) }
    }

    fun setWantOcriaLayout(want: Boolean) {
        prefs.edit().putBoolean(KEY_WANT_OCRIA_LAYOUT, want).apply()
        _uiState.update { it.copy(wantOcriaLayout = want) }
    }

    fun setAutoOrient(value: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_ORIENT, value).apply()
        _uiState.update { it.copy(autoOrient = value) }
    }

    fun setKeepFurniture(value: Boolean) {
        prefs.edit().putBoolean(KEY_KEEP_FURNITURE, value).apply()
        _uiState.update { it.copy(keepFurniture = value) }
    }

    fun setEnableMath(value: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLE_MATH, value).apply()
        _uiState.update { it.copy(enableMath = value) }
    }

    fun setIndraFallback(value: Boolean) {
        prefs.edit().putBoolean(KEY_INDRA_FALLBACK, value).apply()
        _uiState.update { it.copy(indraFallback = value) }
    }

    fun setPdfDpi(dpi: Int) {
        prefs.edit().putInt(KEY_PDF_DPI, dpi).apply()
        _uiState.update { it.copy(pdfDpi = dpi) }
    }

    fun setThreads(threads: Int) {
        prefs.edit().putInt(KEY_THREADS, threads).apply()
        _uiState.update { it.copy(threads = threads) }
    }

    fun downloadSelectedModels() {
        val state = _uiState.value
        val indraTiers = linkedSetOf<ModelTier>()
        val ocriaTiers = linkedSetOf<OcriaTier>()
        when (state.engineMode) {
            EngineMode.HYBRID -> {
                ocriaTiers.add(OcriaTier.OCRIA_CORE)
                if (state.wantOrient) indraTiers.add(ModelTier.ORIENT)
                if (state.wantMath) indraTiers.add(ModelTier.MATH)
                if (state.wantOcriaLayout) ocriaTiers.add(OcriaTier.OCRIA_LAYOUT)
            }
            EngineMode.OCRIA_ONLY -> {
                ocriaTiers.add(OcriaTier.OCRIA_CORE)
                if (state.wantOcriaLayout) ocriaTiers.add(OcriaTier.OCRIA_LAYOUT)
            }
            EngineMode.INDRA_FULL -> {
                indraTiers.add(ModelTier.CORE)
                if (state.wantMultilingual) indraTiers.add(ModelTier.MULTILINGUAL)
                if (state.wantMath) indraTiers.add(ModelTier.MATH)
            }
        }
        launchDownload(indraTiers, ocriaTiers, forceSync = false, doneMessage = "Models installed and ready")
    }

    fun downloadTier(tier: ModelTier) {
        launchDownload(setOf(tier), emptySet(), forceSync = false, doneMessage = "${tier.label} installed")
    }

    fun downloadOcriaTier(tier: OcriaTier) {
        launchDownload(emptySet(), setOf(tier), forceSync = false, doneMessage = "${tier.label} installed")
    }

    fun syncAllInstalled() {
        val indraTiers = ModelTier.entries.filter { modelStore.isTierReady(it) }.toSet()
        val ocriaTiers = OcriaTier.entries.filter { ocriaStore.isTierReady(it) }.toSet()
        launchDownload(indraTiers, ocriaTiers, forceSync = true, doneMessage = "Models verified and synced")
    }

    private fun launchDownload(
        indraTiers: Set<ModelTier>,
        ocriaTiers: Set<OcriaTier>,
        forceSync: Boolean,
        doneMessage: String,
    ) {
        downloadJob?.cancel()
        downloadJob = viewModelScope.launch {
            try {
                closeEngine()
                if (ocriaTiers.isNotEmpty()) {
                    ocriaStore.downloadTiers(ocriaTiers, forceSync = forceSync).getOrThrow()
                }
                if (indraTiers.isNotEmpty()) {
                    modelStore.downloadTiers(indraTiers, forceSync = forceSync)
                }
                refreshModelStatus()
                _uiState.update { it.copy(statusMessage = doneMessage) }
            } catch (_: CancellationException) {
                refreshModelStatus()
                _uiState.update { it.copy(statusMessage = "Download cancelled") }
            } catch (e: Exception) {
                refreshModelStatus()
                _uiState.update { it.copy(error = e.message ?: "Model download failed") }
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
    }

    fun deleteTier(tier: ModelTier) {
        if (tier == ModelTier.CORE) return
        closeEngine()
        modelStore.deleteTier(tier)
        refreshModelStatus()
        _uiState.update { it.copy(statusMessage = "Removed ${tier.label}") }
    }

    fun deleteOcriaTier(tier: OcriaTier) {
        closeEngine()
        ocriaStore.deleteTier(tier)
        refreshModelStatus()
        _uiState.update { it.copy(statusMessage = "Removed ${tier.label}") }
    }

    fun clearModels() {
        closeEngine()
        modelStore.clearAll()
        ocriaStore.clearAll()
        refreshModelStatus()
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
        val enableMath = st.mathReady && st.enableMath && st.engineMode != EngineMode.OCRIA_ONLY
        val key = "${st.engineMode.id}|${st.threads}|$enableMath|${st.keepFurniture}|${st.indraFallback}|" +
            "${st.multilingualReady}|${st.ocriaCoreReady}|${st.orientReady}|${st.ocriaLayoutReady}"
        val cur = engine
        if (cur != null && engineConfigKey == key) {
            return@withContext cur
        }
        cur?.close()
        val created = HybridOcrEngine(
            ocriaDir = ocriaStore.modelDir,
            indraDir = modelStore.modelDir,
            mode = st.engineMode,
            threads = st.threads,
            enableMath = enableMath,
            keepFurniture = st.keepFurniture,
            enableLayout = st.ocriaLayoutReady,
            indraFallback = st.indraFallback,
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
        private const val KEY_ENABLE_MATH = "enable_math"
        private const val KEY_INDRA_FALLBACK = "indra_fallback"
        private const val KEY_PDF_DPI = "pdf_dpi"
        private const val KEY_THREADS = "threads"
        private const val KEY_WANT_ORIENT = "want_orient"
        private const val KEY_WANT_OCRIA_LAYOUT = "want_ocria_layout"
    }
}
