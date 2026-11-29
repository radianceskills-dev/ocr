<div align="center">

<img src="docs/banner.svg" alt="OCR — offline document OCR for Android" width="100%"/>

# OCR

**Turn PDFs and photos into clean Markdown — entirely on your device.**

[![Build](https://github.com/radianceskills-dev/ocr/actions/workflows/build.yml/badge.svg)](https://github.com/radianceskills-dev/ocr/actions/workflows/build.yml)
[![Release](https://img.shields.io/github/v/release/radianceskills-dev/ocr?display_name=tag&sort=semver)](https://github.com/radianceskills-dev/ocr/releases/latest)
[![License: Apache-2.0](https://img.shields.io/badge/code-Apache--2.0-blue.svg)](LICENSE)
[![Models: Modified OpenRAIL-M](https://img.shields.io/badge/models-Modified%20OpenRAIL--M-orange.svg)](MODEL-LICENSE)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3ddc84.svg)](https://developer.android.com)
[![arm64](https://img.shields.io/badge/arch-arm64--v8a-lightgrey.svg)](#)

[**Download APK**](https://github.com/radianceskills-dev/ocr/releases/latest) · [Features](#-features) · [How it works](#-how-it-works) · [Build](#-build-from-source) · [License](#-license)

</div>

---

OCR is a privacy-first Android app that extracts structured Markdown from scanned documents,
photos, and PDFs. It runs a complete neural OCR pipeline **on-device** with ONNX Runtime —
no accounts, no servers, no telemetry. Your files never leave your phone.

## ✨ Features

| | |
|---|---|
| 🔒 **100% offline** | All model weights ship inside the APK. Works in airplane mode, forever. No runtime downloads. |
| 🌍 **95 languages** | Latin, Cyrillic, Greek, CJK, Arabic & Hebrew, Devanagari, Bengali, Tamil, Thai, Khmer, **Myanmar**, and more — with automatic per-line script routing. |
| 📊 **Real tables** | Native table-structure models reconstruct rows, columns, and spanning header cells → Markdown / HTML tables. |
| ✍️ **Handwriting** | Dedicated Latin-script handwriting classifier + recognizer. |
| ➗ **Math → LaTeX** | Inline and display formulas transcribed to LaTeX. |
| 🧭 **Robust layout** | Reading order, headings, lists, captions; sideways / upside-down / tilted pages; faint-scan contrast recovery. |
| 📄 **PDF & images** | Multi-page PDFs and camera/gallery images; export as Markdown or plain text. |
| 🪶 **Lightweight** | ~113 MB install, CPU-only, no GPU required. |

## 📥 Download

Grab the latest **`OCR-vX.Y.Z.apk`** from [**Releases**](https://github.com/radianceskills-dev/ocr/releases/latest)
and install it (Android 8.0+, arm64). Every release is signed with the same stable key, so updates
install cleanly over previous versions.

> Requires "install unknown apps" permission for your browser/file manager. A Google Play release is planned.

## 🔍 How it works

```mermaid
flowchart LR
    A[PDF / photo] --> B[Render & deskew]
    B --> C[Orientation]
    C --> D[Line detection]
    D --> E[Script routing]
    E --> F[Recognition<br/>print / handwriting / math]
    F --> G[Layout & reading order]
    G --> H[Table structure]
    H --> I[Markdown]
```

The engine is [**Indra OCR v1.2.0**](https://github.com/datalab-to/indra) by Datalab, ported to
Kotlin and run on [ONNX Runtime](https://onnxruntime.ai). Detection, script routing, recognition,
layout, native table structure, and math transcription are all bundled as ONNX models.

| Stage | Model |
|---|---|
| Line detection | `det.onnx` |
| Script routing (95 langs) | `script.onnx` |
| Recognition | `rec.onnx`, `rec_cjk`, `rec_rtl`, `rec_world` |
| Handwriting | `hw.onnx` → `rec_hw.onnx` |
| Orientation / rotation | `orient.onnx`, `rotcls.onnx` |
| Layout & reading order | `order.onnx` |
| Table structure | `tsr_rel`, `tsr_split`, `tsr_refine` |
| Math → LaTeX | `math_enc`, `math_dec_*`, `math_span*` |

## 🛠 Build from source

Requirements: JDK 17, Android SDK (compileSdk 35).

```bash
git clone https://github.com/radianceskills-dev/ocr.git
cd ocr
./gradlew :app:assembleRelease :app:testDebugUnitTest
```

The APK is written to `app/build/outputs/apk/release/`. Model weights are committed under
`app/src/main/assets/models/`, so a fresh clone builds a fully offline app with no downloads.

CI (GitHub Actions) runs the unit tests and builds a signed APK on every push.

## 🔐 Privacy

OCR contains **no network code for document processing**. Documents, images, and results are
processed entirely in memory on your device and are never uploaded. There are no analytics,
ads, or accounts.

## 📄 License

The **application source code** is licensed under the [**Apache License 2.0**](LICENSE).

The **bundled Indra model weights** are a separate work, licensed by Datalab under a
[**Modified OpenRAIL-M** license](MODEL-LICENSE) — free for research, personal use, and
organizations under $5M revenue/funding, with use restrictions that must be passed downstream.
See [`NOTICE`](NOTICE) for attribution and details.

> You may use, modify, and redistribute the app code under Apache-2.0. Redistribution of the
> model weights (including in built APKs) is governed by `MODEL-LICENSE`.

**Datalab permission & in-app compliance.** Bundling the Indra OCR v1.2.0 weights in this
offline consumer app is covered by **written permission from Datalab dated 2026-11-29**
(v1.2.0 only; no OCR API/SDK/server/service is offered to third parties). As required by
that permission, the app itself:

- includes the **full model licence text** in *Settings → About & Licenses*;
- incorporates the **Attachment A use restrictions** into its **Terms of Use (EULA)** as an
  enforceable provision, with **first-launch acceptance**;
- shows a visible **“Powered by Datalab”** credit linking to [datalab.to](https://www.datalab.to);
- states that the weights are bundled **unmodified** (no quantisation or conversion).

Your OCR output belongs to you and is not marked. Free use requires your organization to be
under **$5M in both prior-year gross revenue and total equity/debt funding** (personal use
and research excepted); see Attachment A in [`MODEL-LICENSE`](MODEL-LICENSE).

## 🙏 Acknowledgements

- [**Datalab**](https://www.datalab.to) — the excellent [Indra OCR](https://github.com/datalab-to/indra) models.
- [**ONNX Runtime**](https://onnxruntime.ai) — fast on-device inference (MIT).
- The AndroidX / Jetpack Compose and Kotlin teams.

<div align="center">

Made with care by [RDSkills Lab](https://github.com/radianceskills-dev).

</div>
