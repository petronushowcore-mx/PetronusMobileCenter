# Web interface component licences

This table lists 17 packages shared by the two web module collections. Each entry identifies the exact npm version and a local copy of the authors’ notice. Packages from the same repository share one file. For `@radix-ui/react-context`, this table covers only version 1.1.2.

| Package | npm version | Licence text |
| --- | --- | --- |
| `@radix-ui/number` | [1.1.1](https://registry.npmjs.org/@radix-ui%2fnumber/1.1.1) | [MIT](texts/radix-ui-LICENSE.txt) |
| `@radix-ui/react-compose-refs` | [1.1.2](https://registry.npmjs.org/@radix-ui%2freact-compose-refs/1.1.2) | [MIT](texts/radix-ui-LICENSE.txt) |
| `@radix-ui/react-context` | [1.1.2](https://registry.npmjs.org/@radix-ui%2freact-context/1.1.2) | [MIT](texts/radix-ui-LICENSE.txt) |
| `@radix-ui/react-direction` | [1.1.1](https://registry.npmjs.org/@radix-ui%2freact-direction/1.1.1) | [MIT](texts/radix-ui-LICENSE.txt) |
| `@radix-ui/react-id` | [1.1.1](https://registry.npmjs.org/@radix-ui%2freact-id/1.1.1) | [MIT](texts/radix-ui-LICENSE.txt) |
| `@radix-ui/react-use-callback-ref` | [1.1.1](https://registry.npmjs.org/@radix-ui%2freact-use-callback-ref/1.1.1) | [MIT](texts/radix-ui-LICENSE.txt) |
| `@radix-ui/react-use-escape-keydown` | [1.1.1](https://registry.npmjs.org/@radix-ui%2freact-use-escape-keydown/1.1.1) | [MIT](texts/radix-ui-LICENSE.txt) |
| `@radix-ui/react-use-layout-effect` | [1.1.1](https://registry.npmjs.org/@radix-ui%2freact-use-layout-effect/1.1.1) | [MIT](texts/radix-ui-LICENSE.txt) |
| `@radix-ui/react-use-previous` | [1.1.1](https://registry.npmjs.org/@radix-ui%2freact-use-previous/1.1.1) | [MIT](texts/radix-ui-LICENSE.txt) |
| `@radix-ui/react-use-rect` | [1.1.1](https://registry.npmjs.org/@radix-ui%2freact-use-rect/1.1.1) | [MIT](texts/radix-ui-LICENSE.txt) |
| `@radix-ui/react-use-size` | [1.1.1](https://registry.npmjs.org/@radix-ui%2freact-use-size/1.1.1) | [MIT](texts/radix-ui-LICENSE.txt) |
| `@radix-ui/rect` | [1.1.1](https://registry.npmjs.org/@radix-ui%2frect/1.1.1) | [MIT](texts/radix-ui-LICENSE.txt) |
| `embla-carousel` | [8.6.0](https://registry.npmjs.org/embla-carousel/8.6.0) | [MIT](texts/embla-carousel-LICENSE.txt) |
| `embla-carousel-react` | [8.6.0](https://registry.npmjs.org/embla-carousel-react/8.6.0) | [MIT](texts/embla-carousel-LICENSE.txt) |
| `embla-carousel-reactive-utils` | [8.6.0](https://registry.npmjs.org/embla-carousel-reactive-utils/8.6.0) | [MIT](texts/embla-carousel-LICENSE.txt) |
| `input-otp` | [1.4.2](https://registry.npmjs.org/input-otp/1.4.2) | [MIT](texts/input-otp-LICENSE.txt) |
| `react-remove-scroll-bar` | [2.3.8](https://registry.npmjs.org/react-remove-scroll-bar/2.3.8) | [MIT · Anton Korzunov](texts/react-remove-scroll-bar-repository-LICENSE.txt) |

## Matching package versions

**Radix UI.** The npm `gitHead` field for all twelve packages points to a [prerelease revision](https://github.com/radix-ui/primitives/blob/fcef0668a5c827e5a4baac405474d75680f9a4eb/LICENSE) with the `-rc.9` suffix. In the [next commit](https://github.com/radix-ui/primitives/compare/fcef0668a5c827e5a4baac405474d75680f9a4eb...46235ece78931b198e6908a2cec0b66798d55c79), all twelve versions match the stable releases in the table. The [release licence text](https://github.com/radix-ui/primitives/blob/46235ece78931b198e6908a2cec0b66798d55c79/LICENSE) matches the prerelease text byte for byte.

**Embla Carousel and input-otp.** For the [three Embla packages](https://github.com/davidjerleke/embla-carousel/blob/0fe65834136f1aa35e4c1a4a477e5ccb4bb5ee54/LICENSE) and [input-otp](https://github.com/guilhermerodz/input-otp/blob/81ccdb48c010d800b24942aa231909f0c971b1ca/LICENSE), names, versions and licences match `package.json` at the commits listed by npm. The same Embla text appears in [release v8.6.0](https://github.com/davidjerleke/embla-carousel/blob/v8.6.0/LICENSE).

**react-remove-scroll-bar 2.3.8.** The [npm package](https://registry.npmjs.org/react-remove-scroll-bar/2.3.8) declares MIT. The [author explained](https://github.com/theKashey/react-remove-scroll-bar/issues/96#issuecomment-7572704824) that version 2.3.8 came from a local commit outside the public repository. He [confirmed](https://github.com/theKashey/react-remove-scroll-bar/issues/98#issuecomment-7572704424) that the [MIT text from version 2.3.9](https://github.com/theKashey/react-remove-scroll-bar/blob/v2.3.9/LICENSE) applies to version 2.3.8. The distribution includes a [copy](texts/react-remove-scroll-bar-repository-LICENSE.txt) crediting Anton Korzunov. All 12 JavaScript files and 12 type declaration files in dist match across packages 2.3.8 and 2.3.9.

## Verifying files

Look up the package by name and version in the [source inventory](sources.json). The `text` field identifies a file in this directory. The `texts` section lists its size in bytes, SHA-256, Git object ID and links to the originals. Compare the original bytes with line endings intact.

The `integrity` field applies to the npm archive and matches the entry in both `package-lock.json` files. For the licence text itself, use `sha256` in the `texts` section. Links to the original `package.json` files appear under `manifests`.
