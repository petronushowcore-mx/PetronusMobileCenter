"""Guard user-selected export paths. Kept local so the project runs on its own."""
from __future__ import annotations

import os
from pathlib import Path


_RESERVED = ("-wal", "-shm", "-journal", ".lock")


def check_output(output: str | Path, *inputs: str | Path | None) -> None:
    """Reject input aliases and names needed by a database or a writer."""
    target = Path(output)
    resolved = target.resolve()
    for path in (target, resolved):
        for part in (path, *path.parents):
            if part != path and part.exists():
                break
            if part.name.rstrip(" .").lower().endswith(_RESERVED):
                raise ValueError(f"Reserved file name {part}. Choose a different path.")
        if any(os.path.lexists(str(path) + suffix) for suffix in _RESERVED[:3]):
            raise ValueError(f"SQLite journals exist for {path}. Choose a different path.")
    for value in inputs:
        if value is None:
            continue
        source = Path(value)
        if resolved == source.resolve() or (
            target.exists() and source.exists() and target.samefile(source)
        ):
            raise ValueError("The output file matches an input or another output")
    if resolved.is_file():
        with resolved.open("rb") as stream:
            if stream.read(16) == b"SQLite format 3\x00":
                raise ValueError("The output file cannot replace the SQLite database")
