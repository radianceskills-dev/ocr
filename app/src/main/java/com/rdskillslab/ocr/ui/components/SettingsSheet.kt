package com.rdskillslab.ocr.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.rdskillslab.ocr.engine.EngineMode
import com.rdskillslab.ocr.engine.IndraModelStore
import com.rdskillslab.ocr.engine.ModelDownloadState
import com.rdskillslab.ocr.engine.ModelTier
import com.rdskillslab.ocr.engine.OcriaTier
import com.rdskillslab.ocr.theme.IndraTabularStyle
import com.rdskillslab.ocr.theme.IndraTheme
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    engineMode: EngineMode,
    coreReady: Boolean,
    mathReady: Boolean,
    multilingualReady: Boolean,
    orientReady: Boolean,
    ocriaCoreReady: Boolean,
    ocriaLayoutReady: Boolean,
    coreBytes: Long,
    mathBytes: Long,
    multilingualBytes: Long,
    orientBytes: Long,
    ocriaCoreBytes: Long,
    ocriaLayoutBytes: Long,
    totalDownloadedBytes: Long,
    downloadState: ModelDownloadState,
    autoOrient: Boolean,
    keepFurniture: Boolean,
    enableMath: Boolean,
    indraFallback: Boolean,
    pdfDpi: Int,
    threads: Int,
    isOcrRunning: Boolean,
    onDismiss: () -> Unit,
    onEngineModeChange: (EngineMode) -> Unit,
    onDownloadTier: (ModelTier) -> Unit,
    onDeleteTier: (ModelTier) -> Unit,
    onDownloadOcriaTier: (OcriaTier) -> Unit,
    onDeleteOcriaTier: (OcriaTier) -> Unit,
    onSyncAllInstalled: () -> Unit,
    onClearAllModels: () -> Unit,
    onCancelDownload: () -> Unit,
    onAutoOrientChange: (Boolean) -> Unit,
    onKeepFurnitureChange: (Boolean) -> Unit,
    onEnableMathChange: (Boolean) -> Unit,
    onIndraFallbackChange: (Boolean) -> Unit,
    onPdfDpiChange: (Int) -> Unit,
    onThreadsChange: (Int) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var confirmClearAll by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Settings & Models",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = formatBytesCompact(totalDownloadedBytes),
                    style = IndraTabularStyle,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            // Engine mode
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "OCR ENGINE",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { heading() },
                )
                val modes = EngineMode.entries
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    modes.forEachIndexed { idx, mode ->
                        SegmentedButton(
                            selected = engineMode == mode,
                            onClick = { onEngineModeChange(mode) },
                            enabled = !downloadState.isDownloading && !isOcrRunning,
                            shape = SegmentedButtonDefaults.itemShape(index = idx, count = modes.size),
                            label = { Text(mode.shortLabel, style = MaterialTheme.typography.labelMedium) },
                        )
                    }
                }
                Text(
                    text = engineMode.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Models & Sync section
            Text(
                text = "NEURAL MODEL PACKS",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { heading() },
            )

            AnimatedVisibility(visible = downloadState.isDownloading) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Syncing ${downloadState.currentFile} (${downloadState.fileIndex}/${downloadState.totalFiles})",
                                style = MaterialTheme.typography.labelMedium,
                            )
                            Text(
                                text = formatBytesCompact(downloadState.bytesRead),
                                style = IndraTabularStyle,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (downloadState.totalBytes > 0) {
                            LinearProgressIndicator(
                                progress = { (downloadState.bytesRead.toFloat() / downloadState.totalBytes).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        TextButton(
                            onClick = onCancelDownload,
                            modifier = Modifier.align(Alignment.End),
                        ) {
                            Text("Cancel download")
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ModelPackRow(
                    title = OcriaTier.OCRIA_CORE.label,
                    approxSizeMb = OcriaTier.OCRIA_CORE.approxSizeMb,
                    installed = ocriaCoreReady,
                    actualBytes = ocriaCoreBytes,
                    canDelete = engineMode == EngineMode.INDRA_FULL,
                    enabled = !downloadState.isDownloading && !isOcrRunning,
                    onDownload = { onDownloadOcriaTier(OcriaTier.OCRIA_CORE) },
                    onDelete = { onDeleteOcriaTier(OcriaTier.OCRIA_CORE) },
                )
                ModelPackRow(
                    title = OcriaTier.OCRIA_LAYOUT.label,
                    approxSizeMb = OcriaTier.OCRIA_LAYOUT.approxSizeMb,
                    installed = ocriaLayoutReady,
                    actualBytes = ocriaLayoutBytes,
                    canDelete = true,
                    enabled = !downloadState.isDownloading && !isOcrRunning,
                    onDownload = { onDownloadOcriaTier(OcriaTier.OCRIA_LAYOUT) },
                    onDelete = { onDeleteOcriaTier(OcriaTier.OCRIA_LAYOUT) },
                )
                ModelPackRow(
                    title = ModelTier.ORIENT.label,
                    approxSizeMb = ModelTier.ORIENT.approxSizeMb,
                    installed = orientReady,
                    actualBytes = orientBytes,
                    canDelete = true,
                    enabled = !downloadState.isDownloading && !isOcrRunning,
                    onDownload = { onDownloadTier(ModelTier.ORIENT) },
                    onDelete = { onDeleteTier(ModelTier.ORIENT) },
                )
                ModelPackRow(
                    title = ModelTier.CORE.label,
                    approxSizeMb = ModelTier.CORE.approxSizeMb,
                    installed = coreReady,
                    actualBytes = coreBytes,
                    canDelete = engineMode != EngineMode.INDRA_FULL,
                    enabled = !downloadState.isDownloading && !isOcrRunning,
                    onDownload = { onDownloadTier(ModelTier.CORE) },
                    onDelete = { onDeleteTier(ModelTier.CORE) },
                )
                ModelPackRow(
                    title = ModelTier.MATH.label,
                    approxSizeMb = ModelTier.MATH.approxSizeMb,
                    installed = mathReady,
                    actualBytes = mathBytes,
                    canDelete = true,
                    enabled = !downloadState.isDownloading && !isOcrRunning,
                    onDownload = { onDownloadTier(ModelTier.MATH) },
                    onDelete = { onDeleteTier(ModelTier.MATH) },
                )
                ModelPackRow(
                    title = ModelTier.MULTILINGUAL.label,
                    approxSizeMb = ModelTier.MULTILINGUAL.approxSizeMb,
                    installed = multilingualReady,
                    actualBytes = multilingualBytes,
                    canDelete = true,
                    enabled = !downloadState.isDownloading && !isOcrRunning,
                    onDownload = { onDownloadTier(ModelTier.MULTILINGUAL) },
                    onDelete = { onDeleteTier(ModelTier.MULTILINGUAL) },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = onSyncAllInstalled,
                    enabled = !downloadState.isDownloading && !isOcrRunning,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Sync Models")
                }
                if (totalDownloadedBytes > 0L) {
                    OutlinedButton(
                        onClick = { confirmClearAll = true },
                        enabled = !downloadState.isDownloading && !isOcrRunning,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Remove All")
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Processing options
            Text(
                text = "RECOGNITION & LAYOUT",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { heading() },
            )

            SettingSwitchRow(
                title = "Auto-orient & deskew",
                subtitle = "Detect rotated 90°/180°/270° pages and straighten skewed scans",
                checked = autoOrient,
                onCheckedChange = onAutoOrientChange,
            )
            SettingSwitchRow(
                title = "Keep page headers & footers",
                subtitle = "Include running headers and page numbers in Markdown output",
                checked = keepFurniture,
                onCheckedChange = onKeepFurnitureChange,
            )
            if (mathReady) {
                SettingSwitchRow(
                    title = "Math LaTeX recognition",
                    subtitle = "Transcribe inline and display equations using MathRec",
                    checked = enableMath,
                    onCheckedChange = onEnableMathChange,
                )
            }
            if (coreReady && engineMode != EngineMode.INDRA_FULL) {
                SettingSwitchRow(
                    title = "Indra fallback for weak lines",
                    subtitle = "Re-read low-confidence OCRia lines with Indra (slower, may improve hard scans)",
                    checked = indraFallback,
                    onCheckedChange = onIndraFallbackChange,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "PDF render quality",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val dpiOptions = listOf(150 to "150 DPI", 200 to "200 DPI", 300 to "300 DPI")
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    dpiOptions.forEachIndexed { idx, (dpi, label) ->
                        SegmentedButton(
                            selected = pdfDpi == dpi,
                            onClick = { onPdfDpiChange(dpi) },
                            shape = SegmentedButtonDefaults.itemShape(index = idx, count = dpiOptions.size),
                            label = { Text(label, style = MaterialTheme.typography.labelMedium) },
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "CPU inference threads",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val threadOptions = listOf(2 to "2 threads", 4 to "4 threads")
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    threadOptions.forEachIndexed { idx, (tCount, label) ->
                        SegmentedButton(
                            selected = threads == tCount,
                            onClick = { onThreadsChange(tCount) },
                            shape = SegmentedButtonDefaults.itemShape(index = idx, count = threadOptions.size),
                            label = { Text(label, style = MaterialTheme.typography.labelMedium) },
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Text(
                text = "OCR v1.2.0 • OCRia-nano-1 + Indra + TableNet • ONNX Runtime 1.21.0 (on-device CPU)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "OCRia-nano-1 weights © LlamaIndex, licensed under an Open RAIL-M-based license (personal use permitted; use restrictions apply). Indra weights © Datalab. All weights are bundled in this app and run entirely on-device.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text("Remove all local models?") },
            text = { Text("This frees ${formatBytesCompact(totalDownloadedBytes)} of storage. You will need to re-download the Core pack before running OCR.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmClearAll = false
                        onClearAllModels()
                        onDismiss()
                    }
                ) {
                    Text("Remove")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearAll = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun ModelPackRow(
    title: String,
    approxSizeMb: Float,
    installed: Boolean,
    actualBytes: Long,
    canDelete: Boolean,
    enabled: Boolean,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
) {
    val ext = IndraTheme.extended
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (installed) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = "Installed",
                            modifier = Modifier.size(16.dp),
                            tint = ext.success,
                        )
                    }
                }
                Text(
                    text = if (installed && actualBytes > 0L) {
                        "Installed • ${formatBytesCompact(actualBytes)}"
                    } else {
                        String.format(Locale.US, "Not installed • ~%.1f MB", approxSizeMb)
                    },
                    style = IndraTabularStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!installed) {
                FilledTonalButton(
                    onClick = onDownload,
                    enabled = enabled,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Get")
                }
            } else if (canDelete) {
                IconButton(
                    onClick = onDelete,
                    enabled = enabled,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = "Remove $title",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
        )
    }
}

private fun formatBytesCompact(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
    return String.format(Locale.US, "%.1f MB", kb / 1024.0)
}
