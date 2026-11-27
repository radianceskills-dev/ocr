package com.rdskillslab.ocr.engine

enum class EngineMode(
    val id: String,
    val label: String,
    val shortLabel: String,
    val description: String,
) {
    HYBRID(
        id = "hybrid",
        label = "Hybrid",
        shortLabel = "Hybrid",
        description = "Indra orientation + OCRia detection, layout & recognition + lazy Indra math",
    ),
    OCRIA_ONLY(
        id = "ocria",
        label = "OCRia Only",
        shortLabel = "OCRia",
        description = "Lightweight OCRia-nano-1 stack (~13–30 MB), no Indra weights loaded",
    ),
    INDRA_FULL(
        id = "indra",
        label = "Indra Full",
        shortLabel = "Indra",
        description = "Classic Datalab Indra ONNX pipeline for side-by-side comparison",
    );

    companion object {
        fun fromId(id: String?): EngineMode =
            entries.firstOrNull { it.id == id } ?: HYBRID
    }
}
