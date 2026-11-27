# OCR

On-device OCR for Android by RDSkills Lab (`com.rdskillslab.ocr`). Extracts clean Markdown from
PDFs and images using ONNX Runtime — 100% offline, files never leave the device.
**All model weights ship inside the APK** — nothing is downloaded at runtime, ever.

## Engine modes

| Mode | Stack |
|------|-------|
| **Hybrid** (default) | Indra `orient.onnx` + Kotlin deskew → OCRia-nano-1 detection, script routing & recognition → TableNet layout |
| **OCRia Only** | Pure OCRia-nano-1 (sideways retry + router flip + Kotlin deskew) + TableNet layout |
| **Indra Full** | Classic Datalab Indra pipeline (det/rec/order/orient + optional multilingual & math) |

On first launch the bundled weights (~77 MB, stored uncompressed in the APK) are copied out of
assets into the app's private storage. No network access is required at any point.

## OCRia-nano-1 pipeline (Kotlin port of LiteParse `ocr/ocria`)

- `det.onnx` segmentation → 4-connected components → min-area rects → shrink expansion →
  collinear merge → adaptive second pass for small print → faint short-token recovery.
- `router.onnx` picks the page's script group (Latin / CJK / RTL / World) by width share,
  per-line overrides, and an upside-down flip vote.
- `rec_*.onnx` recognizers with **in-graph CTC decode** (`ids`, `conf`), width-sorted batches of 32
  padded to 128 px, charset index `chars[id-1]`, RTL visual→logical bidi reordering.
- Latin rescue (page + per-line), off-script re-reads, homoglyph cleanup, gutter splitting.

## TableNet layout (Phase 2)

`tablenet.onnx` (Kotlin port of LiteParse `ocr/table_model`) runs over recognized lines:

- 68-dim unit features: geometry, Fourier positional encoding, text projection profiles
  (approximated from line geometry), and raster rule-line features (dark-run detection +
  union-find merge at 1024 px).
- Node / pair / block-class heads → table grouping, header-band detection, row/column grid
  decoding with spans, ruled-lattice reconstruction, unruled-row folding, TOC/prose/chart
  rejection.
- Tables render as Markdown pipes (HTML when spans are present); headings, titles, captions,
  lists and code blocks are recovered from block classes in reading order.

## Math & fallback (Phase 3)

- **Formula → LaTeX:** blocks TableNet classifies as `Formula` are re-read with the bundled Indra
  MathRec stack (`mathcls`/`math_enc`/`math_dec_*`); confident results render as display equations
  (`$$…$$`). Gated by the "Math LaTeX recognition" setting (Hybrid / Indra modes).
- **Indra fallback (optional):** low-confidence OCRia lines (< 0.6) can be re-recognized with the
  Indra base recognizer; the higher-confidence result wins. Off by default ("Indra fallback for
  weak lines" setting).

## Build

```
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

CI (GitHub Actions) builds the debug APK and runs all unit tests on every push.
The APK targets **arm64-v8a only** (`abiFilters`) to keep size down; expected ~105–110 MB.

## Licenses & notices

- **OCRia-nano-1** weights © LlamaIndex, distributed under an Open RAIL-M-based license
  (personal use permitted; behavioral use restrictions apply). Weights are **bundled in the APK**,
  pinned to HuggingFace commit `53d45fe6803a568deedb081550c2fdb97cc99f97`.
- **Indra** weights © Datalab (`datalab-to/indra-ocr`, pinned `v1.1.0`), **bundled in the APK**.
- App source © RDSkills Lab. ONNX Runtime 1.21.0 (MIT).
