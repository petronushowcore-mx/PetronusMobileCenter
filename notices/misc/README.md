# Upstream notices for web dependencies

This directory collects licence files and attribution excerpts for ten npm package versions. For **guid-typescript** and **dlv**, only licence declarations are available. The listed sources yielded no full licence text for these two packages. Questions about author notices remain open in the [guid-typescript](https://github.com/snico-dev/guid-typescript/issues/31) and [dlv](https://github.com/developit/dlv/issues/41) repositories.

`dlv` is part of the Tailwind CSS toolchain for Keys, Plate and Plate Core. ONNX Runtime Web declares `guid-typescript` as a dependency. Both Plate classifier workers use the WebGPU variant. Among the source maps shipped via npm, All and WebGL list `guid-typescript/dist/guid.js`. The `ort.webgpu.bundle.min.mjs` map omits it. A lockfile entry alone cannot establish whether the app contains the code.

The module lists for the three reference Keys JavaScript files and five chunks from the two Plate builds had no entries for `dlv` or `guid-typescript`. The WebGPU source map covers the library build only. Check the composition again after changing dependencies or build settings.

## Application dependencies

| Package | Declared licence | Documents and provenance |
| --- | --- | --- |
| victory-vendor 36.9.2 | MIT AND ISC | [Package README](texts/victory-vendor-readme.txt), [Victory licence](texts/victory.txt) at tag v36.9.2 and the 13 notices below. |
| tr46 0.0.3 | MIT | [Author and licence](texts/tr46-package.txt) in the package. The [first LICENSE.md](texts/tr46.txt) was added on 2 August 2016, after publication on 20 January 2016. The two package.json files match byte for byte. |
| guid-typescript 1.0.9 | ISC | The [package.json fields](texts/guid-typescript.txt) match the [npm metadata](https://registry.npmjs.org/guid-typescript/1.0.9) for author nicolas and licence. The commit referenced by npm could not be retrieved. The [available revision](https://github.com/snico-dev/guid-typescript/blob/f110c1f42b5c784511e322531e97928c2d8ffb1c/package.json) lists version 1.0.8. |

### Inside victory-vendor

All files below come from `package/lib-vendor` in the victory-vendor 36.9.2 archive. Each library has its own copy, even when the texts match.

- [d3-array](texts/victory-vendor/d3-array.txt)
- [d3-color](texts/victory-vendor/d3-color.txt)
- [d3-ease](texts/victory-vendor/d3-ease.txt)
- [d3-format](texts/victory-vendor/d3-format.txt)
- [d3-interpolate](texts/victory-vendor/d3-interpolate.txt)
- [d3-path](texts/victory-vendor/d3-path.txt)
- [d3-scale](texts/victory-vendor/d3-scale.txt)
- [d3-shape](texts/victory-vendor/d3-shape.txt)
- [d3-time](texts/victory-vendor/d3-time.txt)
- [d3-time-format](texts/victory-vendor/d3-time-format.txt)
- [d3-timer](texts/victory-vendor/d3-timer.txt)
- [d3-voronoi](texts/victory-vendor/d3-voronoi.txt)
- [internmap](texts/victory-vendor/internmap.txt)

## Development dependencies

| Package | Declared licence | Documents and provenance |
| --- | --- | --- |
| @esbuild/win32-x64 0.27.2 | MIT | [esbuild licence](texts/esbuild.txt) and [separate xxhash notice](texts/esbuild-xxhash.txt) from the same commit. |
| @humanfs/types 0.15.0 | Apache-2.0 | [README section](texts/humanfs-types-readme.txt). The types directory has no separate licence file. The [Apache 2.0 text](texts/humanfs-apache.txt) comes from packages/core/LICENSE in the same humanfs revision. |
| dlv 1.1.3 | MIT | [Author details for Jason Miller](texts/dlv-package.txt) and [developer link from the README](texts/dlv.txt). |
| esrecurse 4.3.0 | BSD-2-Clause | [esrecurse.js header](texts/esrecurse-header.txt) and [README section](texts/esrecurse.txt). |
| imurmurhash 0.1.4 | MIT | [README notice](texts/imurmurhash.txt) and [LICENSE](texts/imurmurhash-license.txt) from tag 0.1.4. |
| keyv 4.5.4 | MIT | [README notice](texts/keyv-readme.txt) and [LICENSE](texts/keyv.txt) from the release commit. The README and package.json files match across the archive and repository. |
| natural-compare 1.4.0 | MIT | [Lauri Rooden’s notice in the archive](texts/natural-compare.txt). A [separate LICENSE](texts/natural-compare-later.txt) appeared in the same repository in 2024. The repository names the package natural-compare-lite. |

### The dlv licence link

For version 1.1.3, [package.json](https://github.com/developit/dlv/blob/e636db817a96e4ca4710b407163fb992748b3b80/package.json) and the [README](https://github.com/developit/dlv/blob/e636db817a96e4ca4710b407163fb992748b3b80/README.md) match the files in the npm archive. The MIT link in the README points to the [author’s generator](https://github.com/developit/oss.ninja/blob/92643be13a90935a93b0c51e4ebf54e24371de1e/README.md). The [generator code](https://github.com/developit/oss.ninja/blob/92643be13a90935a93b0c51e4ebf54e24371de1e/src/routes/license/index.js) takes the year from the current date and the name from the GitHub profile. That link cannot verify the text shown on release day. This directory preserves the MIT declaration and details from the package itself.

## Verifying provenance

The [inventory](index.json) records npm links, versions, Git object IDs and SHA-256 digests of the texts. The `uses` field lists projects with matching `integrity` values in package-lock.json. For all ten archives, SHA-512 matches `integrity` in the listed lockfiles. Development dependency status follows the Plate package inventory. This classification alone cannot determine what code ships in a build.

1. Check all local files against [SHA256SUMS](SHA256SUMS) in this directory with `sha256sum -c SHA256SUMS`. Preserve original line endings.
2. Verify each npm archive’s SHA-512 in `integrity` format. Extract `archivePath`. If `start` and `endExclusive` are present, first compare the original file’s SHA-256 to `sourceSha256`. Then take the zero-based byte range from `start` inclusive to `endExclusive` exclusive.
3. For `guid-typescript` 1.0.9, `package/package.json` in the archive matches the entire installed copy. The [excerpt](texts/guid-typescript.txt) preserves bytes 351–395 inclusive. The other three files in the archive are the README, JavaScript implementation and type declaration. There is no separate licence file.
4. For GitHub files use the commit-specific `url` and `gitBlob` identifier. The `gitHead` field reproduces npm metadata. The `source` field describes the established link to the commit. Later tr46 and natural-compare texts are documented separately in `supplement`.
