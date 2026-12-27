"""Verify a web build and prepare the matching Android assets in a new directory."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import stat
import sys


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(data):
    return {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}


def ordinary(path, directory=False):
    st = path.lstat()
    kind = stat.S_ISDIR if directory else stat.S_ISREG
    require(kind(st.st_mode) and not getattr(st, "st_file_attributes", 0) & 1024,
            f"Unexpected path type {path.name}")
    return path


def subfile(root, name):
    parts = name.split("/")
    require(all(p and p not in (".", "..") and "\\" not in p and ":" not in p for p in parts),
            "Unsafe relative path")
    path = ordinary(root, True)
    for part in parts[:-1]:
        path = ordinary(path / part, True)
    return ordinary(path / parts[-1])


def collect(root):
    ordinary(root, True)
    out = {}
    for p in sorted(root.iterdir()):
        if stat.S_ISDIR(p.lstat().st_mode):
            out.update({p.name + "/" + k: v for k, v in collect(p).items()})
        else:
            out[p.name] = ordinary(p).read_bytes()
    return out


def check(tag, blobs, expected):
    got = {path: digest(data) for path, data in blobs.items()}
    if got != expected:
        delta = {p: got.get(p) for p in sorted(set(got) | set(expected))
                 if got.get(p) != expected.get(p)}
        raise ValueError(tag + " differences " + json.dumps(delta, ensure_ascii=False))


def prepare(base, module):
    require(module in ("digital-plate", "typing"), "Unknown module")
    spec = json.loads(subfile(base, "web-dist.json").read_bytes())
    require(spec["format"] == 1, "Unsupported manifest")
    item = spec[module]
    root = ordinary(base / module, True)
    for name, pin in item["sources"].items():
        require(digest(subfile(root, name).read_bytes()) == pin, "Changed source " + name)
    files = collect(root / "dist")
    check(module + " web", files, item["web"])
    for name, edits in item["patch"].items():
        text = files[name].decode("utf-8")
        for before, after in edits:
            require(text.count(before) == 1, "Expected one mobile anchor in " + name)
            text = text.replace(before, after)
        files[name] = text.encode("utf-8")
    for name in item["add"]:
        require(name not in files and "/" not in name, "Conflicting mobile asset")
        files[name] = subfile(root, "mobile/" + name).read_bytes()
    check(module + " Android", files, item["android"])
    target = root / "mobile-dist"
    target.mkdir()
    for name, data in files.items():
        dest = target / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        with dest.open("xb") as stream:
            stream.write(data)
    check(module + " output", collect(target), item["android"])
    print(f"{module} OK web={len(item['web'])} android={len(files)}", flush=True)


if __name__ == "__main__":
    require(len(sys.argv) == 2, "Usage: python prepare-mobile.py typing|digital-plate")
    prepare(Path(__file__).absolute().parent, sys.argv[1])
