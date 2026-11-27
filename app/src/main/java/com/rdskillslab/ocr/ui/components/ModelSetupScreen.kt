package com.rdskillslab.ocr.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.OfflineBolt
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rdskillslab.ocr.engine.EngineMode
import com.rdskillslab.ocr.engine.ModelDownloadState
import com.rdskillslab.ocr.engine.ModelTier
import com.rdskillslab.ocr.engine.OcriaTier
import com.rdskillslab.ocr.theme.IndraTabularStyle
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSetupScreen(
    engineMode: EngineMode,
    onEngineModeChange: (EngineMode) -> Unit,
    wantMultilingual: Boolean,
    wantMath: Boolean,
    wantOrient: Boolean,
    wantOcriaLayout: Boolean,
    downloadState: ModelDownloadState,
    onWantMultilingual: (Boolean) -> Unit,
    onWantMath: (Boolean) -> Unit,
    onWantOrient: (Boolean) -> Unit,
    onWantOcriaLayout: (Boolean) -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val totalMb = when (engineMode) {
        EngineMode.HYBRID ->
            OcriaTier.OCRIA_CORE.approxSizeMb +
                (if (wantOrient) ModelTier.ORIENT.approxSizeMb else 0f) +
                (if (wantMath) ModelTier.MATH.approxSizeMb else 0f) +
                (if (wantOcriaLayout) OcriaTier.OCRIA_LAYOUT.approxSizeMb else 0f)
        EngineMode.OCRIA_ONLY ->
            OcriaTier.OCRIA_CORE.approxSizeMb +
                (if (wantOcriaLayout) OcriaTier.OCRIA_LAYOUT.approxSizeMb else 0f)
        EngineMode.INDRA_FULL ->
            ModelTier.CORE.approxSizeMb +
                (if (wantMath) ModelTier.MATH.approxSizeMb else 0f) +
                (if (wantMultilingual) ModelTier.MULTILINGUAL.approxSizeMb else 0f)
    }
    val busy = downloadState.isDownloading

    Column(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 560.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            IndraLogoMark(size = 56.dp)
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Set up on-device OCR",
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = "OCR runs 100% offline using local neural models. All weights ship inside the app — nothing is downloaded. Pick an engine and start extracting clean Markdown from PDFs and images.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "Files never leave your device",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "OCR ENGINE",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val modes = EngineMode.entries
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                modes.forEachIndexed { idx, mode ->
                    SegmentedButton(
                        selected = engineMode == mode,
                        onClick = { onEngineModeChange(mode) },
                        enabled = !busy,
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

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (engineMode) {
                EngineMode.HYBRID -> {
                    SetupTierRow(
                        title = OcriaTier.OCRIA_CORE.label,
                        description = OcriaTier.OCRIA_CORE.description,
                        sizeText = String.format(Locale.US, "%.1f MB", OcriaTier.OCRIA_CORE.approxSizeMb),
                        badgeText = "Required",
                        checked = true,
                        enabled = false,
                        onCheckedChange = null,
                    )
                    SetupTierRow(
                        title = ModelTier.ORIENT.label,
                        description = ModelTier.ORIENT.description,
                        sizeText = String.format(Locale.US, "%.1f MB", ModelTier.ORIENT.approxSizeMb),
                        badgeText = "Recommended",
                        checked = wantOrient,
                        enabled = !busy,
                        onCheckedChange = onWantOrient,
                    )
                    SetupTierRow(
                        title = ModelTier.MATH.label,
                        description = ModelTier.MATH.description,
                        sizeText = String.format(Locale.US, "%.1f MB", ModelTier.MATH.approxSizeMb),
                        badgeText = "Recommended",
                        checked = wantMath,
                        enabled = !busy,
                        onCheckedChange = onWantMath,
                    )
                    SetupTierRow(
                        title = OcriaTier.OCRIA_LAYOUT.label,
                        description = OcriaTier.OCRIA_LAYOUT.description,
                        sizeText = String.format(Locale.US, "%.1f MB", OcriaTier.OCRIA_LAYOUT.approxSizeMb),
                        badgeText = "Optional",
                        checked = wantOcriaLayout,
                        enabled = !busy,
                        onCheckedChange = onWantOcriaLayout,
                    )
                }
                EngineMode.OCRIA_ONLY -> {
                    SetupTierRow(
                        title = OcriaTier.OCRIA_CORE.label,
                        description = OcriaTier.OCRIA_CORE.description,
                        sizeText = String.format(Locale.US, "%.1f MB", OcriaTier.OCRIA_CORE.approxSizeMb),
                        badgeText = "Required",
                        checked = true,
                        enabled = false,
                        onCheckedChange = null,
                    )
                    SetupTierRow(
                        title = OcriaTier.OCRIA_LAYOUT.label,
                        description = OcriaTier.OCRIA_LAYOUT.description,
                        sizeText = String.format(Locale.US, "%.1f MB", OcriaTier.OCRIA_LAYOUT.approxSizeMb),
                        badgeText = "Optional",
                        checked = wantOcriaLayout,
                        enabled = !busy,
                        onCheckedChange = onWantOcriaLayout,
                    )
                }
                EngineMode.INDRA_FULL -> {
                    SetupTierRow(
                        title = ModelTier.CORE.label,
                        description = ModelTier.CORE.description,
                        sizeText = String.format(Locale.US, "%.1f MB", ModelTier.CORE.approxSizeMb),
                        badgeText = "Required",
                        checked = true,
                        enabled = false,
                        onCheckedChange = null,
                    )
                    SetupTierRow(
                        title = ModelTier.MATH.label,
                        description = ModelTier.MATH.description,
                        sizeText = String.format(Locale.US, "%.1f MB", ModelTier.MATH.approxSizeMb),
                        badgeText = "Recommended",
                        checked = wantMath,
                        enabled = !busy,
                        onCheckedChange = onWantMath,
                    )
                    SetupTierRow(
                        title = ModelTier.MULTILINGUAL.label,
                        description = ModelTier.MULTILINGUAL.description,
                        sizeText = String.format(Locale.US, "%.1f MB", ModelTier.MULTILINGUAL.approxSizeMb),
                        badgeText = "Optional",
                        checked = wantMultilingual,
                        enabled = !busy,
                        onCheckedChange = onWantMultilingual,
                    )
                }
            }
        }

        AnimatedVisibility(visible = downloadState.isDownloading) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Installing ${downloadState.currentFile}",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "${downloadState.fileIndex}/${downloadState.totalFiles}",
                            style = IndraTabularStyle,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (downloadState.totalBytes > 0L) {
                        val progress = (downloadState.bytesRead.toFloat() / downloadState.totalBytes).coerceIn(0f, 1f)
                        LinearProgressIndicator(
                            progress = { progress },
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
                            text = "${formatSetupBytes(downloadState.bytesRead)} / ${formatSetupBytes(downloadState.totalBytes)}",
                            style = IndraTabularStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (downloadState.totalBytes > 0L) {
                            val pct = ((downloadState.bytesRead * 100L) / downloadState.totalBytes).toInt().coerceIn(0, 100)
                            Text(
                                text = "$pct%",
                                style = IndraTabularStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onDownload,
                enabled = !downloadState.isDownloading,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp),
            ) {
                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (downloadState.isDownloading) {
                        "Installing…"
                    } else {
                        String.format(Locale.US, "Install Models (%.1f MB)", totalMb)
                    },
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            if (downloadState.isDownloading) {
                OutlinedButton(
                    onClick = onCancelDownload,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.height(50.dp),
                ) {
                    Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Cancel")
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.OfflineBolt,
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Models are bundled in the app and prepared automatically. You can switch engines or restore packs anytime in Settings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SetupTierRow(
    title: String,
    description: String,
    sizeText: String,
    badgeText: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
) {
    val rowModifier = if (enabled && onCheckedChange != null) {
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .toggleable(
                value = checked,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            )
    } else {
        Modifier.fillMaxWidth()
    }

    Surface(
        color = if (checked) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(
            width = if (checked) 1.5.dp else 1.dp,
            color = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = rowModifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Checkbox(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                modifier = Modifier.padding(top = 2.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = sizeText,
                        style = IndraTabularStyle.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Surface(
                    color = if (badgeText == "Required" || badgeText == "Recommended") {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    shape = MaterialTheme.shapes.extraSmall,
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (badgeText == "Required" || badgeText == "Recommended") {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

private fun formatSetupBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
    return String.format(Locale.US, "%.1f MB", kb / 1024.0)
}
