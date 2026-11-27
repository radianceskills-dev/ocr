package com.rdskillslab.ocr.engine

/**
 * The app ships a single engine: Datalab Indra OCR v1.2.0 (100% offline, all weights bundled).
 * Kept as a one-entry enum so existing prefs/UI code that references EngineMode still compiles.
 */
enum class EngineMode(
    val id: String,
    val label: String,
    val shortLabel: String,
    val description: String,
) {
    INDRA(
        id = "indra",
        label = "Indra OCR",
        shortLabel = "Indra",
        description = "Datalab Indra v1.2.0 — 95 languages, handwriting (Latin), native tables, math LaTeX. 100% offline.",
    );

    companion object {
        fun fromId(id: String?): EngineMode = INDRA
    }
}
