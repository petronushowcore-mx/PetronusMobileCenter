# Third-party components

The [index](third-party.json) lists 459 packages from the build environment, including development tools. See the [main lockfile](core/package-lock.json) for versions and integrity hashes. The index covers more packages than the resulting JavaScript bundles. Files in [notices](notices/) preserve the original notices. Each filename is its SHA-256 digest plus the file extension. Identical texts share a file.

Local licence texts or notices are available for 427 entries. The 32 entries with an empty `files` field use the package metadata declaration. See also the [index of upstream materials](../../THIRD_PARTY.md) for these entries. Other platforms and versions may have different dependencies.

| Component | Version | Declared licence |
|---|---|---|
| `@fontsource-variable/manrope` | 5.3.0 | [OFL-1.1](notices/d826ab6583b12c26807d8716a545bdbbb672df04f48608a364ba9efdbe501c30.txt) |
| `@fontsource-variable/unbounded` | 5.3.0 | [OFL-1.1](notices/48a780bc857729859e54d1e691b05792894a26634edc1c4b5dbeabffe6941758.txt) |
| `@huggingface/transformers` | 4.3.2 | [Apache-2.0](notices/cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30.txt) |
| `@tesseract.js-data/eng` | 1.0.0 | MIT in npm metadata. [Apache 2.0 for the English data](../../notices/onnx-tessdata/tessdata/LICENSE) |
| `@vitejs/plugin-react` | 5.1.2 | [MIT](notices/29b68325fe026047d13e187b44c33b2acacf7dc647dec4583702e59f235e13b5.txt) |
| `lucide-react` | 0.562.0 | [ISC](notices/3c57143f22dac950efebf84002e360bba5458c7b90fe583b0667aaaef1a7256e.txt) |
| `onnxruntime-common` | 1.30.0 | MIT |
| `onnxruntime-node` | 1.30.0 | MIT |
| `onnxruntime-web` | 1.31.0-dev.20260914-8d85527a0 | MIT |
| `onnxruntime-common` | 1.31.0-dev.20260911-2a43ec07e | MIT |
| `react` | 19.2.3 | [MIT](notices/da6d3703ed11cbe42bd212c725957c98da23cbff1998c05fa4b3d976d1a58e93.txt) |
| `react-dom` | 19.2.3 | [MIT](notices/da6d3703ed11cbe42bd212c725957c98da23cbff1998c05fa4b3d976d1a58e93.txt) |
| `scheduler` | 0.27.0 | [MIT](notices/da6d3703ed11cbe42bd212c725957c98da23cbff1998c05fa4b3d976d1a58e93.txt) |
| `tesseract.js` | 7.0.0 | [Apache-2.0](notices/b40930bbcf80744c86c46a12bc9da056641d722716c378f5659b9e555ef833e1.txt) |
| `tesseract.js-core` | 7.0.0 | [Apache-2.0](notices/c6596eb7be8581c18be736c846fb9173b69eccf6ef94c5135893ec56bd92ba08.txt) |
| `typescript` | 5.9.3 | [Apache-2.0](notices/a7d00bfd54525bc694b6e32f64c7ebcf5e6b7ae3657be5cc12767bce74654a47.txt) |
| `vite` | 7.3.8 | [MIT](notices/a77a1c089806b39ad339535bdf3677f636c91d96693e8ad7b11fe733f650ea64.txt) |

## ONNX Runtime

The web and common modules state “Copyright (c) Microsoft Corporation. All rights reserved.” and “Licensed under the MIT License.” The local packages include no separate ONNX Runtime licence files. The [Microsoft MIT text](notices/c2cfccb812fe482101a8f04597dfc5a9991a6b2748266c47ac91b6a5aae15383.txt) comes from the Node.js type definitions. For this revision see the [ONNX Runtime licence](https://github.com/microsoft/onnxruntime/blob/8d85527a010e294a26b274749f74294b2a32cec5/LICENSE) and [third-party notices](https://github.com/microsoft/onnxruntime/blob/8d85527a010e294a26b274749f74294b2a32cec5/ThirdPartyNotices.txt). The [saved copies](../../notices/onnx-tessdata/README.md) cover both revisions in the table.

## OCR and fonts

Tesseract.js includes a [worker notice](notices/45f54171aeaa1d10c0c1a66f374b7bba1f02472b1487fbe892eec04f840002ac.txt) and a [library notice](notices/cdf963ced7d25a0f98901a547647b4d6e2dbe0197fd78c87a059a87b0e542fe2.txt). The English OCR data in `4.0.0_best_int` is distributed under Apache 2.0. The npm package metadata declares MIT. The [data sources and comparison](../../notices/onnx-tessdata/README.md) identify the archive and its upstream model.

Manrope — The Manrope Project Authors, 2019. Unbounded — The Unbounded Project Authors, 2022. Both SIL Open Font License texts appear in the table.

On first use the food classifier requests the [Food-101 model](https://huggingface.co/onnx-community/swin-finetuned-food101-ONNX/tree/e5e50bfc6425aa546f3b4421ca8bd79d0dd610b8). The distribution excludes model weights. Android WebView allows only local assets for both pages, so the weights cannot be downloaded there. Dependency information applies to third-party components. The app has its own licence.
