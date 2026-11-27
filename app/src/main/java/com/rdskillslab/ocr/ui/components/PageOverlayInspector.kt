package com.rdskillslab.ocr.ui.components

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rdskillslab.ocr.engine.OcrPageResult
import com.rdskillslab.ocr.theme.IndraTabularStyle
import com.rdskillslab.ocr.theme.IndraTheme
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PageOverlayInspector(
    page: OcrPageResult,
    previewBitmap: Bitmap?,
    modifier: Modifier = Modifier,
) {
    var selectedLineIdx by remember(page) { mutableIntStateOf(-1) }
    var showBlocks by remember { mutableIntStateOf(0) } // 0 = Lines, 1 = Layout Blocks

    val ext = IndraTheme.extended
    val rotatedBmp = remember(previewBitmap, page.rotationDeg, page.vertical) {
        if (previewBitmap == null) null
        else {
            val cwDeg = if (page.vertical) 270f else (page.rotationDeg % 360).toFloat()
            if (cwDeg == 0f) previewBitmap
            else {
                val m = Matrix().apply { postRotate(cwDeg) }
                Bitmap.createBitmap(previewBitmap, 0, 0, previewBitmap.width, previewBitmap.height, m, true)
            }
        }
    }

    val refW = (if (page.pageWidth > 0) page.pageWidth else rotatedBmp?.width ?: 1000).toFloat()
    val refH = (if (page.pageHeight > 0) page.pageHeight else rotatedBmp?.height ?: 1400).toFloat()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Stage timing telemetry strip
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth(),
        ) {
            FlowRow(
                modifier = Modifier.padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TimingBadge("Orient", page.timingsMs["orient_ms"] ?: 0L)
                TimingBadge("Detect", page.timingsMs["det_ms"] ?: 0L)
                TimingBadge("Recognize", page.timingsMs["rec_ms"] ?: 0L)
                TimingBadge("Order", page.timingsMs["order_ms"] ?: 0L)
                TimingBadge("Rot", page.rotationDeg.toLong(), suffix = "°")
                TimingBadge("Skew", 0L, textOverride = String.format(Locale.US, "%.1f°", page.skewDeg))
                if ((page.timingsMs["layout_ms"] ?: 0L) > 0L) {
                    TimingBadge("Layout", page.timingsMs["layout_ms"] ?: 0L)
                }
            }
        }

        if (page.layoutInfo.isNotEmpty()) {
            Text(
                page.layoutInfo,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (rotatedBmp != null && page.pageWidth > 0 && page.pageHeight > 0) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OverlayTogglePill(
                    label = "Lines (${page.lines.size})",
                    selected = showBlocks == 0,
                    onClick = { showBlocks = 0 },
                )
                if (page.blocks.isNotEmpty()) {
                    OverlayTogglePill(
                        label = "Layout Blocks (${page.blocks.size})",
                        selected = showBlocks == 1,
                        onClick = { showBlocks = 1 },
                    )
                }
            }

            Surface(
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio((refW / refH).coerceIn(0.45f, 1.8f))
                ) {
                    Image(
                        bitmap = rotatedBmp.asImageBitmap(),
                        contentDescription = "Annotated page preview",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val sx = size.width / refW
                        val sy = size.height / refH
                        if (showBlocks == 0) {
                            page.lines.forEachIndexed { idx, line ->
                                if (line.box.size >= 4) {
                                    val isSel = idx == selectedLineIdx
                                    val color = if (isSel) ext.overlayHeader else ext.overlayText
                                    val x0 = line.box[0] * sx
                                    val y0 = line.box[1] * sy
                                    val bw = (line.box[2] - line.box[0]) * sx
                                    val bh = (line.box[3] - line.box[1]) * sy
                                    drawRect(
                                        color = color.copy(alpha = if (isSel) 0.25f else 0.08f),
                                        topLeft = Offset(x0, y0),
                                        size = Size(bw, bh),
                                    )
                                    drawRect(
                                        color = color,
                                        topLeft = Offset(x0, y0),
                                        size = Size(bw, bh),
                                        style = Stroke(width = if (isSel) 3.dp.toPx() else 1.2.dp.toPx()),
                                    )
                                }
                            }
                        } else {
                            page.blocks.forEach { blk ->
                                if (blk.bbox.size >= 4) {
                                    val color = when (blk.label) {
                                        "Section-Header" -> ext.overlayHeader
                                        "Table", "Form" -> ext.overlayTable
                                        "List-Group" -> ext.overlayList
                                        else -> ext.overlayText
                                    }
                                    val x0 = blk.bbox[0] * sx
                                    val y0 = blk.bbox[1] * sy
                                    val bw = (blk.bbox[2] - blk.bbox[0]) * sx
                                    val bh = (blk.bbox[3] - blk.bbox[1]) * sy
                                    drawRect(
                                        color = color.copy(alpha = 0.10f),
                                        topLeft = Offset(x0, y0),
                                        size = Size(bw, bh),
                                    )
                                    drawRect(
                                        color = color,
                                        topLeft = Offset(x0, y0),
                                        size = Size(bw, bh),
                                        style = Stroke(width = 2.dp.toPx()),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Detected line inspector rows
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            page.lines.forEachIndexed { idx, line ->
                val selected = idx == selectedLineIdx
                val confPct = (line.conf * 100f).toInt().coerceIn(0, 100)
                Surface(
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(
                        1.dp,
                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .clickable { selectedLineIdx = if (selected) -1 else idx },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = String.format(Locale.US, "%02d", idx + 1),
                            style = IndraTabularStyle,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = line.text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (line.box.size >= 4) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "[%.0f, %.0f, %.0f, %.0f]",
                                        line.box[0], line.box[1], line.box[2], line.box[3]
                                    ),
                                    style = IndraTabularStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Surface(
                            color = if (confPct >= 85) ext.successContainer else MaterialTheme.colorScheme.tertiaryContainer,
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = "$confPct%",
                                style = IndraTabularStyle.copy(fontWeight = FontWeight.SemiBold),
                                color = if (confPct >= 85) ext.onSuccessContainer else MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TimingBadge(
    label: String,
    value: Long,
    suffix: String = " ms",
    textOverride: String? = null,
) {
    Column {
        Text(
            text = label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = textOverride ?: "$value$suffix",
            style = IndraTabularStyle,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun OverlayTogglePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}
