"""Check a local MapPackV1 manifest, component files, sizes and SHA-256 digests.

This structural check does not verify the builder signature. Verifying Ed25519
requires a trusted public key and a separate signature verifier.
"""

from __future__ import annotations

import hashlib
import json
import re
from datetime import date
from pathlib import Path
from typing import Any

SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
PART_NAMES = {"tiles", "roadattr", "poi", "routing"}
REQUIRED_PARTS = {"tiles", "roadattr", "poi"}


def _sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for block in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def _text(value: Any) -> bool:
    return isinstance(value, str) and bool(value.strip())


def verify_mappack(manifest_path: str | Path) -> dict:
    manifest = Path(manifest_path)
    report: dict = {
        "format": "MapPackV1-verification-v1",
        "manifest": str(manifest),
        "ok": False,
        "integrity_ok": False,
        "signature_status": "NOT_CHECKED",
        "errors": [],
        "warnings": [],
        "parts": [],
    }
    try:
        with manifest.open("r", encoding="utf-8") as handle:
            document = json.load(handle)
    except (OSError, UnicodeError, json.JSONDecodeError) as exc:
        report["errors"].append(f"Cannot read manifest - {exc}")
        return report
    if not isinstance(document, dict):
        report["errors"].append("Manifest root must be an object.")
        return report
    if document.get("format") != "MapPackV1":
        report["errors"].append("format must be MapPackV1.")
    for field in ("version", "region", "source", "source_version"):
        if not _text(document.get(field)):
            report["errors"].append(f"Field {field} must be a nonempty string.")
    try:
        date.fromisoformat(document.get("source_date", ""))
    except (TypeError, ValueError):
        report["errors"].append("Use YYYY-MM-DD for source_date.")
    bbox = document.get("bbox")
    if bbox is not None:
        if not isinstance(bbox, list) or len(bbox) != 4 or not all(
            isinstance(value, (int, float)) and not isinstance(value, bool) for value in bbox
        ):
            report["errors"].append("bbox must be [min_lon, min_lat, max_lon, max_lat].")
        else:
            min_lon, min_lat, max_lon, max_lat = bbox
            if not (-180 <= min_lon < max_lon <= 180 and -90 <= min_lat < max_lat <= 90):
                report["errors"].append("Invalid bbox boundaries.")
    parts = document.get("parts")
    if not isinstance(parts, list) or not parts:
        report["errors"].append("parts must be a nonempty list.")
        parts = []
    seen_names = set()
    seen_paths = set()
    root = manifest.parent.resolve()
    for index, part in enumerate(parts):
        item = {"index": index, "name": None, "path": None, "ok": False}
        report["parts"].append(item)
        if not isinstance(part, dict):
            report["errors"].append(f"parts[{index}] must be an object.")
            continue
        name = part.get("name")
        relative = part.get("path")
        item["name"] = name
        item["path"] = relative
        if name not in PART_NAMES:
            report["errors"].append(f"Unknown part {name!r} in parts[{index}].")
        if name in seen_names:
            report["errors"].append(f"Duplicate part {name!r}.")
        seen_names.add(name)
        if not _text(relative):
            report["errors"].append(f"Use a relative path in parts[{index}].")
            continue
        path_value = Path(relative)
        if path_value.is_absolute() or ".." in path_value.parts or relative in seen_paths:
            report["errors"].append(f"Unsafe or duplicate path in parts[{index}].")
            continue
        seen_paths.add(relative)
        expected_size = part.get("size_bytes")
        expected_hash = part.get("sha256")
        if not isinstance(expected_size, int) or isinstance(expected_size, bool) or expected_size < 0:
            report["errors"].append(f"size_bytes in parts[{index}] must be a nonnegative integer.")
            expected_size = None
        if not isinstance(expected_hash, str) or not SHA256_RE.fullmatch(expected_hash):
            report["errors"].append(f"sha256 in parts[{index}] must contain 64 lowercase hexadecimal digits.")
            expected_hash = None
        try:
            candidate = (manifest.parent / path_value).resolve()
            candidate.relative_to(root)
            if not candidate.is_file():
                raise ValueError("file missing or not a regular file")
            actual_size = candidate.stat().st_size
            actual_hash = _sha256(candidate)
            item["size_bytes"] = actual_size
            item["sha256"] = actual_hash
            size_ok = expected_size is None or expected_size == actual_size
            hash_ok = expected_hash is None or expected_hash == actual_hash
            if not size_ok:
                report["errors"].append(f"Size mismatch for {name} ({actual_size} != {expected_size}).")
            if not hash_ok:
                report["errors"].append(f"SHA-256 mismatch for {name}.")
            item["ok"] = size_ok and hash_ok and name in PART_NAMES
        except (OSError, ValueError) as exc:
            report["errors"].append(f"parts[{index}]: {exc}.")
    missing = sorted(REQUIRED_PARTS - seen_names)
    if missing:
        report["errors"].append("Missing required parts · " + ", ".join(missing) + ".")
    signature = document.get("signature")
    if signature is None:
        report["signature_status"] = "MISSING"
        report["warnings"].append("Signature missing. Source authenticity unverified.")
    elif not isinstance(signature, dict) or not _text(signature.get("algorithm")) or not _text(signature.get("value")):
        report["signature_status"] = "MALFORMED"
        report["errors"].append("signature requires nonempty algorithm and value fields.")
    else:
        report["signature_status"] = "NOT_CHECKED"
        report["warnings"].append("Signature unverified. An ok result covers only structure and SHA-256.")
    report["integrity_ok"] = not report["errors"]
    report["ok"] = report["integrity_ok"] and report["signature_status"] != "MALFORMED"
    return report
