"""Check the exact source distribution and its embedded project resources offline."""
import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import stat
import sys

ROOT = Path(__file__).resolve().parent
ASSETS = "android/app/src/main/assets/"


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def path_for(name):
    rel = PurePosixPath(name)
    require(name and rel.as_posix() == name and not rel.is_absolute() and
            ".." not in rel.parts and "\\" not in name and ":" not in name, "Path: " + name)
    p = ROOT.joinpath(*rel.parts)
    require(p.is_file() and p.resolve() == p and not p.is_symlink(), "File: " + name)
    return p


def sha(path):
    with path.open("rb") as stream:
        value = hashlib.sha256()
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            value.update(block)
        return value.hexdigest()


def read_json(name):
    return json.loads(path_for(name).read_text(encoding="utf-8"))


def check_tree(names):
    """Match the unpacked files exactly, without following links or walking Git metadata."""
    parents = {str(parent) for name in names for parent in PurePosixPath(name).parents}
    remaining = set(names) | {"SHA256SUMS"}
    pending = [ROOT]
    while pending:
        for path in sorted(pending.pop().iterdir()):
            name = path.relative_to(ROOT).as_posix()
            info = path.lstat()
            require(not (getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT)
                    and not stat.S_ISLNK(info.st_mode), "Link or redirect: " + name)
            if stat.S_ISDIR(info.st_mode):
                if name == ".git":
                    continue
                require(name in parents, "Unexpected directory: " + name)
                pending.append(path)
            else:
                require(stat.S_ISREG(info.st_mode), "Not a regular file: " + name)
                require(name in remaining, "Unexpected file: " + name)
                remaining.remove(name)
    if remaining:
        raise ValueError("Missing: " + min(remaining))


def check_notices(checked):
    """Compare both local inventories with files already verified against the root."""
    for prefix in ("notices/misc/", "notices/runtime/"):
        manifest = prefix + "SHA256SUMS"
        require(manifest in checked, "Missing inventory: " + manifest)
        remaining = {name[len(prefix):]: digest for name, (digest, _) in checked.items()
                     if name.startswith(prefix) and name != manifest}
        require(remaining, "Empty notice directory: " + prefix)
        for line in path_for(manifest).read_text(encoding="utf-8").splitlines():
            match = re.fullmatch(r"([a-f0-9]{64})  (.+)", line)
            require(match, "Malformed checksum in " + manifest)
            digest, name = match.groups()
            require(name in remaining, "Unexpected or duplicate entry in " + manifest + ": " + name)
            require(remaining.pop(name) == digest, "Inconsistent checksum: " + prefix + name)
        if remaining:
            raise ValueError("Missing checksum: " + prefix + min(remaining))


def check(strict=False):
    checked = {}
    seen = set()
    for line in path_for("SHA256SUMS").read_text(encoding="utf-8").splitlines():
        match = re.fullmatch(r"([a-f0-9]{64})  (.+)", line)
        require(match, "Malformed checksum line")
        digest, name = match.groups()
        require(name.casefold() != "sha256sums" and name.casefold() not in seen, "Duplicate: " + name)
        seen.add(name.casefold())
        entry = path_for(name)
        require(sha(entry) == digest, "Changed: " + name)
        checked[name] = (digest, entry.stat().st_size)
    require(checked, "Empty inventory")
    if strict:
        check_tree(checked)
    check_notices(checked)

    plates = read_json("web/plates/web-inputs.json")
    modules = read_json("web/modules/web-dist.json")
    for name, digest in plates["inputs"].items():
        key = "web/plates/" + name
        if name in plates["ocr"]:
            # The web builder restores these files from npm. Compare the packed copy.
            require(name.startswith("core/public/ocr/"), "OCR source path")
            key = ASSETS + "plate-projects/" + name.removeprefix("core/public/")
            if name.endswith(".gz"):
                key += ".bin"
        require(checked[key][0] == digest, "Plate source: " + name)
    web = {"plate-projects": {name: tuple(meta) for name, meta in plates["assets"].items()}}
    for module in ("typing", "digital-plate"):
        for name, meta in modules[module]["sources"].items():
            require(checked["web/modules/" + module + "/" + name] ==
                    (meta["sha256"], meta["bytes"]), "Web source: " + name)
        web[module] = {name: (meta["sha256"], meta["bytes"])
                       for name, meta in modules[module]["android"].items()}
    for key, expected in web.items():
        prefix = ASSETS + key + "/"
        actual = {name[len(prefix):]: meta for name, meta in checked.items() if name.startswith(prefix)}
        require(actual == expected and expected, "Packaged files: " + key)
        print(key, len(actual))
    projects = read_json(ASSETS + "projects/catalog.json")
    require(set(projects) == {"news", "sport", "navigation", "money", "goals",
                             "household_radar", "learning", "digital_household"}, "Project list")
    for key, project in projects.items():
        require(project["entry"] and project["actions"], "Empty project: " + key)
    print("OK", len(checked), "files,", len(projects), "catalog entries")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--strict", action="store_true",
                        help="Require a clean checkout or unpacked release (only the root .git directory is ignored).")
    args = parser.parse_args()
    try:
        check(strict=args.strict)
    except (ValueError, KeyError, TypeError, OSError) as exc:
        sys.exit("Verification failed: " + str(exc))
