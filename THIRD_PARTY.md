# Third-party materials

The PolyForm Noncommercial 1.0.0 licence in the root covers our own code only. Every library, font, data set and model in this repository belongs to its authors and is distributed on the terms its authors set. We do not change those terms and grant no rights to other people's code. THIRD_PARTY.md lists the components and their licences. Before you use this project, check the terms of every component. If the terms of a component do not suit you, or you are not prepared to meet them, remove or replace that component. You are responsible for meeting third-party licences in your use of this project.

Our [licence](LICENSE) restricts use to noncommercial purposes. The tables below distinguish licence files supplied by the authors from declarations in package metadata and evidence from other releases.

| Component | Sources and notices |
| --- | --- |
| shadcn/ui (MIT), base64-js 1.5.1 (MIT), HACL* generated code (MIT) and KaRaMeL support headers (Apache-2.0) | [UI, OCR worker and runtime notices](notices/ui-ocr-runtime/README.md) |
| Tesseract.js worker and its bundled dependencies | [Worker licences](notices/ocr/worker/README.md) |
| Tesseract.js Core and its native dependencies | [Native libraries and notices](notices/ocr/native/README.md) |
| Food composition in Digital Plate | [USDA FoodData Central records and CC0 terms](web/modules/digital-plate/CREDITS.md) |
| Android, file manager and build | [Android overview](notices/ANDROID.md), [FileExplorer](android/fm/NOTICE), [FileExplorer MIT text](android/fm/LICENSE-FileExplorer-MIT.txt) |
| Embedded Python, Pyodide, SQLite, time zones and Android libraries | [Runtime index](notices/runtime/README.md), [StackFrame and ErrorStackParser MIT text](notices/runtime/texts/StackFrame-ErrorStackParser-MIT.txt), [CPython, OpenSSL and bzip2](notices/python/README.md) |
| Plate and Plate Core | [Packages and fonts](web/plates/THIRD_PARTY.md), [Versions and checksums](web/plates/third-party.json) |
| Recognition engines, data and fonts | [OCR assets](notices/ocr/README.md), [ONNX Runtime and language data](notices/onnx-tessdata/README.md) |
| English OCR data in `4.0.0_best_int` | [Apache 2.0](notices/onnx-tessdata/tessdata/LICENSE). The npm package metadata declares MIT. |
| Typing and Digital Plate | [Dependency licences](web/modules/licenses/README.md), [Typing credits](web/modules/typing/CREDITS.md), [Digital Plate credits](web/modules/digital-plate/CREDITS.md) |
| Typing styles and components | [Android notices](android/app/src/main/assets/typing/DEPENDENCY-LICENSES.md), [Tailwind CSS 3.4.19](notices/typing/tailwindcss-3.4.19-MIT.txt), [tailwindcss-animate 1.0.7](notices/typing/tailwindcss-animate-1.0.7-MIT.txt), [sources and checksums](notices/typing/sources.json) |

## Supplementary notices

The Plate inventory has 32 package entries without a separate licence file in the installed dependency. The following references document the available evidence.

| Entries | Supporting material |
| ---: | --- |
| 17 | [Radix, Embla and input components](notices/ui/README.md). The author confirmed that the MIT text from react-remove-scroll-bar 2.3.9 applies to 2.3.8. |
| 10 | [Other libraries and build tools](notices/misc/README.md). The releases of guid-typescript and dlv declare ISC and MIT respectively without supplying full licence texts. These packages are fetched during dependency installation. |
| 2 | [ONNX Runtime 1.30.0](notices/onnx130/README.md) |
| 3 | [Two ONNX Runtime Web versions and English OCR data](notices/onnx-tessdata/README.md) |

The [OCR comparison](notices/onnx-tessdata/sources.json) documents the English model by section, alongside package metadata and the upstream data licence. The [upstream directory](notices/onnx-tessdata/) retains the relevant ONNX Runtime and language data notices. Individual indexes flag cases where the version is known but the exact build revision is uncertain.

The bundled web assets correspond to this mobile version. Digital Plate's example image and the fonts have separate attribution. Optional Food-101 classification weights are downloaded separately and are absent from this archive.
