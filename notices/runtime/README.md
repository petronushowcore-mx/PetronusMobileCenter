# Embedded runtime and Android dependencies

The [inventory](index.json) lists versions, SHA-256 digests, relative paths and notice sources for PetronusOperationalCentre 0.8.38 (55). Entries with identical content share a text. This index covers the listed components. Individual library licences apply to those libraries’ own materials.

## Python runtime

[Pyodide 0.27.7](texts/Pyodide-0.27.7-MPL-2.0.txt) ships under MPL 2.0. The runtime files were matched against the [pyodide 0.27.7 package](https://registry.npmjs.org/pyodide/-/pyodide-0.27.7.tgz). The inventory identifies the [source revision](https://github.com/pyodide/pyodide/tree/8250fdc3dc7bfd587fd8f4cc267e173095c58445). From the Pyodide package list, the app includes the hashlib, ssl, sqlite3, OpenSSL 1.1.1w and tzdata 2024.1 archives.

### StackFrame and ErrorStackParser

Pyodide includes two TypeScript adaptations for parsing errors. The source directory for [StackFrame](https://github.com/pyodide/pyodide/blob/8250fdc3dc7bfd587fd8f4cc267e173095c58445/src/js/vendor/stackframe/stackframe.ts) and [ErrorStackParser](https://github.com/pyodide/pyodide/blob/8250fdc3dc7bfd587fd8f4cc267e173095c58445/src/js/vendor/stackframe/error-stack-parser.ts) contains a [separate MIT licence](https://github.com/pyodide/pyodide/blob/8250fdc3dc7bfd587fd8f4cc267e173095c58445/src/js/vendor/stackframe/LICENSE). The distribution includes the [original text](texts/StackFrame-ErrorStackParser-MIT.txt). Copyright (c) 2017 Eric Wendelin and other contributors.

[During the port](https://github.com/pyodide/pyodide/commit/b46e4a572d16dd96eb29b49f87fd8d34c2bc9c2e), Pyodide removed StackFrame 1.3.4 and ErrorStackParser 2.1.4 from the installation list. The MIT texts in [StackFrame](https://github.com/stacktracejs/stackframe/blob/e07cfd43e89b0565f41856e9285d154aee6c0be3/LICENSE) and [ErrorStackParser](https://github.com/stacktracejs/error-stack-parser/blob/9f33c224b5d7b607755eb277f9d51fcdb7287e24/LICENSE) match the included text byte for byte. The precise upstream commits used to start the port are unspecified.

In the Pyodide 0.27.7 npm archive, `package/pyodide.js.map` contains both sources in `sourcesContent` at indices 1 and 2. Their contents match the referenced Pyodide files. Both `pyodide.js` and `pyodide.asm.js` retain function names from both components. The archive has no separate map for `pyodide.asm.js`. See `runtime.pyodide.vendor.stackframe` in the [inventory](index.json) for hashes, zero-based byte offsets and links.

### Python libraries and data

For tzdata see the [third-party notice](texts/tzdata-2024.1-license.txt) and [Apache 2.0 text](texts/tzdata-2024.1-Apache-2.0.txt).

The following entries reproduce headers from selected files in the CPython 3.12.7 standard library and sqlite3 package. Some headers contain only a licence identifier. Line numbers refer to files inside the corresponding archives.

| Source file | Lines | Notice |
| --- | ---: | --- |
| optparse.py | 45–73 | [text](texts/python/optparse.txt) |
| platform.py | 94–110 | [text](texts/python/platform.txt) |
| trace.py | 3–28 | [text](texts/python/trace.txt) |
| uu.py | 3–19 | [text](texts/python/uu.txt) |
| http/cookies.py | 2–22 | [text](texts/python/http-cookies.txt) |
| logging/__init__.py | 1–15 | [text](texts/python/logging-__init__.txt) |
| logging/config.py | 1–15 | [text](texts/python/logging-config.txt) |
| logging/handlers.py | 1–15 | [text](texts/python/logging-handlers.txt) |
| xmlrpc/client.py | 54–87 | [text](texts/python/xmlrpc-client.txt) |
| xml/etree/ElementInclude.py | 11–42 | [text](texts/python/xml-etree-ElementInclude.txt) |
| xml/etree/ElementPath.py | 17–48 | [text](texts/python/xml-etree-ElementPath.txt) |
| xml/etree/ElementTree.py | 41–71 | [text](texts/python/xml-etree-ElementTree.txt) |
| xml/etree/__init__.py | 4–30 | [text](texts/python/xml-etree-__init__.txt) |
| tarfile.py | 5–27 | [text](texts/python/tarfile.txt) |
| profile.py | 11–24 | [text](texts/python/profile.txt) |
| pstats.py | 7–20 | [text](texts/python/profile.txt) |
| asyncio/constants.py | 1–3 | [text](texts/python/asyncio-constants.txt) |
| asyncio/events.py | 3–5 | [text](texts/python/asyncio-constants.txt) |
| asyncio/sslproto.py | 1–3 | [text](texts/python/asyncio-constants.txt) |
| tomllib/__init__.py | 1–3 | [text](texts/python/tomllib-__init__.txt) |
| tomllib/_parser.py | 1–3 | [text](texts/python/tomllib-__init__.txt) |
| tomllib/_re.py | 1–3 | [text](texts/python/tomllib-__init__.txt) |
| tomllib/_types.py | 1–3 | [text](texts/python/tomllib-__init__.txt) |
| wsgiref/validate.py | 1–4 | [text](texts/python/wsgiref-validate.txt) |
| urllib/robotparser.py | 3–7 | [text](texts/python/urllib-robotparser.txt) |
| sqlite3/__init__.py | 1–21 | [text](texts/pysqlite/sqlite3-__init__.txt) |
| sqlite3/dbapi2.py | 1–21 | [text](texts/pysqlite/sqlite3-dbapi2.txt) |

## Application dependencies

The core module uses [Bouncy Castle bcprov-jdk18on 1.78.1](texts/bcprov-jdk18on-1.78.1.txt). The text comes from the licenseText field of the org.bouncycastle.LICENSE class in the JAR. Line endings use LF.

This table is based on numeric version markers in the reference APK. The source column links to texts from the artefacts themselves where available. POM references identify vendor declarations. The kotlinx-coroutines-core-jvm declaration comes from kotlinx-coroutines-core 1.9.0. The inventory lists additional build dependencies separately.

| Artefact | Source of terms |
| --- | --- |
| androidx.activity:activity-compose:1.9.3 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.activity:activity-ktx:1.9.3 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.activity:activity:1.9.3 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.annotation:annotation-experimental:1.4.1 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.autofill:autofill:1.0.0 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.compose.animation:animation-core-android:1.7.6 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.compose.animation:animation-android:1.7.6 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.compose.foundation:foundation-layout-android:1.7.6 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.compose.foundation:foundation-android:1.7.6 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.compose.material3:material3-android:1.3.1 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.compose.material:material-icons-core-android:1.7.6 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.compose.material:material-icons-extended-android:1.7.6 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.compose.material:material-ripple-android:1.7.6 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.compose.runtime:runtime-saveable-android:1.7.6 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.compose.runtime:runtime-android:1.7.6 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.compose.ui:ui-geometry-android:1.7.6 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.compose.ui:ui-graphics-android:1.7.6 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.compose.ui:ui-text-android:1.7.6 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.compose.ui:ui-tooling-preview-android:1.7.6 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.compose.ui:ui-unit-android:1.7.6 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.compose.ui:ui-util-android:1.7.6 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.compose.ui:ui-android:1.7.6 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.core:core-ktx:1.15.0 | [from archive](texts/AndroidX-Apache-2.0.txt) |
| androidx.core:core-splashscreen:1.0.1 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.core:core:1.15.0 | [from archive](texts/AndroidX-Apache-2.0.txt) |
| androidx.customview:customview-poolingcontainer:1.0.0 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.emoji2:emoji2:1.3.0 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.graphics:graphics-path:1.0.1 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.interpolator:interpolator:1.0.0 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.lifecycle:lifecycle-livedata-core:2.8.7 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.lifecycle:lifecycle-process:2.8.7 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.lifecycle:lifecycle-runtime-compose-android:2.8.7 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.lifecycle:lifecycle-runtime-ktx-android:2.8.7 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.lifecycle:lifecycle-runtime-android:2.8.7 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.lifecycle:lifecycle-viewmodel-compose-android:2.8.7 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.lifecycle:lifecycle-viewmodel-savedstate:2.8.7 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.lifecycle:lifecycle-viewmodel-android:2.8.7 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.navigation:navigation-common-ktx:2.8.5 | [from archive](texts/AndroidX-Apache-2.0.txt) |
| androidx.navigation:navigation-common:2.8.5 | [from archive](texts/AndroidX-Apache-2.0.txt) |
| androidx.navigation:navigation-compose:2.8.5 | [from archive](texts/AndroidX-Apache-2.0.txt) |
| androidx.navigation:navigation-runtime-ktx:2.8.5 | [from archive](texts/AndroidX-Apache-2.0.txt) |
| androidx.navigation:navigation-runtime:2.8.5 | [from archive](texts/AndroidX-Apache-2.0.txt) |
| androidx.profileinstaller:profileinstaller:1.3.1 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.savedstate:savedstate-ktx:1.2.1 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.savedstate:savedstate:1.2.1 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.startup:startup-runtime:1.1.1 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.tracing:tracing:1.2.0 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| androidx.versionedparcelable:versionedparcelable:1.1.1 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |
| org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.9.0 | [Apache 2.0 per POM](https://www.apache.org/licenses/LICENSE-2.0.txt) |

## Build tool

The gradle/wrapper/gradle-wrapper.jar file includes [Apache 2.0](texts/Gradle-wrapper.txt). The project specifies Gradle 8.11.1.
