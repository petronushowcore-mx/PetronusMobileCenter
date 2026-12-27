# Third-party components in PetronusOperationalCentre for Android 0.8.38

This list covers the Android source tree for build 55. Paths are relative to `android`. In web project descriptions, `A` stands for `app/src/main/assets/`. The indicated files and archives preserve the notices. Build descriptors identify the dependencies declared for each project. The optimised APK may contain a different selection.

## File manager

Module `fm` uses parts of [FileExplorer](https://github.com/SysAdminDoc/FileExplorer) at revision `6492cdc`. Copyright (c) 2025 SysAdminDoc. The [MIT text](../android/fm/LICENSE-FileExplorer-MIT.txt), [porting and change notes](../android/fm/NOTICE) and source headers are preserved. To see the MIT text in the app, open About / Licences.

## Embedded Python projects

The news digest, sports, navigation, finance, goals, documents, learning and digital housekeeping projects share the runtime at `A/projects/runtime/`. The [catalogue](../android/app/src/main/assets/projects/catalog.json) and [module list](../android/app/src/main/assets/projects/sources.json) identify entry points and sources. The [worker](../android/app/src/main/assets/projects/worker.js) loads the libraries.

| Component | Revision and contents | Materials in the tree |
|---|---|---|
| [Pyodide](https://github.com/pyodide/pyodide) | 0.27.7, wasm32, Emscripten 3.1.58 | `pyodide.js`, `pyodide.asm.js`, `pyodide.asm.wasm`, [MPL 2.0](../android/app/src/main/assets/projects/runtime/PYODIDE-LICENSE.txt) |
| [CPython](https://github.com/python/cpython) | 3.12.7, standard library and embedded interpreter | `python_stdlib.zip` and the Pyodide web module. The module references the [Python licence page](https://www.python.org/psf/license/). |
| Pyodide modules for CPython | `sqlite3`, `ssl` and `hashlib`, each at package version 1.0.0 | Three `cp312` wheels. The pysqlite notice appears in `sqlite3/dbapi2.py` inside the wheel. The wheel version does not identify the SQLite engine version. |
| OpenSSL | 1.1.1w | `openssl-1.1.1w.zip` containing `libcrypto.so` and `libssl.so` |
| [tzdata](https://github.com/python/tzdata) | 2024.1 with IANA 2024a data | `tzdata-2024.1-py2.py3-none-any.whl` contains `tzdata-2024.1.dist-info/LICENSE` and `LICENSE_APACHE`. Copyright (c) 2020, Paul Ganssle (Google). |

The [Pyodide registry](../android/app/src/main/assets/projects/runtime/pyodide-lock.json) lists available packages. The directory alongside it contains five archives from that list. The interpreter binary also names Expat 2.6.3, bzip2 and zlib 1.2.13. It retains zlib author credits for Jean-loup Gailly and Mark Adler.

## Fonts

Names, versions and project links come from the `name` tables of WOFF and WOFF2 files. Directories with identical assets may contain duplicate copies. The metadata specifies the [SIL Open Font License](https://scripts.sil.org/OFL).

| Family and version | Credits | Used in |
|---|---|---|
| [Manrope](https://github.com/sharanda/manrope) 4.504 | Copyright 2019 The Manrope Project Authors | Digital Plate, Plate, Plate Core and Keys |
| [Unbounded](https://github.com/googlefonts/unbounded) 1.701 | Copyright 2022 The Unbounded Project Authors | Digital Plate, Plate and Plate Core |
| [JetBrains Mono](https://github.com/JetBrains/JetBrainsMono) 2.211 | Copyright 2020 The JetBrains Mono Project Authors | Keys |

The Digital Plate [dependency file](../android/app/src/main/assets/digital-plate/DEPENDENCY-LICENSES.md) preserves the SIL Open Font License 1.1 texts for Manrope and Unbounded. Fontsource package version 5.3.0 identifies the font distribution revision.

## Web projects, images and data

**Digital Plate.** The [notices](../android/app/src/main/assets/digital-plate/DEPENDENCY-LICENSES.md) cover Manrope and Unbounded, lucide-react 0.562.0 with a separate Feather credit, React and React DOM 19.3.1, scheduler 0.28.0 and Zod 4.6.7. The [project credits](../android/app/src/main/assets/digital-plate/CREDITS.md) cite [USDA FoodData Central](https://fdc.nal.usda.gov/) (FNDDS 2021–2023) and [WHO guidance](https://www.who.int/news-room/fact-sheets/detail/healthy-diet). The image [sample-caesar.jpg](../android/app/src/main/assets/digital-plate/sample-caesar.jpg) is [Caesar salad](https://commons.wikimedia.org/wiki/File:Caesar-salad.jpg) by TELLURIDE 749 (Telluride), licensed under [CC BY-SA 3.0](https://creativecommons.org/licenses/by-sa/3.0).

**Plate and Plate Core.** The [plate.html](../android/app/src/main/assets/plate-projects/plate.html) and [core.html](../android/app/src/main/assets/plate-projects/core.html) entry pages open different builds. The projects list React and React DOM 19.2.3, scheduler 0.27.0, lucide-react 0.562.0 and Zod 4.3.5 for Plate or 4.6.7 for Plate Core. Their recognition features use the following components.

- [Transformers.js](https://github.com/huggingface/transformers.js) 4.3.2 and ONNX Runtime Web. The directory `A/plate-projects/assets/` contains the classifier worker and two `.mjs` and `.wasm` pairs for standard and Asyncify modes. See the [licence](https://github.com/microsoft/onnxruntime/blob/8d85527a010e294a26b274749f74294b2a32cec5/LICENSE) and [project notices](https://github.com/microsoft/onnxruntime/blob/8d85527a010e294a26b274749f74294b2a32cec5/ThirdPartyNotices.txt) for the ONNX Runtime revision listed in the web project. The directory contains no weights for the [Food-101 model](https://huggingface.co/onnx-community/swin-finetuned-food101-ONNX).
- Tesseract.js 7.0.0 and Tesseract.js Core 7.0.0. The directory `A/plate-projects/ocr/core/` contains six engine variants and the [Apache License 2.0](../android/app/src/main/assets/plate-projects/ocr/core/LICENSE). The [worker notice](../android/app/src/main/assets/plate-projects/ocr/worker.min.js.LICENSE.txt) names the browser version of buffer, ieee754, [regenerator-runtime](https://github.com/facebook/regenerator/blob/main/LICENSE) and [zlib.js](https://github.com/imaya/zlib.js).
- The [English OCR data](../android/app/src/main/assets/plate-projects/ocr/tessdata/eng.traineddata.gz.bin) comes from `4.0.0_best_int` in `@tesseract.js-data/eng` 1.0.0. The data is distributed under [Apache 2.0](onnx-tessdata/tessdata/LICENSE). The npm package metadata declares MIT. See the [archive and model comparison](onnx-tessdata/README.md).

**Keys.** The [web app](../android/app/src/main/assets/typing/index.html) uses Manrope and JetBrains Mono. Its build and descriptor include React and React DOM 19.2.3, React Router 7.18.7, lucide-react 0.562.0 and Recharts 2.15.4. The chart module contains code bearing Lodash identifiers. The [notices in the APK](../android/app/src/main/assets/typing/DEPENDENCY-LICENSES.md) cover the module dependencies, fonts, shadcn/ui components, Tailwind CSS 3.4.19 and tailwindcss-animate 1.0.7. The [inventory](typing/sources.json) links the notice texts to their sources.

## Android and build dependencies

The [app](../android/app/build.gradle.kts), [core](../android/core/build.gradle.kts) and [fm](../android/fm/build.gradle.kts) modules declare the following direct dependencies.

- AndroidX Compose BOM 2024.12.01 manages UI, UI Tooling Preview, Material 3 and Material Icons Extended versions.
- Activity Compose 1.9.3, Lifecycle Runtime Compose, ViewModel Compose and Process 2.8.7, Navigation Compose 2.8.5, Core KTX 1.15.0 and Core SplashScreen 1.0.1.
- Kotlin Coroutines Android and Core 1.9.0, Kotlin Serialization JSON 1.7.3 and Bouncy Castle `bcprov-jdk18on` 1.78.1.

The [build configuration](../android/build.gradle.kts) specifies Android Gradle Plugin 8.7.3 and Kotlin plugins 2.0.21. The [Gradle Wrapper](../android/gradle/wrapper/gradle-wrapper.properties) points to Gradle 8.11.1. The `gradle/wrapper/gradle-wrapper.jar` archive contains the Apache License 2.0 in `META-INF/LICENSE`. The headers in `gradlew` and `gradlew.bat` are preserved.

The core and file manager test suites use JUnit 4.13.2, Kotlin Test and Coroutines Test 1.9.0. These dependencies are separate from application libraries.

## External tools

Android WebView opens the embedded pages. The `mcc-side/bridge` directory contains integration scripts for [Termux](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent). Install Termux and its interpreter separately. References to external models and services in the interface do not imply that their files ship with the application.

## Web dependency archives

These direct archive links come from the `resolved` fields in the respective `package-lock.json` files. They identify the package revisions.

- [@huggingface/transformers 4.3.2](https://registry.npmjs.org/@huggingface/transformers/-/transformers-4.3.2.tgz)
- [onnxruntime-web 1.31.0-dev.20260914-8d85527a0](https://registry.npmjs.org/onnxruntime-web/-/onnxruntime-web-1.31.0-dev.20260914-8d85527a0.tgz)
- [tesseract.js 7.0.0](https://registry.npmjs.org/tesseract.js/-/tesseract.js-7.0.0.tgz)
- [tesseract.js-core 7.0.0](https://registry.npmjs.org/tesseract.js-core/-/tesseract.js-core-7.0.0.tgz)
- [@tesseract.js-data/eng 1.0.0](https://registry.npmjs.org/@tesseract.js-data/eng/-/eng-1.0.0.tgz)
- [lucide-react 0.562.0](https://registry.npmjs.org/lucide-react/-/lucide-react-0.562.0.tgz)
- [react-router 7.18.7](https://registry.npmjs.org/react-router/-/react-router-7.18.7.tgz)
- [recharts 2.15.4](https://registry.npmjs.org/recharts/-/recharts-2.15.4.tgz)
- [lodash 4.18.1](https://registry.npmjs.org/lodash/-/lodash-4.18.1.tgz)
- [zod 4.3.5](https://registry.npmjs.org/zod/-/zod-4.3.5.tgz)
- [zod 4.6.7](https://registry.npmjs.org/zod/-/zod-4.6.7.tgz)
- [react 19.2.3](https://registry.npmjs.org/react/-/react-19.2.3.tgz)
- [react-dom 19.2.3](https://registry.npmjs.org/react-dom/-/react-dom-19.2.3.tgz)
- [scheduler 0.27.0](https://registry.npmjs.org/scheduler/-/scheduler-0.27.0.tgz)
- [react 19.3.1](https://registry.npmjs.org/react/-/react-19.3.1.tgz)
- [react-dom 19.3.1](https://registry.npmjs.org/react-dom/-/react-dom-19.3.1.tgz)
- [scheduler 0.28.0](https://registry.npmjs.org/scheduler/-/scheduler-0.28.0.tgz)

## Bundled UI and recognition code

The Typing module includes shadcn/ui dialog and alert dialog components. See the [shadcn/ui MIT licence](ui-ocr-runtime/shadcn-ui-MIT.txt). The [runtime notices](ui-ocr-runtime/README.md) also cover base64-js in the OCR worker and HACL* in the Python runtime. The [OCR worker notices](ocr/worker/README.md) cover the bundled JavaScript dependencies. See the [native library inventory](ocr/native/README.md) for Leptonica and the image codecs.
