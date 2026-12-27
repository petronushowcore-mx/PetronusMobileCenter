# Upstream Python runtime licences

This directory preserves texts from vendor repositories. For each file the [source inventory](sources.json) lists a tag, path, size, SHA-256 and Git object ID. The documents describe terms for their respective projects. A reference in documentation alone cannot establish that a library ships in a specific build.

## CPython 3.12.7

The `info.python` field in `pyodide-lock.json` for Pyodide 0.27.7 identifies the interpreter version.

- The [main LICENSE](cpython-3.12.7/LICENSE) includes the project history and agreement texts. See the [original at tag v3.12.7](https://github.com/python/cpython/blob/v3.12.7/LICENSE).
- [History and License](cpython-3.12.7/Doc-license.rst.txt) contains the source of the documentation chapter, including third-party information. The copy preserves reStructuredText as plain text. See the [original Doc/license.rst](https://github.com/python/cpython/blob/v3.12.7/Doc/license.rst).

## OpenSSL 1.1.1w

The [LICENSE text](openssl-1.1.1w/LICENSE) includes the OpenSSL License and Original SSLeay License sections. See the [original at tag OpenSSL_1_1_1w](https://github.com/openssl/openssl/blob/OpenSSL_1_1_1w/LICENSE).

The Pyodide inventory lists `openssl-1.1.1w.zip`. Its SHA-256 matches the entry in `pyodide-lock.json`. Both included libraries, `libcrypto.so` and `libssl.so`, contain the OpenSSL 1.1.1w version string dated 11 September 2023.

## bzip2 and libbzip2 1.0.6

The [LICENSE text](bzip2-1.0.6/LICENSE) comes from the [CPython source dependencies repository at tag bzip2-1.0.6](https://github.com/python/cpython-source-deps/blob/bzip2-1.0.6/LICENSE). The file ends with version 1.0.6 and the date 6 September 2010.

The file `pyodide.asm.wasm` contains the name `BZ2_bzlibVersion`, the string `1.0.6, 6-Sept-2010` and libbzip2 messages. These confirm the version and date. The exact source revision used to compile the WebAssembly library remains unknown.
