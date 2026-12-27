"""Validate metadata, dates, numeric values and secure references."""

from __future__ import annotations

import json
import math
import re
import unicodedata
from datetime import date, datetime, timezone
from decimal import Decimal, InvalidOperation
from typing import Any, Optional
from urllib.parse import unquote


class ValidationError(ValueError):
    """Input error safe to display to the user."""


# Fold case and remove separators to identify passport_number,
# passport-number and passportNumber consistently.
_FORBIDDEN_FIELDS_RAW = {
    "password",
    "passwd",
    "passphrase",
    "secret",
    "clientsecret",
    "token",
    "accesstoken",
    "refreshtoken",
    "apikey",
    "privatekey",
    "pin",
    "cvv",
    "passport",
    "passportnumber",
    "passportno",
    "bankaccount",
    "bankaccountnumber",
    "iban",
    "cardnumber",
    "content",
    "contents",
    "documentcontent",
    "filecontent",
    "rawcontent",
    "rawtext",
    "ocrtext",
    "scannedtext",
    "filebytes",
    "binary",
    "base64",
    "image",
    "photo",
    "exif",
    "gps",
    "gpstrack",
    "latitude",
    "longitude",
    "coordinates",
    "exactlocation",
    "lat",
    "lon",
    "lng",
}
FORBIDDEN_FIELDS = frozenset(_FORBIDDEN_FIELDS_RAW)
_SENSITIVE_SUFFIXES = tuple(key for key in FORBIDDEN_FIELDS if len(key) >= 4)

_SENSITIVE_TEXT_PATTERNS = (
    # Sensitive values can occur in text and references.
    re.compile(r"(?<!\d)\d(?:[ -]?\d){12,18}(?!\d)"),
    re.compile(r"(?<![A-Z0-9])[A-Z]{2}\d{2}(?:[ -]?[A-Z0-9]){11,30}(?![A-Z0-9])", re.I),
    re.compile(
        r"\bpassport(?:\s*(?:number|no))?\s*[:#№]?\s*"
        r"[A-Z0-9-]{6,}",
        re.IGNORECASE,
    ),
    re.compile(
        r"(?<![A-Za-z0-9])(?:password|passwd|passphrase|secret|token|pin|cvv|api[_ -]?key)"
        r"[\"\']?\s*[:=]\s*\S+",
        re.IGNORECASE,
    ),
    re.compile(r"\b(?:data:|blob:|base64\s*[,=:]|bearer\s+\S+)", re.I),
    re.compile(r"://[^\s/]+:[^\s/@]+@"),
)

_ID_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$")
_CURRENCY_RE = re.compile(r"^[A-Z]{3}$")


def _compact_key(key: str) -> str:
    return "".join(char for char in key.casefold() if char.isalnum())


def _forbidden_key(key: str) -> bool:
    if not key.isascii() or not key.isprintable() or "%" in key or "\\" in key:
        return True
    compact = _compact_key(key)
    if compact in FORBIDDEN_FIELDS or compact.endswith(_SENSITIVE_SUFFIXES):
        return True
    words = re.sub(r"(?<=[a-z])(?=[A-Z])", " ", key)
    return any(part in FORBIDDEN_FIELDS for part in re.split(r"[\W_]+", words.casefold()))


def validate_secure_ref(value: str, *, required: bool = True) -> Optional[str]:
    """Accept only a short reference to an object. Reject embedded content."""
    if value is None:
        if required:
            raise ValidationError("document requires secure_ref")
        return None
    if not isinstance(value, str):
        raise ValidationError("secure_ref must be a string")
    value = value.strip()
    if not value and required:
        raise ValidationError("secure_ref cannot be empty")
    if not value:
        return None
    if len(value) > 512 or any(ord(char) < 32 for char in value):
        raise ValidationError("secure_ref must be a short single-line reference")
    if value.casefold().startswith(("data:", "blob:")):
        raise ValidationError("secure_ref cannot contain embedded data")
    if re.search(r"://[^\s/]+:[^\s/@]+@", value):
        raise ValidationError("secure_ref cannot contain credentials")
    validate_text(value, "secure_ref")
    return value


def validate_text(value: str, field: str = "text") -> str:
    if not isinstance(value, str):
        raise ValidationError(f"{field} must be a string")
    if len(value) > 4000:
        raise ValidationError(f"{field} exceeds 4000 characters")
    # Inspect the original and the decoded form. Refuse nested escapes, hidden controls
    # and non-ASCII letters before checking private fields or free-text credentials.
    try:
        decoded = unquote(value, errors="strict")
    except UnicodeError as exc:
        raise ValidationError(f"{field} contains an invalid escape") from exc
    if re.search(r"%[0-9a-f]{2}|\\(?:x[0-9a-f]{2}|u[0-9a-f]{4})|&#(?:x[0-9a-f]+|[0-9]+);", decoded, re.I):
        raise ValidationError(f"{field} contains encoded data")
    for candidate in (value, decoded):
        if any(
            unicodedata.category(char)[0] in "CM" or (not char.isascii() and char.isalpha())
            for char in candidate
        ):
            raise ValidationError(f"{field} requires visible text with English letters")
        if any(pattern.search(candidate) for pattern in _SENSITIVE_TEXT_PATTERNS):
            raise ValidationError(f"{field} may contain secret data or an identifying number")
    return value


def validate_metadata(value: Any, *, _depth: int = 0) -> dict[str, Any]:
    """Reject restricted fields and unsafe values recursively."""
    if _depth > 6:
        raise ValidationError("metadata exceeds six levels of nesting")
    if not isinstance(value, dict):
        raise ValidationError("metadata must be a JSON object")
    for key, item in value.items():
        if not isinstance(key, str) or not key.strip():
            raise ValidationError("metadata keys must be nonempty strings")
        if _forbidden_key(key):
            raise ValidationError("restricted metadata field")
        validate_text(key, "metadata key")
        _validate_metadata_value(item, _depth + 1)
    encoded = json.dumps(value, ensure_ascii=False, allow_nan=False)
    if len(encoded.encode("utf-8")) > 16384:
        raise ValidationError("metadata exceeds 16 KiB")
    return value


def _validate_metadata_value(value: Any, depth: int) -> None:
    if depth > 6:
        raise ValidationError("metadata exceeds six levels of nesting")
    if value is None or isinstance(value, bool):
        return
    if isinstance(value, str):
        validate_text(value, "metadata value")
        return
    if isinstance(value, int):
        validate_text(str(value), "metadata number")
        return
    if isinstance(value, float):
        if not math.isfinite(value):
            raise ValidationError("metadata numbers must be finite")
        return
    if isinstance(value, list):
        if len(value) > 200:
            raise ValidationError("metadata array exceeds 200 items")
        for item in value:
            _validate_metadata_value(item, depth + 1)
        return
    if isinstance(value, dict):
        validate_metadata(value, _depth=depth)
        return
    raise ValidationError(f"unsupported metadata type {type(value).__name__}")


def metadata_json(value: Optional[dict[str, Any]]) -> str:
    return json.dumps(
        validate_metadata(value or {}),
        ensure_ascii=False,
        sort_keys=True,
        separators=(",", ":"),
        allow_nan=False,
    )


def parse_metadata_json(value: str) -> dict[str, Any]:
    try:
        parsed = json.loads(value)
    except json.JSONDecodeError as exc:
        raise ValidationError(f"invalid metadata JSON - {exc.msg}") from exc
    return validate_metadata(parsed)


def require_title(value: str) -> str:
    if not isinstance(value, str) or not value.strip():
        raise ValidationError("title cannot be blank")
    value = value.strip()
    if len(value) > 200:
        raise ValidationError("title exceeds 200 characters")
    return validate_text(value, "title")


def validate_id(value: str) -> str:
    if not isinstance(value, str) or not _ID_RE.fullmatch(value):
        raise ValidationError(
            "id must contain 1 to 128 ASCII letters, digits, dots, underscores, colons or hyphens"
        )
    return value


def parse_date(value: str, field: str = "date") -> date:
    if not isinstance(value, str):
        raise ValidationError(f"{field} must be a YYYY-MM-DD string")
    try:
        return date.fromisoformat(value)
    except ValueError as exc:
        raise ValidationError(f"use YYYY-MM-DD for {field}") from exc


def iso_midnight(value: str) -> str:
    return parse_date(value).isoformat() + "T00:00:00+00:00"


def utc_now() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def validate_lead_days(value: int) -> int:
    if isinstance(value, bool) or not isinstance(value, int) or not 0 <= value <= 3650:
        raise ValidationError("lead_days must be an integer from 0 to 3650")
    return value


def validate_currency(value: str) -> str:
    if not isinstance(value, str) or not _CURRENCY_RE.fullmatch(value):
        raise ValidationError("currency must contain three uppercase Latin letters")
    return value


def money_to_minor(value: Any) -> int:
    """Convert amounts to minor units without rounding."""
    if isinstance(value, bool) or value is None:
        raise ValidationError("amount must be a number or a decimal string")
    try:
        amount = Decimal(str(value))
    except (InvalidOperation, ValueError) as exc:
        raise ValidationError("invalid amount") from exc
    if not amount.is_finite() or amount < 0:
        raise ValidationError("amount must be finite and nonnegative")
    minor = amount * 100
    if minor != minor.to_integral_value():
        raise ValidationError("amount supports at most two decimal places")
    if abs(minor) > 9_000_000_000_000_000:
        raise ValidationError("amount too large")
    return int(minor)


def minor_to_money(value: int) -> str:
    return format(Decimal(value) / Decimal(100), ".2f")


def finite_nonnegative(value: Any, field: str = "value") -> float:
    if isinstance(value, bool):
        raise ValidationError(f"{field} must be a finite nonnegative number")
    try:
        number = float(value)
    except (TypeError, ValueError) as exc:
        raise ValidationError(f"{field} must be numeric") from exc
    if not math.isfinite(number) or number < 0:
        raise ValidationError(f"{field} must be a finite nonnegative number")
    return number
