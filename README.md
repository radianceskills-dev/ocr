# OCR

On-device OCR for Android by RDSkills Lab (`com.rdskillslab.ocr`). Extracts clean Markdown from
PDFs and images using **Datalab Indra OCR v1.2.0** on ONNX Runtime — 100% offline, files never
leave the device. **All model weights ship inside the APK** — nothing is downloaded at runtime, ever.

## Engine

**Datalab Indra OCR v1.2.0** — a single, 100% offline CPU pipeline (ONNX Runtime, no PyTorch/GPU).
All weights ship inside the APK; nothing is downloaded at runtime.

| Capability | Details |
|---|---|
| **Languages** | 95 measured (83 at char-F1 ≥ 0.90): Latin (~50 langs), Cyrillic, Greek, CJK, Arabic/Hebrew/RTL, Devanagari, Bengali, Tamil, Telugu, Kannada, Malayalam, Gujarati, Gurmukhi, Odia, Thai, Lao, Khmer, **Myanmar**, Sinhala, Georgian, Armenian, Ethiopic |
| **Script routing** | `script.onnx` per-line classifier → `rec.onnx` / `rec_cjk` / `rec_rtl` / `rec_world` |
| **Handwriting** | Latin-script handwriting (`hw.onnx` + `rec_hw.onnx`); cursive/faint pencil remains difficult |
| **Tables** | Native v1.2.0 structure: `tsr_rel` + `tsr_split` + `tsr_refine` (7.3 MB), +16.3 pts on OmniParseBench |
| **Math** | Inline & display LaTeX (`math_enc` / `math_dec_*` / `math_span*`) |
| **Layout** | `order.onnx` v1.2.0 with line thumbnails: headings, lists, captions, footnotes, headers/footers |
| **Orientation** | `orient.onnx` + deskew; sideways/upside-down/tilted pages |

## Native tables (Indra v1.2.0)

Table blocks detected by `order.onnx` are decoded by `tsr_rel.onnx` (word-pair relations:
same cell / same row / same column + header/outside tags), optionally refined by `tsr_split.onnx`
(row/column separator maps) and `tsr_refine.onnx` (header word refinement). A false-table
verifier (`table_verify.json`) relabels charts/prose misclassified as tables.

## Math & handwriting

- **Math LaTeX:** `mathcls.onnx` flags formula lines; `math_enc` + `math_dec_*` transcribe to LaTeX;
  `math_span*` handles inline formulas inside non-Latin text. Gated by the "Math LaTeX recognition" setting.
- **Handwriting (Latin):** `hw.onnx` classifies handwritten lines; `rec_hw.onnx` recognizes them.
  Non-Latin handwriting is a known limitation of sub-100 MB CPU models.

## Build

```
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

CI (GitHub Actions) builds the debug APK and runs all unit tests on every push.
The APK targets **arm64-v8a only** (`abiFilters`) to keep size down; expected ~105–110 MB.

## Licenses & notices

- **Indra OCR v1.2.0** weights © Datalab (`datalab-to/indra-ocr`, tag `v1.2.0`), **bundled in the APK**.
  Model weights: Modified OpenRAIL-M (free for research, personal use, and startups under $5M
  revenue/funding; cannot be used competitively with Datalab's API). Code: Apache 2.0.
  Full `MODEL_LICENSE` text included in the app's About/Licenses screen.
- App source © RDSkills Lab. ONNX Runtime 1.21.0 (MIT).
