# Plate and Plate Core for PetronusOperationalCentre

The [Plate](plate/) and [Plate Core](core/) pages use React and Vite. Both builds share dependencies. Follow these instructions to reproduce Android’s `assets/plate-projects/` directory. The [manifest](web-inputs.json) records SHA-256 digests for source files, fonts, both `dist` directories and the merged assets. See the [third-party components](THIRD_PARTY.md) for OCR libraries, fonts and ONNX Runtime.

## Preparation

Run the commands from this directory in a clean environment with no `NODE_PATH` or neighbouring dependency installations. To reproduce the reference build, use Linux x64 and Node.js 24.12.0. The [shared lockfile](core/package-lock.json) pins TypeScript 5.9.3 and Vite 7.3.8. The lockfile in `plate` is for standalone use. The combined build uses the one in `core`.

Choose a short path outside the source tree for a fresh working directory. Its parent must exist. Use exact names and case, with no symlinks or redirects.

```sh
node bundle.mjs sources
node bundle.mjs init ../build-plates
```

The first command checks source names and SHA-256 digests. The second creates a working directory and copies `package.json` and `package-lock.json`. The next command installs dependencies there. It contacts the npm registry if the cache is incomplete.

```sh
npm ci --prefix ../build-plates --include=dev --include=optional --ignore-scripts --no-audit --no-fund
```

For an offline build, skip installation and copy a previously verified dependency tree from the same platform and lockfile into `../build-plates/node_modules`. Include the platform packages for Rollup and esbuild. Do not link to external directories.

## Build and verification

```sh
node bundle.mjs stage ../build-plates
node bundle.mjs build ../build-plates
node bundle.mjs verify ../build-plates
```

1. `stage` checks required dependency versions, restores OCR assets from npm packages and prepares both projects in `web/projects`. Each gets a local copy of the fonts. The script checks SHA-256 digests against the manifest.
2. `build` runs `tsc -b` and `vite build` for each page.
3. `verify` compares all output names, sizes and SHA-256 digests. During merging it renames `index.html` to `plate.html` or `core.html` and appends `.bin` to each `.gz` filename without changing the contents. Paths may overlap only when their bytes match.

On success, the verified assets appear in `../build-plates/plate-projects`. These commands verify web assets only. Building the APK requires the Android project. They do not launch the app or test its screens. Use a new working directory to repeat the build.

## Diary and export checks

After verification, run the diary tests and the two sets of export tests in the staged projects. The second Node.js command checks replacement and recovery when writing files. Vitest uses the separate TypeScript test configuration.

```sh
cd ../build-plates/web/projects/plate
node --test tests/diary.test.mjs
cd ../core
node --test scripts/write-reports.test.mjs
node ../../../node_modules/vitest/vitest.mjs run --maxWorkers=2
```
