package com.rdskillslab.ocr.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rdskillslab.ocr.engine.OcrPageResult
import com.rdskillslab.ocr.export.ExportFormat
import com.rdskillslab.ocr.theme.IndraMonoCodeStyle
import com.rdskillslab.ocr.theme.IndraOcrTheme
import com.rdskillslab.ocr.theme.IndraTabularStyle
import com.rdskillslab.ocr.theme.IndraTheme
import com.rdskillslab.ocr.ui.components.ExportSheet
import com.rdskillslab.ocr.ui.components.IndraLogoMark
import com.rdskillslab.ocr.ui.components.ModelSetupScreen
import com.rdskillslab.ocr.ui.components.PageOverlayInspector
import com.rdskillslab.ocr.ui.components.RichDocumentView
import com.rdskillslab.ocr.ui.components.SettingsSheet
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)
        setContent {
            IndraOcrTheme {
                IndraOcrApp(vm = vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_SEND -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
            }
            Intent.ACTION_VIEW -> intent.data
            else -> null
        }
        if (uri != null) {
            vm.onFileSelected(uri)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IndraOcrApp(vm: MainViewModel = viewModel()) {
    val state by vm.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    var showSettings by remember { mutableStateOf(false) }
    var showExportSheet by remember { mutableStateOf(false) }
    var pendingSaveFormat by remember { mutableStateOf<ExportFormat?>(null) }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    var activePageFilterIdx by remember(state.results) {
        mutableIntStateOf(if (state.results.size > 1) -1 else 0)
    }

    val docPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) vm.onFileSelected(uri)
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val uri = pendingCameraUri
        pendingCameraUri = null
        if (success && uri != null) {
            vm.onFileSelected(uri)
        }
    }

    val saveAsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        val fmt = pendingSaveFormat
        pendingSaveFormat = null
        if (uri != null && fmt != null) {
            vm.saveToUri(uri, fmt, activePageFilterIdx)
        }
    }

    LaunchedEffect(state.error) {
        val err = state.error
        if (!err.isNullOrBlank()) {
            snackbarHostState.showSnackbar(err)
            vm.clearError()
        }
    }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            vm.clearStatusMessage()
        }
    }

    val bgBrush = Brush.verticalGradient(
        colors = listOf(
            IndraTheme.extended.atmosphereTop,
            IndraTheme.extended.atmosphereBottom,
        )
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBrush)
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            IndraLogoMark(size = 32.dp)
                            Column {
                                Text(
                                    text = "OCR",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                if (state.setupComplete) {
                                    val capabilities = buildList {
                                        add(state.engineMode.shortLabel)
                                        add("On-device")
                                        if (state.mathReady && state.enableMath) add("Math")
                                        if (state.multilingualReady && state.engineMode == com.rdskillslab.ocr.engine.EngineMode.INDRA_FULL) add("Multi")
                                    }.joinToString(" • ")
                                    Text(
                                        text = capabilities,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    },
                    actions = {
                        if (state.setupComplete && state.selectedUri != null && !state.isRunning) {
                            IconButton(onClick = { vm.clearDocument() }) {
                                Icon(
                                    imageVector = Icons.Outlined.AddPhotoAlternate,
                                    contentDescription = "New document",
                                )
                            }
                        }
                        if (state.setupComplete) {
                            IconButton(onClick = { showSettings = true }) {
                                Icon(
                                    imageVector = Icons.Outlined.Settings,
                                    contentDescription = "Settings and models",
                                )
                            }
                        }
                    },
                )
            },
            bottomBar = {
                if (state.setupComplete && state.results.isNotEmpty() && !state.isRunning) {
                    ResultsBottomActionBar(
                        onCopy = {
                            val textToCopy = vm.buildExportContent(ExportFormat.MARKDOWN, activePageFilterIdx)
                            clipboard.setText(AnnotatedString(textToCopy))
                            scope.launch {
                                snackbarHostState.showSnackbar("Copied Markdown to clipboard")
                            }
                        },
                        onExport = { showExportSheet = true },
                    )
                }
            },
        ) { innerPadding ->
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                val isWide = maxWidth >= 840.dp

                if (!state.setupComplete) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        ModelSetupScreen(
                            engineMode = state.engineMode,
                            onEngineModeChange = vm::setEngineMode,
                            wantMultilingual = state.wantMultilingual,
                            wantMath = state.wantMath,
                            wantOrient = state.wantOrient,
                            wantOcriaLayout = state.wantOcriaLayout,
                            downloadState = state.downloadState,
                            onWantMultilingual = vm::setWantMultilingual,
                            onWantMath = vm::setWantMath,
                            onWantOrient = vm::setWantOrient,
                            onWantOcriaLayout = vm::setWantOcriaLayout,
                            onDownload = vm::downloadSelectedModels,
                            onCancelDownload = vm::cancelDownload,
                        )
                    }
                } else if (state.selectedUri == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        EmptyLaunchpad(
                            onOpenDocument = { docPicker.launch(arrayOf("application/pdf", "image/*")) },
                            onScanCamera = {
                                val uri = PdfPageHelper.createCameraCaptureUri(context)
                                pendingCameraUri = uri
                                cameraLauncher.launch(uri)
                            },
                        )
                    }
                } else if (isWide) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .width(360.dp)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            SourceWorkspaceCard(
                                state = state,
                                compactCollapsible = false,
                                onChangeFile = { docPicker.launch(arrayOf("application/pdf", "image/*")) },
                                onToggleExpand = {},
                                onRequestThumbnail = vm::requestThumbnail,
                                onTogglePdfPage = vm::togglePdfPage,
                                onSelectAll = vm::selectAllPages,
                                onSelectFirstN = vm::selectFirstNPages,
                                onClearSelection = vm::clearPdfSelection,
                                onRangeTextChange = vm::updateCustomRangeText,
                                onApplyRange = vm::applyCustomRange,
                                onRunOcr = vm::runOcr,
                                onCancelOcr = vm::cancelOcr,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                        ) {
                            if (state.results.isNotEmpty()) {
                                ResultReviewSection(
                                    results = state.results,
                                    activePageFilterIdx = activePageFilterIdx,
                                    onPageFilterChange = { activePageFilterIdx = it },
                                    sourceFileName = state.fileName,
                                    inspectPreviews = state.inspectPreviews,
                                    onEnsureInspectPreview = vm::ensureInspectPreview,
                                    onBuildExport = { fmt, pIdx -> vm.buildExportContent(fmt, pIdx) },
                                    onCopyText = { label, txt ->
                                        clipboard.setText(AnnotatedString(txt))
                                        scope.launch { snackbarHostState.showSnackbar("Copied $label") }
                                    },
                                )
                            } else {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    shape = MaterialTheme.shapes.medium,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(28.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = "Ready to extract",
                                            style = MaterialTheme.typography.headlineSmall,
                                        )
                                        Text(
                                            text = if (state.isPdf) {
                                                "Select pages on the left and run OCR to render formatted Markdown, tables, and text."
                                            } else {
                                                "Tap Extract Text on the left to recognize lines, tables, and formulas from this image."
                                            },
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        SourceWorkspaceCard(
                            state = state,
                            compactCollapsible = state.results.isNotEmpty() && !state.isRunning,
                            onChangeFile = { docPicker.launch(arrayOf("application/pdf", "image/*")) },
                            onToggleExpand = { vm.setSourceExpanded(!state.sourceExpanded) },
                            onRequestThumbnail = vm::requestThumbnail,
                            onTogglePdfPage = vm::togglePdfPage,
                            onSelectAll = vm::selectAllPages,
                            onSelectFirstN = vm::selectFirstNPages,
                            onClearSelection = vm::clearPdfSelection,
                            onRangeTextChange = vm::updateCustomRangeText,
                            onApplyRange = vm::applyCustomRange,
                            onRunOcr = vm::runOcr,
                            onCancelOcr = vm::cancelOcr,
                        )

                        if (state.results.isNotEmpty()) {
                            ResultReviewSection(
                                results = state.results,
                                activePageFilterIdx = activePageFilterIdx,
                                onPageFilterChange = { activePageFilterIdx = it },
                                sourceFileName = state.fileName,
                                inspectPreviews = state.inspectPreviews,
                                onEnsureInspectPreview = vm::ensureInspectPreview,
                                onBuildExport = { fmt, pIdx -> vm.buildExportContent(fmt, pIdx) },
                                onCopyText = { label, txt ->
                                    clipboard.setText(AnnotatedString(txt))
                                    scope.launch { snackbarHostState.showSnackbar("Copied $label") }
                                },
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                }
            }
        }
    }

    if (showSettings) {
        SettingsSheet(
            engineMode = state.engineMode,
            coreReady = state.coreReady,
            mathReady = state.mathReady,
            multilingualReady = state.multilingualReady,
            orientReady = state.orientReady,
            ocriaCoreReady = state.ocriaCoreReady,
            ocriaLayoutReady = state.ocriaLayoutReady,
            coreBytes = state.coreBytes,
            mathBytes = state.mathBytes,
            multilingualBytes = state.multilingualBytes,
            orientBytes = state.orientBytes,
            ocriaCoreBytes = state.ocriaCoreBytes,
            ocriaLayoutBytes = state.ocriaLayoutBytes,
            totalDownloadedBytes = state.downloadedBytes,
            downloadState = state.downloadState,
            autoOrient = state.autoOrient,
            keepFurniture = state.keepFurniture,
            enableMath = state.enableMath,
            indraFallback = state.indraFallback,
            pdfDpi = state.pdfDpi,
            threads = state.threads,
            isOcrRunning = state.isRunning,
            onDismiss = { showSettings = false },
            onEngineModeChange = vm::setEngineMode,
            onDownloadTier = vm::downloadTier,
            onDeleteTier = vm::deleteTier,
            onDownloadOcriaTier = vm::downloadOcriaTier,
            onDeleteOcriaTier = vm::deleteOcriaTier,
            onSyncAllInstalled = vm::syncAllInstalled,
            onClearAllModels = vm::clearModels,
            onCancelDownload = vm::cancelDownload,
            onAutoOrientChange = vm::setAutoOrient,
            onKeepFurnitureChange = vm::setKeepFurniture,
            onEnableMathChange = vm::setEnableMath,
            onIndraFallbackChange = vm::setIndraFallback,
            onPdfDpiChange = vm::setPdfDpi,
            onThreadsChange = vm::setThreads,
        )
    }

    if (showExportSheet) {
        ExportSheet(
            sourceFileName = state.fileName,
            suggestedBaseName = vm::suggestedFileName,
            canSaveDirectToDownloads = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
            onSaveToDownloads = { fmt -> vm.saveToDownloads(fmt, activePageFilterIdx) },
            onSaveAs = { fmt ->
                pendingSaveFormat = fmt
                saveAsLauncher.launch(vm.suggestedFileName(fmt))
            },
            onShare = { fmt -> vm.shareExport(fmt, activePageFilterIdx) },
            onDismiss = { showExportSheet = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyLaunchpad(
    onOpenDocument: () -> Unit,
    onScanCamera: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 520.dp),
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Scan pages into clean Markdown & HTML.",
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Select a multi-page PDF, pick an image from your device, or snap a photo. Everything runs locally on-device.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onOpenDocument,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Icon(Icons.Outlined.FileOpen, contentDescription = null, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Open PDF or Image", style = MaterialTheme.typography.labelLarge)
                }

                FilledTonalButton(
                    onClick = onScanCamera,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Icon(Icons.Outlined.CameraAlt, contentDescription = null, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Scan with Camera", style = MaterialTheme.typography.labelLarge)
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CapabilityBadge("PDF page ranges")
                CapabilityBadge("HTML tables")
                CapabilityBadge("LaTeX formulas")
                CapabilityBadge("MD / HTML / TXT / JSON")
            }
        }
    }
}

@Composable
private fun CapabilityBadge(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.extraSmall,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceWorkspaceCard(
    state: MainUiState,
    compactCollapsible: Boolean,
    onChangeFile: () -> Unit,
    onToggleExpand: () -> Unit,
    onRequestThumbnail: (Int) -> Unit,
    onTogglePdfPage: (Int) -> Unit,
    onSelectAll: () -> Unit,
    onSelectFirstN: (Int) -> Unit,
    onClearSelection: () -> Unit,
    onRangeTextChange: (String) -> Unit,
    onApplyRange: () -> Unit,
    onRunOcr: () -> Unit,
    onCancelOcr: () -> Unit,
) {
    val expanded = !compactCollapsible || state.sourceExpanded

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // File header bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (compactCollapsible) Modifier.clickable(onClick = onToggleExpand) else Modifier),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.size(38.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (state.isPdf) Icons.Outlined.PictureAsPdf else Icons.Outlined.Image,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.fileName.ifEmpty { "Selected document" },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = if (state.isPdf) {
                        "${state.pdfPageCount} pages • ${state.selectedPdfPages.size} selected"
                    } else {
                        val bmp = state.imagePreview
                        if (bmp != null) "Image • ${bmp.width}×${bmp.height}" else "Image"
                    }
                    Text(
                        text = meta,
                        style = IndraTabularStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!state.isRunning) {
                    IconButton(onClick = onChangeFile) {
                        Icon(
                            imageVector = Icons.Outlined.SwapHoriz,
                            contentDescription = "Change file",
                        )
                    }
                }
                if (compactCollapsible) {
                    IconButton(onClick = onToggleExpand) {
                        Icon(
                            imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = if (expanded) "Collapse source" else "Expand source",
                        )
                    }
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    state.imagePreview?.let { bmp ->
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Image preview",
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .clip(MaterialTheme.shapes.small)
                                .background(MaterialTheme.colorScheme.surfaceContainer),
                            contentScale = ContentScale.Fit,
                        )
                    }

                    if (state.isPdf && state.pdfPageCount > 0) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            AssistChip(onClick = onSelectAll, label = { Text("All") })
                            AssistChip(onClick = { onSelectFirstN(1) }, label = { Text("Page 1") })
                            if (state.pdfPageCount >= 3) {
                                AssistChip(onClick = { onSelectFirstN(3) }, label = { Text("First 3") })
                            }
                            if (state.pdfPageCount >= 5) {
                                AssistChip(onClick = { onSelectFirstN(5) }, label = { Text("First 5") })
                            }
                            if (state.selectedPdfPages.isNotEmpty()) {
                                AssistChip(onClick = onClearSelection, label = { Text("Clear") })
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = state.customRangeText,
                                onValueChange = onRangeTextChange,
                                label = { Text("Pages (e.g. 1-3, 5)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                onClick = onApplyRange,
                                shape = MaterialTheme.shapes.small,
                            ) {
                                Text("Apply")
                            }
                        }

                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(vertical = 2.dp),
                        ) {
                            items((0 until state.pdfPageCount).toList(), key = { it }) { pageIdx ->
                                LaunchedEffect(pageIdx) {
                                    onRequestThumbnail(pageIdx)
                                }
                                val selected = pageIdx in state.selectedPdfPages
                                val thumb = state.thumbnails[pageIdx]
                                Surface(
                                    modifier = Modifier
                                        .width(88.dp)
                                        .clip(MaterialTheme.shapes.small)
                                        .clickable { onTogglePdfPage(pageIdx) },
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(
                                        width = if (selected) 2.dp else 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    ),
                                    color = if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLowest,
                                ) {
                                    Column(
                                        modifier = Modifier.padding(6.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .aspectRatio(0.74f)
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(MaterialTheme.colorScheme.surfaceContainer),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (thumb != null) {
                                                Image(
                                                    bitmap = thumb.asImageBitmap(),
                                                    contentDescription = "Page ${pageIdx + 1}",
                                                    modifier = Modifier.fillMaxSize(),
                                                    contentScale = ContentScale.Fit,
                                                )
                                            } else {
                                                Text("${pageIdx + 1}", style = IndraTabularStyle)
                                            }
                                            if (selected) {
                                                Icon(
                                                    imageVector = Icons.Outlined.CheckCircle,
                                                    contentDescription = "Selected",
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier
                                                        .align(Alignment.TopEnd)
                                                        .padding(3.dp)
                                                        .size(16.dp),
                                                )
                                            }
                                        }
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = "P${pageIdx + 1}",
                                            style = IndraTabularStyle.copy(
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                            ),
                                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onRunOcr,
                            enabled = (!state.isPdf || state.selectedPdfPages.isNotEmpty()) && !state.isRunning,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp),
                        ) {
                            Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            val label = when {
                                state.isRunning -> "Processing…"
                                state.isPdf -> "Extract ${state.selectedPdfPages.size} Page(s)"
                                else -> "Extract Text"
                            }
                            Text(label, style = MaterialTheme.typography.labelLarge)
                        }
                        if (state.isRunning) {
                            OutlinedButton(
                                onClick = onCancelOcr,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.height(48.dp),
                            ) {
                                Icon(Icons.Outlined.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Stop")
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(visible = state.isRunning) {
                Column(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (state.progressTotal > 1) {
                        LinearProgressIndicator(
                            progress = {
                                (state.progressDone.toFloat() / state.progressTotal.coerceAtLeast(1)).coerceIn(0f, 1f)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = state.progressStage.ifEmpty { "Running OCR…" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (state.progressTotal > 1) {
                            Text(
                                text = "${state.progressDone}/${state.progressTotal}",
                                style = IndraTabularStyle,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResultReviewSection(
    results: List<OcrPageResult>,
    activePageFilterIdx: Int,
    onPageFilterChange: (Int) -> Unit,
    sourceFileName: String,
    inspectPreviews: Map<Int, android.graphics.Bitmap>,
    onEnsureInspectPreview: (Int) -> Unit,
    onBuildExport: (ExportFormat, Int) -> String,
    onCopyText: (label: String, text: String) -> Unit,
) {
    var viewMode by remember { mutableIntStateOf(0) } // 0=Rendered, 1=Source, 2=Inspect
    var sourceFormat by remember { mutableStateOf(ExportFormat.MARKDOWN) }

    val activePages = if (activePageFilterIdx < 0) results else listOfNotNull(results.getOrNull(activePageFilterIdx))
    val totalMs = activePages.sumOf { it.timingsMs["total_ms"] ?: 0L }
    val totalLines = activePages.sumOf { it.lines.size }
    val totalSec = String.format(Locale.US, "%.2fs", totalMs / 1000.0)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Summary & page filter header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "Extracted Document",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "${activePages.size} page(s) • $totalLines lines • $totalSec",
                    style = IndraTabularStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (results.size > 1) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = activePageFilterIdx == -1,
                    onClick = { onPageFilterChange(-1) },
                    label = { Text("All (${results.size})") },
                )
                results.forEachIndexed { idx, page ->
                    FilterChip(
                        selected = activePageFilterIdx == idx,
                        onClick = { onPageFilterChange(idx) },
                        label = { Text("Page ${page.pageNumber}") },
                    )
                }
            }
        }

        val modes = listOf("Rendered", "Source", "Inspect")
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            modes.forEachIndexed { idx, label ->
                SegmentedButton(
                    selected = viewMode == idx,
                    onClick = { viewMode = idx },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = modes.size),
                    label = { Text(label, style = MaterialTheme.typography.labelMedium) },
                )
            }
        }

        AnimatedContent(targetState = viewMode, label = "ResultViewMode") { mode ->
            when (mode) {
                0 -> {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            activePages.forEachIndexed { idx, page ->
                                if (activePages.size > 1) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            shape = MaterialTheme.shapes.extraSmall,
                                        ) {
                                            Text(
                                                text = "PAGE ${page.pageNumber}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                            )
                                        }
                                        HorizontalDivider(
                                            modifier = Modifier.weight(1f),
                                            color = MaterialTheme.colorScheme.outlineVariant,
                                        )
                                    }
                                }
                                RichDocumentView(
                                    markdown = page.markdown,
                                    onCopySnippet = onCopyText,
                                )
                                if (idx < activePages.lastIndex) {
                                    Spacer(Modifier.height(4.dp))
                                }
                            }
                        }
                    }
                }

                1 -> {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(
                                    ExportFormat.MARKDOWN to "Markdown",
                                    ExportFormat.HTML to "HTML",
                                    ExportFormat.TEXT to "Plain Text",
                                ).forEach { (fmt, label) ->
                                    FilterChip(
                                        selected = sourceFormat == fmt,
                                        onClick = { sourceFormat = fmt },
                                        label = { Text(label) },
                                    )
                                }
                            }
                            TextButton(
                                onClick = {
                                    val content = onBuildExport(sourceFormat, activePageFilterIdx)
                                    onCopyText(sourceFormat.title, content)
                                }
                            ) {
                                Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Copy")
                            }
                        }

                        val rawText = remember(activePages, sourceFormat, sourceFileName) {
                            onBuildExport(sourceFormat, activePageFilterIdx)
                        }
                        Surface(
                            color = IndraTheme.extended.codeSurface,
                            shape = MaterialTheme.shapes.medium,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(14.dp)
                            ) {
                                SelectionContainer {
                                    Text(
                                        text = rawText.ifBlank { "(Empty output)" },
                                        style = IndraMonoCodeStyle,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }

                else -> {
                    val inspectPage = activePages.firstOrNull()
                    if (inspectPage != null) {
                        LaunchedEffect(inspectPage.pageNumber) {
                            onEnsureInspectPreview(inspectPage.pageNumber)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (activePages.size > 1) {
                                Text(
                                    text = "Inspecting Page ${inspectPage.pageNumber}. Select a single page chip above to inspect other pages.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            PageOverlayInspector(
                                page = inspectPage,
                                previewBitmap = inspectPreviews[inspectPage.pageNumber],
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ResultsBottomActionBar(
    onCopy: () -> Unit,
    onExport: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 4.dp,
        shadowElevation = 6.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = onCopy,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp),
            ) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Copy MD")
            }
            Button(
                onClick = onExport,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .weight(1.3f)
                    .height(46.dp),
            ) {
                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Download / Export")
            }
        }
    }
}
