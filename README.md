# OCR

On-device OCR for Android by RDSkills Lab (`com.rdskillslab.ocr`). Extracts clean Markdown from
PDFs and images using ONNX Runtime — 100% offline, files never leave the device.

## Engine modes

| Mode | Stack | Download |
|------|-------|----------|
| **Hybrid** (default) | Indra `orient.onnx` (0.4 MB) + Kotlin deskew → OCRia-nano-1 detection, script routing & recognition | ~13.8 MB core |
| **OCRia Only** | Pure OCRia-nano-1 (sideways retry + router flip + Kotlin deskew), no Indra weights | ~13.4 MB |
| **Indra Full** | Classic Datalab Indra pipeline (det/rec/order/orient + optional multilingual & math) | ~8.6 MB core |

Optional packs: OCRia TableNet layout (17.2 MB), Indra Math & LaTeX (19 MB), Indra Multilingual (19.8 MB).

## OCRia-nano-1 pipeline (Kotlin port of LiteParse `ocr/ocria`)

- `det.onnx` segmentation → 4-connected components → min-area rects → shrink expansion →
  collinear merge → adaptive second pass for small print → faint short-token recovery.
- `router.onnx` picks the page's script group (Latin / CJK / RTL / World) by width share,
  per-line overrides, and an upside-down flip vote.
- `rec_*.onnx` recognizers with **in-graph CTC decode** (`ids`, `conf`), width-sorted batches of 32
  padded to 128 px, charset index `chars[id-1]`, RTL visual→logical bidi reordering.
- Latin rescue (page + per-line), off-script re-reads, homoglyph cleanup, gutter splitting.

## Build

```
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

CI (GitHub Actions) builds the debug APK and runs all unit tests on every push.

## Licenses & notices

- **OCRia-nano-1** weights © LlamaIndex, distributed under an Open RAIL-M-based license
  (personal use permitted; behavioral use restrictions apply). Weights are downloaded at runtime
  from HuggingFace, pinned to commit `53d45fe6803a568deedb081550c2fdb97cc99f97`.
- **Indra** weights © Datalab (`datalab-to/indra-ocr`, pinned `v1.1.0`), downloaded at runtime.
- App source © RDSkills Lab. ONNX Runtime 1.21.0 (MIT).
