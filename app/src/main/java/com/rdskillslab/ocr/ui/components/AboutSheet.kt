package com.rdskillslab.ocr.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.rdskillslab.ocr.R

internal const val DATALAB_URL = "https://www.datalab.to"

/** Reads a bundled raw text resource (licenses / EULA) once and remembers it. */
@Composable
internal fun rememberRawText(resId: Int): String {
    val context = LocalContext.current
    return remember(resId) {
        context.resources.openRawResource(resId).bufferedReader().use { it.readText() }
    }
}

/** Visible attribution credit required by Datalab's written permission (2026-11-29). */
@Composable
fun PoweredByDatalab(modifier: Modifier = Modifier) {
    val uriHandler = LocalUriHandler.current
    Text(
        text = "Powered by Datalab",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
        textDecoration = TextDecoration.Underline,
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .clickable { uriHandler.openUri(DATALAB_URL) }
            .padding(vertical = 4.dp),
    )
}

/**
 * About & Licenses sheet: full Datalab Indra model licence, the app EULA
 * (which incorporates the Attachment A use restrictions as an enforceable
 * provision), and the Apache-2.0 licence for the application code.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutSheet(onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var expandedDoc by remember { mutableStateOf(0) }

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
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "About & Licenses",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "OCR v1.5.1 — 100% offline document OCR by RDSkills Lab.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            PoweredByDatalab()
            Text(
                text = "OCR in this app runs on the Indra OCR v1.2.0 model by Datalab. " +
                    "The model weights are bundled unmodified from datalab-to/indra-ocr " +
                    "(tag v1.2.0) — they have not been quantised, converted or fine-tuned. " +
                    "They are licensed under Datalab's Modified OpenRAIL-M licence, and its " +
                    "Attachment A use restrictions apply to your use of the model as an " +
                    "enforceable provision of this app's Terms of Use (EULA). Bundling is " +
                    "covered by written permission from Datalab dated 2026-11-29.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            LicenseSection(
                title = "Terms of Use (EULA)",
                resId = R.raw.eula,
                expanded = expandedDoc == R.raw.eula,
                onToggle = { expandedDoc = if (expandedDoc == R.raw.eula) 0 else R.raw.eula },
            )
            LicenseSection(
                title = "Model license — Datalab Modified OpenRAIL-M (full text)",
                resId = R.raw.model_license,
                expanded = expandedDoc == R.raw.model_license,
                onToggle = {
                    expandedDoc = if (expandedDoc == R.raw.model_license) 0 else R.raw.model_license
                },
            )
            LicenseSection(
                title = "App code license — Apache-2.0 (full text)",
                resId = R.raw.apache_license,
                expanded = expandedDoc == R.raw.apache_license,
                onToggle = {
                    expandedDoc = if (expandedDoc == R.raw.apache_license) 0 else R.raw.apache_license
                },
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Text(
                text = "App code © 2026 RDSkills Lab (Apache-2.0). Indra model weights © Datalab. " +
                    "ONNX Runtime (MIT) runs inference on-device. Your OCR output belongs to you.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LicenseSection(
    title: String,
    resId: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = onToggle,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = if (expanded) "Hide — $title" else title,
                style = MaterialTheme.typography.labelLarge,
            )
        }
        AnimatedVisibility(visible = expanded) {
            val text = rememberRawText(resId)
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.medium,
            ) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }
}
