package com.rdskillslab.ocr.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Functions
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rdskillslab.ocr.format.DocBlock
import com.rdskillslab.ocr.format.DocumentBlockParser
import com.rdskillslab.ocr.format.InlineSpan
import com.rdskillslab.ocr.format.LatexFormatter
import com.rdskillslab.ocr.format.MathRunStyle
import com.rdskillslab.ocr.theme.IndraMathFontFamily
import com.rdskillslab.ocr.theme.IndraMonoCodeStyle
import com.rdskillslab.ocr.theme.IndraMonoFontFamily
import com.rdskillslab.ocr.theme.IndraTheme
import kotlin.math.max

@Composable
fun RichDocumentView(
    markdown: String,
    modifier: Modifier = Modifier,
    onCopySnippet: ((label: String, text: String) -> Unit)? = null,
) {
    val blocks = remember(markdown) { DocumentBlockParser.parse(markdown) }
    val codeBg = IndraTheme.extended.codeSurface
    val linkColor = MaterialTheme.colorScheme.primary
    val mathBg = IndraTheme.extended.mathSurface

    if (blocks.isEmpty()) {
        Text(
            text = "No text detected on this page.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.padding(vertical = 12.dp),
        )
        return
    }

    SelectionContainer(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            for (block in blocks) {
                when (block) {
                    is DocBlock.Heading -> {
                        val style = when (block.level) {
                            1 -> MaterialTheme.typography.headlineLarge
                            2 -> MaterialTheme.typography.headlineMedium
                            3 -> MaterialTheme.typography.headlineSmall
                            4 -> MaterialTheme.typography.titleLarge
                            else -> MaterialTheme.typography.titleMedium
                        }
                        val annotated = remember(block.spans, codeBg, linkColor, mathBg) {
                            buildInlineAnnotated(block.spans, codeBg, linkColor, mathBg)
                        }
                        Column(modifier = Modifier.padding(top = 4.dp)) {
                            Text(
                                text = annotated,
                                style = style,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            if (block.level <= 2) {
                                Spacer(Modifier.height(6.dp))
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }

                    is DocBlock.Paragraph -> {
                        val annotated = remember(block.spans, codeBg, linkColor, mathBg) {
                            buildInlineAnnotated(block.spans, codeBg, linkColor, mathBg)
                        }
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    is DocBlock.ListBlock -> {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (item in block.items) {
                                val annotated = remember(item.spans, codeBg, linkColor, mathBg) {
                                    buildInlineAnnotated(item.spans, codeBg, linkColor, mathBg)
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    Text(
                                        text = item.marker,
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.width(26.dp),
                                    )
                                    Text(
                                        text = annotated,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }

                    is DocBlock.Quote -> {
                        Surface(
                            color = IndraTheme.extended.codeSurface,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                                Box(
                                    modifier = Modifier
                                        .width(4.dp)
                                        .fillMaxHeight()
                                        .background(MaterialTheme.colorScheme.primary)
                                )
                                Column(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    for (para in block.paragraphs) {
                                        Text(
                                            text = buildInlineAnnotated(para, codeBg, linkColor, mathBg),
                                            style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    is DocBlock.CodeBlock -> {
                        Surface(
                            color = IndraTheme.extended.codeSurface,
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 2.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = block.language.ifBlank { "CODE" }.uppercase(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (onCopySnippet != null) {
                                        IconButton(
                                            onClick = { onCopySnippet("Code block", block.code) },
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.ContentCopy,
                                                contentDescription = "Copy code",
                                                modifier = Modifier.size(16.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                                ) {
                                    Text(
                                        text = block.code,
                                        style = IndraMonoCodeStyle,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }

                    is DocBlock.MathBlock -> {
                        MathFormulaCard(
                            latex = block.latex,
                            onCopy = onCopySnippet,
                        )
                    }

                    is DocBlock.Table -> {
                        HtmlStyledTable(
                            table = block,
                            codeBg = codeBg,
                            linkColor = linkColor,
                            mathBg = mathBg,
                        )
                    }

                    is DocBlock.Figure -> {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Image,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = block.alt.ifBlank { "Detected Figure (${block.ref})" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    DocBlock.Divider -> {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 4.dp),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MathFormulaCard(
    latex: String,
    onCopy: ((String, String) -> Unit)?,
) {
    var showRaw by remember(latex) { mutableStateOf(false) }
    val pretty = remember(latex) { buildMathAnnotated(latex) }

    Surface(
        color = IndraTheme.extended.mathSurface,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable { showRaw = !showRaw },
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Functions,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.tertiary,
                    )
                    Text(
                        text = if (showRaw) "LaTeX source (tap to preview)" else "Formula (tap for LaTeX)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (onCopy != null) {
                    IconButton(
                        onClick = { onCopy("LaTeX formula", "$$${latex}$$") },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = "Copy LaTeX",
                            modifier = Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                contentAlignment = Alignment.Center,
            ) {
                if (showRaw) {
                    Text(
                        text = latex,
                        style = IndraMonoCodeStyle,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                } else {
                    Text(
                        text = pretty,
                        style = TextStyle(
                            fontFamily = IndraMathFontFamily,
                            fontSize = 18.sp,
                            lineHeight = 26.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun HtmlStyledTable(
    table: DocBlock.Table,
    codeBg: Color,
    linkColor: Color,
    mathBg: Color,
) {
    val totalCols = remember(table) {
        max(1, table.rows.maxOfOrNull { row -> row.cells.sumOf { it.colSpan } } ?: 1)
    }

    // Estimate comfortable column widths from text lengths (clamped 92dp..220dp)
    val colWidths: List<Dp> = remember(table, totalCols) {
        val maxLens = IntArray(totalCols) { 6 }
        for (row in table.rows) {
            var col = 0
            for (cell in row.cells) {
                if (col >= totalCols) break
                val textLen = flattenSpansText(cell.spans).length
                val perCol = max(1, textLen / cell.colSpan)
                for (c in col until minOf(totalCols, col + cell.colSpan)) {
                    maxLens[c] = max(maxLens[c], perCol)
                }
                col += cell.colSpan
            }
        }
        maxLens.map { chars ->
            val estimated = (chars * 8.5f + 26f).coerceIn(92f, 220f)
            estimated.dp
        }
    }

    val headerBg = IndraTheme.extended.tableHeaderBg
    val altBg = IndraTheme.extended.tableRowAlt
    val normalBg = MaterialTheme.colorScheme.surfaceContainerLowest
    val borderColor = IndraTheme.extended.tableBorder

    Surface(
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, borderColor),
        color = normalBg,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            Column {
                table.rows.forEachIndexed { rowIdx, row ->
                    val rowHasHeader = row.cells.any { it.isHeader }
                    val rowBg = when {
                        rowHasHeader -> headerBg
                        rowIdx % 2 == 1 -> altBg
                        else -> normalBg
                    }
                    Row(
                        modifier = Modifier
                            .height(IntrinsicSize.Min)
                            .background(rowBg),
                    ) {
                        var colCursor = 0
                        for (cell in row.cells) {
                            if (colCursor >= totalCols) break
                            val span = cell.colSpan.coerceAtMost(totalCols - colCursor)
                            var cellWidth = 0.dp
                            for (c in colCursor until colCursor + span) {
                                cellWidth += colWidths[c]
                            }
                            colCursor += span

                            val annotated = remember(cell.spans, codeBg, linkColor, mathBg) {
                                buildInlineAnnotated(cell.spans, codeBg, linkColor, mathBg)
                            }
                            Box(
                                modifier = Modifier
                                    .width(cellWidth)
                                    .fillMaxHeight()
                                    .border(0.5.dp, borderColor)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(
                                    text = annotated,
                                    style = if (cell.isHeader) {
                                        MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
                                    } else {
                                        MaterialTheme.typography.bodySmall
                                    },
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        // Pad any missing trailing columns in uneven rows
                        while (colCursor < totalCols) {
                            Box(
                                modifier = Modifier
                                    .width(colWidths[colCursor])
                                    .fillMaxHeight()
                                    .border(0.5.dp, borderColor)
                            )
                            colCursor++
                        }
                    }
                }
            }
        }
    }
}

private fun flattenSpansText(spans: List<InlineSpan>): String = buildString {
    for (s in spans) {
        when (s) {
            is InlineSpan.Text -> append(s.text)
            is InlineSpan.Bold -> append(flattenSpansText(s.children))
            is InlineSpan.Italic -> append(flattenSpansText(s.children))
            is InlineSpan.Underline -> append(flattenSpansText(s.children))
            is InlineSpan.Strike -> append(flattenSpansText(s.children))
            is InlineSpan.Code -> append(s.code)
            is InlineSpan.Superscript -> append(flattenSpansText(s.children))
            is InlineSpan.Subscript -> append(flattenSpansText(s.children))
            is InlineSpan.Math -> append(LatexFormatter.toPlainUnicode(s.latex))
            is InlineSpan.Link -> append(flattenSpansText(s.label))
        }
    }
}

private fun buildInlineAnnotated(
    spans: List<InlineSpan>,
    codeBg: Color,
    linkColor: Color,
    mathBg: Color,
): AnnotatedString = buildAnnotatedString {
    fun appendSpans(list: List<InlineSpan>) {
        for (span in list) {
            when (span) {
                is InlineSpan.Text -> append(span.text)
                is InlineSpan.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    appendSpans(span.children)
                }
                is InlineSpan.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    appendSpans(span.children)
                }
                is InlineSpan.Underline -> withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) {
                    appendSpans(span.children)
                }
                is InlineSpan.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                    appendSpans(span.children)
                }
                is InlineSpan.Code -> withStyle(
                    SpanStyle(
                        fontFamily = IndraMonoFontFamily,
                        background = codeBg,
                        fontSize = 13.sp,
                    )
                ) {
                    append(" ${span.code} ")
                }
                is InlineSpan.Superscript -> withStyle(
                    SpanStyle(
                        baselineShift = BaselineShift.Superscript,
                        fontSize = 11.sp,
                    )
                ) {
                    appendSpans(span.children)
                }
                is InlineSpan.Subscript -> withStyle(
                    SpanStyle(
                        baselineShift = BaselineShift.Subscript,
                        fontSize = 11.sp,
                    )
                ) {
                    appendSpans(span.children)
                }
                is InlineSpan.Math -> withStyle(
                    SpanStyle(
                        fontFamily = IndraMathFontFamily,
                        fontStyle = FontStyle.Italic,
                        background = mathBg,
                    )
                ) {
                    append(buildMathAnnotated(span.latex))
                }
                is InlineSpan.Link -> withStyle(
                    SpanStyle(
                        color = linkColor,
                        textDecoration = TextDecoration.Underline,
                    )
                ) {
                    appendSpans(span.label)
                }
            }
        }
    }
    appendSpans(spans)
}

private fun buildMathAnnotated(latex: String): AnnotatedString = buildAnnotatedString {
    val runs = LatexFormatter.format(latex)
    for (run in runs) {
        when (run.style) {
            MathRunStyle.SUPERSCRIPT -> withStyle(
                SpanStyle(
                    baselineShift = BaselineShift.Superscript,
                    fontSize = 11.sp,
                )
            ) {
                append(run.text)
            }
            MathRunStyle.SUBSCRIPT -> withStyle(
                SpanStyle(
                    baselineShift = BaselineShift.Subscript,
                    fontSize = 11.sp,
                )
            ) {
                append(run.text)
            }
            else -> append(run.text)
        }
    }
}
