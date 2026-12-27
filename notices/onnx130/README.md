# ONNX Runtime 1.30.0 dependencies in Plate and Plate Core

Two packages from the [dependency list](../../web/plates/third-party.json) were checked against npm metadata and [Microsoft release v1.30.0](https://github.com/microsoft/onnxruntime/releases/tag/v1.30.0). The name, version and licence identifier for each package match across npm and the release manifest. Source links are pinned to commit [f2c39fe2](https://github.com/microsoft/onnxruntime/commit/f2c39fe2f838cf35ce7da92824f5a5e3ee6e88a7).

| Package | Version | Licence | Source manifest |
|---|---|---|---|
| [onnxruntime-node](https://registry.npmjs.org/onnxruntime-node/1.30.0) | 1.30.0 | MIT | [js/node/package.json](https://github.com/microsoft/onnxruntime/blob/f2c39fe2f838cf35ce7da92824f5a5e3ee6e88a7/js/node/package.json) |
| [onnxruntime-common](https://registry.npmjs.org/onnxruntime-common/1.30.0) | 1.30.0 | MIT | [js/common/package.json](https://github.com/microsoft/onnxruntime/blob/f2c39fe2f838cf35ce7da92824f5a5e3ee6e88a7/js/common/package.json) |

## Texts and verification

The [MIT licence](../onnx-tessdata/onnxruntime/LICENSE) and [third-party notices](../onnx-tessdata/onnxruntime/ThirdPartyNotices.txt) are stored nearby. Their Git object IDs match [LICENSE](https://github.com/microsoft/onnxruntime/blob/f2c39fe2f838cf35ce7da92824f5a5e3ee6e88a7/LICENSE) and [ThirdPartyNotices.txt](https://github.com/microsoft/onnxruntime/blob/f2c39fe2f838cf35ce7da92824f5a5e3ee6e88a7/ThirdPartyNotices.txt) from this release.

The [Plate](../../web/plates/plate/package-lock.json) and [Plate Core](../../web/plates/core/package-lock.json) tables show a dependency path from `@huggingface/transformers` 4.3.2 through `onnxruntime-node` to `onnxruntime-common`. The archive URLs and `integrity` values for both packages match npm. The nested `onnxruntime-common` revision used by `onnxruntime-web` is documented [separately](../onnx-tessdata/README.md).

The [inventory](sources.json) records URLs, versions, Git object IDs and SHA-256 digests. The npm metadata retrieved for these versions had no `gitHead` value. The source mapping uses the release tag and package manifests. This check covered neither the contents of the npm archives nor the presence of native libraries in the final build.
