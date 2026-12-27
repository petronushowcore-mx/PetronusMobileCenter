# Upstream notices for ONNX Runtime and OCR language data

Local links point to the saved licence texts. GitHub links identify specific revisions. The [source inventory](sources.json) lists byte counts, SHA-256 digests and Git object IDs for verification.

## ONNX Runtime

The [MIT licence](onnxruntime/LICENSE) and [third-party notices](onnxruntime/ThirdPartyNotices.txt) are identical in the two project revisions. This directory contains one complete copy of each file.

| Package | Source revision | Licence | Notices |
|---|---|---|---|
| `onnxruntime-web` 1.31.0-dev.20260914-8d85527a0 | [8d85527a0](https://github.com/microsoft/onnxruntime/blob/8d85527a010e294a26b274749f74294b2a32cec5/js/web/lib/index.ts) | [LICENSE](https://github.com/microsoft/onnxruntime/blob/8d85527a010e294a26b274749f74294b2a32cec5/LICENSE) | [ThirdPartyNotices.txt](https://github.com/microsoft/onnxruntime/blob/8d85527a010e294a26b274749f74294b2a32cec5/ThirdPartyNotices.txt) |
| Nested `onnxruntime-common` 1.31.0-dev.20260911-2a43ec07e | [2a43ec07e](https://github.com/microsoft/onnxruntime/blob/2a43ec07e67df9263c7c56c15da76cc7f74d7b32/js/common/lib/index.ts) | [LICENSE](https://github.com/microsoft/onnxruntime/blob/2a43ec07e67df9263c7c56c15da76cc7f74d7b32/LICENSE) | [ThirdPartyNotices.txt](https://github.com/microsoft/onnxruntime/blob/2a43ec07e67df9263c7c56c15da76cc7f74d7b32/ThirdPartyNotices.txt) |

The package `__commit.txt` files identify the revisions. Each `lib/index.ts` matches its GitHub source byte for byte. The notices cover the full ONNX Runtime project. A listing alone cannot establish that a component is present in any specific WebAssembly build.

## Tesseract language data

The [Apache 2.0 licence](tessdata/LICENSE) reproduces the [root LICENSE from naptha/tessdata](https://github.com/naptha/tessdata/blob/806cd9adc8c6e8abc11c782db1818c990576bebc/LICENSE). This revision includes the exact English archive from `4.0.0_best_int`. The [provider documentation](https://github.com/naptha/tessdata/blob/806cd9adc8c6e8abc11c782db1818c990576bebc/README.md#L5-L11) identifies this variant as the integer version of Tessdata Best. The [package section](https://github.com/naptha/tessdata/blob/806cd9adc8c6e8abc11c782db1818c990576bebc/README.md#L37-L38) links the data to the npm distribution.

| Language | Package | Data repository file | gzip size |
|---|---|---|---:|
| English | `@tesseract.js-data/eng` 1.0.0 | [eng.traineddata.gz](https://github.com/naptha/tessdata/blob/806cd9adc8c6e8abc11c782db1818c990576bebc/4.0.0_best_int/eng.traineddata.gz) | 2,952,873 bytes |

The byte count and Git object ID calculated from the original gzip bytes match the source. Android packaging appends `.bin` without changing the contents. This directory contains no duplicate of the language archive.

The English OCR data in `4.0.0_best_int`, including the dictionaries, is distributed under [Apache 2.0](tessdata/LICENSE). This follows the licence in the data repository and the upstream declaration for `tessdata_best`. MIT is the licence declared in the metadata for the npm package `@tesseract.js-data/eng` 1.0.0.

### Original trained model

Both the [commit that added the integer models](https://github.com/naptha/tessdata/commit/b86746569320a6103cea84cc2b8d9ee74f0f45d3) and the [distribution revision](https://github.com/naptha/tessdata/tree/806cd9adc8c6e8abc11c782db1818c990576bebc/tesseract-ocr) pin the `tessdata_best` submodule to `e9f15884bc503cf905c8a1dbbc9cb14458152628`. The [upstream README](https://github.com/tesseract-ocr/tessdata_best/blob/e9f15884bc503cf905c8a1dbbc9cb14458152628/README.md#L11-L12) identifies all data in that set as Apache 2.0. The full [submodule LICENSE](https://github.com/tesseract-ocr/tessdata_best/blob/e9f15884bc503cf905c8a1dbbc9cb14458152628/LICENSE) matches the first 10,173 bytes of the [included file](tessdata/LICENSE), which continues with the licence appendix.

The [English model](https://github.com/tesseract-ocr/tessdata_best/blob/e9f15884bc503cf905c8a1dbbc9cb14458152628/eng.traineddata) from that submodule was compared with the decompressed app file. Six [components numbered 18–23](https://github.com/tesseract-ocr/tesseract/blob/5.3.2/src/ccutil/tessdatamanager.h) match byte for byte, including dictionaries and version information. Only component 17, the LSTM network, differs. See `language_data[].comparison` in the [inventory](sources.json) for component sizes and SHA-256 digests.

The [preparation script](https://github.com/naptha/tessdata/blob/b86746569320a6103cea84cc2b8d9ee74f0f45d3/gzip-integerize-traineddata.sh#L7-L16) accepts a source directory and calls `combine_tessdata -c`. In [Tesseract 5.3.2](https://github.com/tesseract-ocr/tesseract/blob/5.3.2/src/training/combine_tessdata.cpp#L201-L222), that operation replaces the LSTM component. Version 5.3.2 illustrates the format. The actual converter version and arguments used for the distributed file are unknown. The comparison identifies which parts of the model changed. It cannot establish the exact conversion history.
