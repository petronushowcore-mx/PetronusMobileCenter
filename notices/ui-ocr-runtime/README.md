# UI components, OCR worker and Python runtime

The [source inventory](sources.json) identifies the files, upstream revisions and licence texts. Paths in the inventory start at the project root unless marked as archive members or notice filenames.

## shadcn/ui

The UI components in [Plate](../../web/plates/plate/src/components/ui/), [Plate Core](../../web/plates/core/src/components/ui/) and [Typing](../../web/modules/typing/src/components/ui/) use [shadcn/ui](https://github.com/shadcn-ui/ui) under its [MIT licence](shadcn-ui-MIT.txt). The same notice covers the matching mobile hook and class name helper in each project.

All three directories contain the same 53 component files. The [New York registry](https://github.com/shadcn-ui/ui/tree/86d9b00084affa7010e6c7c7bd410ec62525caac/apps/v4/registry/new-york-v4/ui) provides a source reference. In each directory, 27 components match the referenced files byte for byte. The other components adapt import paths, omit the client directive or use the Group and Separator API for resizable panels. The inventory records each difference. The comparison identifies a matching source revision without assuming which installer was used.

## base64-js

The [Plate Core OCR worker](../../android/app/src/main/assets/plate-projects/ocr/worker.min.js) includes [base64-js 1.5.1](https://github.com/beatgammit/base64-js/tree/v1.5.1) under its [MIT licence](base64-js-1.5.1-MIT.txt). The worker matches the file in the [Tesseract.js 7.0.0 package](https://registry.npmjs.org/tesseract.js/-/tesseract.js-7.0.0.tgz). The source map from that package maps worker code to base64-js. The embedded source matches the package entry point for version 1.5.1 byte for byte.

## HACL* and KaRaMeL

The [Pyodide runtime](../../android/app/src/main/assets/projects/runtime/pyodide.asm.wasm) contains the source path for Hacl_Hash_SHA3.c. The [runtime package list](../../android/app/src/main/assets/projects/runtime/pyodide-lock.json) identifies Pyodide 0.27.7 and CPython 3.12.7. See also the [runtime inventory](../runtime/index.json).

The [CPython source](https://raw.githubusercontent.com/python/cpython/v3.12.7/Modules/_hacl/Hacl_Hash_SHA3.c) and the [generated HACL* source](https://raw.githubusercontent.com/hacl-star/hacl-star/bb3d0dc8d9d15a5cd51094d5b69e70aa09005ff0/dist/gcc-compatible/Hacl_Hash_SHA3.c) are identical. The [MIT notice](HACL-MIT.txt) preserves the complete licence header from that file. The [HACL* project](https://raw.githubusercontent.com/hacl-star/hacl-star/bb3d0dc8d9d15a5cd51094d5b69e70aa09005ff0/README.md) also distributes its generated C code under MIT.

CPython includes support headers from KaRaMeL alongside the generated files. The [header notice](KaRaMeL-NOTICE.txt) and [Apache License 2.0](HACL-Apache-2.0.txt) cover those headers. The [CPython import script](https://raw.githubusercontent.com/python/cpython/v3.12.7/Modules/_hacl/refresh.sh) records the upstream revision and the changes to the support headers, including local include paths and trimmed definitions. The source path in the binary identifies SHA-3. It does not identify every linked routine.
