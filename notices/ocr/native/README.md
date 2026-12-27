# Native libraries in Tesseract.js Core

The Android app includes six WebAssembly builds of [Tesseract.js Core 7.0.0](https://github.com/naptha/tesseract.js-core/tree/v7.0.0). Each JavaScript wrapper matches its upstream file. Each embedded WebAssembly payload also matches the corresponding standalone module. See the [package licence](../ocr/Tesseract.js-core-LICENSE.txt) and the [source inventory](sources.json).

This software is based in part on the work of the Independent JPEG Group.

## Libraries and notices

The [build script](https://github.com/naptha/tesseract.js-core/blob/acffef2b66eb44a31df297e11d905f4b39001068/build.sh) builds the nine projects below. The [submodule list](https://github.com/naptha/tesseract.js-core/tree/acffef2b66eb44a31df297e11d905f4b39001068/third_party) identifies the source revisions. The version column uses the numbers declared at those revisions.

| Library | Source version | Copyright and licence information |
| --- | --- | --- |
| Tesseract, Balearica fork | 5.3.0 | [Apache License 2.0](Tesseract-LICENSE.txt) |
| Leptonica | 1.83.0 | [Leptonica licence](Leptonica-LICENSE.txt) |
| GIFLIB | 5.1.4 | [COPYING](GIFLIB-COPYING.txt) |
| Independent JPEG Group libjpeg | 9a | [Original README including Legal Issues](libjpeg-README.txt) |
| libpng | 1.6.38.git | [PNG reference library licence](libpng-LICENSE.txt) |
| LibTIFF | 4.3.0 | [Copyright and permission notice](LibTIFF-COPYRIGHT.txt) |
| libwebp | 1.2.2 | [COPYING](libwebp-COPYING.txt), [patent grant](libwebp-PATENTS.txt), [authors](libwebp-AUTHORS.txt) |
| OpenLibm | 0.8.0 | [Licences for the constituent parts](OpenLibm-LICENSE.md) |
| zlib | 1.2.12 | [Original README with copyright notice](zlib-README.txt) |

The Tesseract fork declares 5.3.0 in its VERSION file. The build [uses a Git description when available](https://github.com/Balearica/tesseract/blob/2a9c1c49c360462733c386d2a44fcd22c4e21411/CMakeLists.txt#L55-L69). All six modules carry the description `5.1.0-288-g2a9c1`. Its suffix matches the start of the selected commit. The build also embeds the fork's [PDF font](https://github.com/Balearica/tesseract/blob/2a9c1c49c360462733c386d2a44fcd22c4e21411/tessdata/pdf.ttf). The same font bytes appear in the initial data of every module.

## What the build includes

The [link settings](https://github.com/Balearica/tesseract/blob/2a9c1c49c360462733c386d2a44fcd22c4e21411/CMakeLists.txt#L1169-L1197) include OpenLibm, both TIFF archives and the WebP, WebP decoder and WebP demux archives. The source inventory records which diagnostic strings occur in the six payloads. Without a link map, the individual archive members retained by the linker remain unknown.

The [Leptonica configuration](https://github.com/naptha/tesseract.js-core/blob/acffef2b66eb44a31df297e11d905f4b39001068/build-scripts/build-leptonica.sh#L12-L25) disables JPEG 2000 support. The build lists no OpenJPEG input. Leptonica provides [stub functions](https://github.com/DanBloomberg/leptonica/blob/4af068b56a9674da915debea4ed7e1b9885b17e8/src/jp2kiostub.c#L42-L98) for this configuration, so the JPEG 2000 function names can still appear in the modules.

## Compiler runtime notices

The [Docker build recipe](https://github.com/naptha/tesseract.js-core/blob/acffef2b66eb44a31df297e11d905f4b39001068/build-with-docker.sh#L5-L13) selects Emscripten 4.0.15. The exact runtime objects retained in the distributed files are unknown. The following notices accompany that SDK.

- [Emscripten and Node.js portions](Emscripten-LICENSE.txt) and [Emscripten authors](https://github.com/emscripten-core/emscripten/blob/09f52557f0d48b65b8c724853ed8f4e8bf80e669/AUTHORS)
- [musl libc](musl-COPYRIGHT.txt)
- [libc++](libcxx-LICENSE.txt), [libc++abi](libcxxabi-LICENSE.txt) and [compiler-rt](compiler-rt-LICENSE.txt)
