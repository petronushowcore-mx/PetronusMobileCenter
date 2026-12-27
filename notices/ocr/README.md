# Fonts and recognition in PetronusOperationalCentre 55

The [asset inventory](assets.json) lists 84 Android files. Each entry records its path relative to `app/src/main/assets/`, size, SHA-256, package version and path within the package. Each asset matches the corresponding package file. These notices cover the listed components.

The [native library list](native/README.md) covers the six Tesseract.js Core builds. The [OCR worker licences](worker/README.md) cover the bundled libraries, webpack runtime and the ArrayBuffer conversion helper.

## Manrope and Unbounded

| Family and variant | Source | Used in | Licence text |
|---|---|---|---|
| Manrope, static weights | `@fontsource/manrope` 5.3.0 | Keys, 50 files | [OFL 1.1](fonts/Manrope-OFL.txt) |
| Manrope, variable weight | `@fontsource-variable/manrope` 5.3.0 | Digital Plate, 6 files. Plate and Plate Core share 5 files | [OFL 1.1](fonts/Manrope-OFL.txt) |
| Unbounded, variable weight | `@fontsource-variable/unbounded` 5.3.0 | Digital Plate, 5 files. Plate and Plate Core share 4 files | [OFL 1.1](fonts/Unbounded-OFL.txt) |

Manrope credits The Manrope Project Authors, 2019. Both Manrope packages contain the same licence text. Unbounded credits The Unbounded Project Authors, 2022. The three packages account for 70 file matches and 61 distinct file contents.

## Reading text from photos

OCR uses [Tesseract.js 7.0.0](ocr/Tesseract.js-LICENSE.txt) and [Tesseract.js Core 7.0.0](ocr/Tesseract.js-core-LICENSE.txt). Both links point to the Apache License 2.0 texts in the respective packages.

- The [worker.min.js notices](ocr/worker.min.js.LICENSE.txt) list buffer, ieee754, regenerator-runtime and zlib.js. Android includes the same file.
- The [tesseract.min.js notice](ocr/tesseract.min.js.LICENSE.txt) comes from the library distribution. The Android web bundle includes the library code.

### English language data

Tesseract uses data from the `4.0.0_best_int` directory of `@tesseract.js-data/eng` 1.0.0. Android packaging adds `.bin` to the filename and preserves the gzip bytes. The [data inventory](ocr/language-data.json) records the `synth20170629` version marker, filenames and SHA-256 digests before and after decompression.

The English OCR data, including its dictionaries, is distributed under [Apache 2.0](../onnx-tessdata/tessdata/LICENSE). The npm package metadata declares MIT. See the [archive and model comparison](../onnx-tessdata/README.md) for the original sources and the changes to the neural network.

## Food recognition

The classifier worker uses [Transformers.js 4.3.2](recognition/Transformers.js-LICENSE.txt) and two ONNX Runtime components. The Transformers.js Apache 2.0 licence is included. The [Android worker `foodClassifier.worker-C8R6j2BI.js`](../../android/app/src/main/assets/plate-projects/assets/foodClassifier.worker-C8R6j2BI.js) contains both ONNX Runtime versions in the table.

| Component | Version | Source revision | Original notice |
|---|---|---|---|
| ONNX Runtime Web | `1.31.0-dev.20260914-8d85527a0` | `8d85527a010e294a26b274749f74294b2a32cec5` | [Distribution header](recognition/ONNX-Runtime-Web-HEADER.txt) |
| ONNX Runtime Common nested in Web | `1.31.0-dev.20260911-2a43ec07e` | `2a43ec07e67df9263c7c56c15da76cc7f74d7b32` | [Library header](recognition/ONNX-Runtime-Common-HEADER.txt) |

The WebAssembly files and JavaScript modules for `ort-wasm-simd-threaded` and `ort-wasm-simd-threaded.asyncify` match four files in the Web package. Both saved headers identify Microsoft Corporation and the MIT licence. See the [full ONNX Runtime MIT licence](../onnx-tessdata/onnxruntime/LICENSE) and [third-party notices](../onnx-tessdata/onnxruntime/ThirdPartyNotices.txt) for both revisions.

The distribution excludes Food-101 weights. Android WebView does not download them for either Plate page. See the [component overview](../../web/plates/THIRD_PARTY.md) for model details.
