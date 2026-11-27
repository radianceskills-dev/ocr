package com.rdskillslab.ocr.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Custom vector mark matching the Indra OCR launcher icon:
 * optical viewfinder brackets enclosing typeset lines + warm amber scan bar.
 */
@Composable
fun IndraLogoMark(
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = minOf(w, h) / 256f

        // Tile backdrop with subtle diagonal light
        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFF173252), Color(0xFF10233A), Color(0xFF0B1829)),
                start = Offset.Zero,
                end = Offset(w, h),
            ),
            cornerRadius = CornerRadius(56f * s, 56f * s),
        )

        val sky = Color(0xFF8CC8FF)
        val cream = Color(0xFFF7F5F0)
        val amber = Color(0xFFF5B971)

        // Four architectural viewfinder brackets (56..200)
        val stroke = 16f * s
        val arm = 48f * s
        val corner = 12f * s

        fun bracket(pathBlock: Path.() -> Unit) {
            val p = Path().apply(pathBlock)
            drawPath(p, sky)
        }

        // Top-Left
        bracket {
            moveTo(56f * s, 68f * s)
            arcTo(
                rect = androidx.compose.ui.geometry.Rect(56f * s, 56f * s, 80f * s, 80f * s),
                startAngleDegrees = 180f,
                sweepAngleDegrees = 90f,
                forceMoveTo = false,
            )
            lineTo(104f * s, 56f * s)
            lineTo(104f * s, 72f * s)
            lineTo(72f * s, 72f * s)
            lineTo(72f * s, 104f * s)
            lineTo(56f * s, 104f * s)
            close()
        }
        // Top-Right
        bracket {
            moveTo(152f * s, 56f * s)
            lineTo(188f * s, 56f * s)
            arcTo(
                rect = androidx.compose.ui.geometry.Rect(176f * s, 56f * s, 200f * s, 80f * s),
                startAngleDegrees = 270f,
                sweepAngleDegrees = 90f,
                forceMoveTo = false,
            )
            lineTo(200f * s, 104f * s)
            lineTo(184f * s, 104f * s)
            lineTo(184f * s, 72f * s)
            lineTo(152f * s, 72f * s)
            close()
        }
        // Bottom-Right
        bracket {
            moveTo(200f * s, 152f * s)
            lineTo(200f * s, 188f * s)
            arcTo(
                rect = androidx.compose.ui.geometry.Rect(176f * s, 176f * s, 200f * s, 200f * s),
                startAngleDegrees = 0f,
                sweepAngleDegrees = 90f,
                forceMoveTo = false,
            )
            lineTo(152f * s, 200f * s)
            lineTo(152f * s, 184f * s)
            lineTo(184f * s, 184f * s)
            lineTo(184f * s, 152f * s)
            close()
        }
        // Bottom-Left
        bracket {
            moveTo(104f * s, 200f * s)
            lineTo(68f * s, 200f * s)
            arcTo(
                rect = androidx.compose.ui.geometry.Rect(56f * s, 176f * s, 80f * s, 200f * s),
                startAngleDegrees = 90f,
                sweepAngleDegrees = 90f,
                forceMoveTo = false,
            )
            lineTo(56f * s, 152f * s)
            lineTo(72f * s, 152f * s)
            lineTo(72f * s, 184f * s)
            lineTo(104f * s, 184f * s)
            close()
        }

        // Keep compiler happy with unused helpers if needed
        @Suppress("UNUSED_VARIABLE")
        val unused = stroke + arm + corner

        // Inner typeset pills
        drawRoundRect(
            color = cream,
            topLeft = Offset(88f * s, 91f * s),
            size = Size(80f * s, 14f * s),
            cornerRadius = CornerRadius(7f * s, 7f * s),
        )
        drawRoundRect(
            color = cream,
            topLeft = Offset(88f * s, 121f * s),
            size = Size(58f * s, 14f * s),
            cornerRadius = CornerRadius(7f * s, 7f * s),
        )
        drawRoundRect(
            color = amber,
            topLeft = Offset(88f * s, 151f * s),
            size = Size(60f * s, 14f * s),
            cornerRadius = CornerRadius(7f * s, 7f * s),
        )
        drawCircle(
            color = amber,
            radius = 7f * s,
            center = Offset(161f * s, 158f * s),
        )
    }
}
