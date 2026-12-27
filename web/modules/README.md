# PetronusOperationalCentre web modules

Keys and Digital Plate run locally in Android WebView. Building the web interfaces requires no device, user data, recognition server or keys. Integrations depend on the corresponding Android interfaces. Both modules use English for their interface and input.

## Rebuild

Use a clean copy of this directory with the original file bytes and LF endings. Install Node.js 24.x, npm and Python 3.11 or later. Use the same architecture for Node.js and all platform-specific dependencies. Both projects pin TypeScript 5.9.3. Keys uses Vite 7.3.0 and Digital Plate uses Vite 7.3.8.

On Windows, replace both `python3` commands with `py -3`. If the npm cache contains both lockfiles’ dependencies for your platform, run these commands from this directory.

```sh
cd typing
npm ci --offline --ignore-scripts --no-audit --no-fund
npm run build
cd ..
python3 prepare-mobile.py typing
cd digital-plate
npm ci --offline --ignore-scripts --no-audit --no-fund
npm run build
cd ..
python3 prepare-mobile.py digital-plate
```

The first cache fill needs registry access. Run both `npm ci` commands without `--offline` to populate the cache. Include the optional platform packages for esbuild and Rollup. This distribution covers the web build. It excludes the Electron desktop shell, its installer and its testing environment.

## Verify Android assets

The [manifest](web-dist.json) records relative paths, byte counts and SHA-256 digests of sources, web builds and Android outputs. The [preparation script](prepare-mobile.py) reads the manifest and the existing `dist`. It stops on a mismatch and identifies the files to check.

| Project | Files in dist | Files in mobile-dist | Android directory |
| --- | ---: | ---: | --- |
| Keys | 73 | 76 | `app/src/main/assets/typing/` |
| Digital Plate | 18 | 18 | `app/src/main/assets/digital-plate/` |

For Keys, the script adds keyboard and export handlers from [mobile.js](typing/mobile/mobile.js), styles from [mobile.css](typing/mobile/mobile.css) and an input field. It copies [the dependency notices](typing/mobile/DEPENDENCY-LICENSES.md) into the same directory as the mobile entry page. It redirects the desktop export call to the app adapter. Each replacement must match exactly once. Digital Plate files pass through unchanged.

On success the script creates `mobile-dist` next to `dist`, reads the new files back and checks them against the Android reference. It refuses to overwrite an existing directory. Start with a clean copy for a repeat build. You can compare the output to the app directory. The script leaves the output in `mobile-dist`.

## Credits and dependencies

See the [licences and package index](licenses/README.md), [Keys credits](typing/CREDITS.md) and [Digital Plate credits](digital-plate/CREDITS.md). Both Android web modules include `DEPENDENCY-LICENSES.md`. The unmodified salad photo in `digital-plate/public/sample-caesar.jpg` is by TELLURIDE 749, from [Wikimedia Commons](https://commons.wikimedia.org/wiki/File:Caesar-salad.jpg), licensed under [CC BY-SA 3.0](https://creativecommons.org/licenses/by-sa/3.0/).

## Read saved typing sessions

Use Python 3.11 or later to inspect a previous JSON or CSV export without changing your practice history. The filename can be changed. JSON retains the full state and CSV contains one row per session.

```sh
python read-export.py path/to/export.json
python read-export.py path/to/export.csv
```

Run the bundled tests from either module directory after installing dependencies with `npm ci`.

```sh
npx --no-install vitest run --maxWorkers=2
```
