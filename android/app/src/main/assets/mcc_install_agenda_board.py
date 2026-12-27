"""Install the helper supplied by the Android APK without overwriting a different server copy."""
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import sys
from itertools import count


def matches(path, expected):
    try:
        fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    except OSError:
        return False
    with os.fdopen(fd, "rb") as src:
        info = os.fstat(fd)
        return (stat.S_ISREG(info.st_mode) and info.st_size <= 256 * 1024
                and hashlib.sha256(src.read()).hexdigest() == expected)


def install(directory, expected, data):
    if not re.fullmatch("[0-9a-f]{64}", expected) or hashlib.sha256(data).hexdigest() != expected:
        raise ValueError("Bridge code SHA mismatch")
    if not data or len(data) > 256 * 1024:
        raise ValueError("Invalid bridge size")
    if not all((directory / name).is_file() for name in ("mcc_capture.py", "mcc_whitelist.py", "mcc_journal.py", "mcc_exec.py")):
        raise ValueError("Incomplete MCC server installation in Termux")
    canonical = directory / "mcc_agenda_board.py"
    if matches(canonical, expected):
        return canonical.name

    # The source tree stays untouched. Cooperating installers share a lock, and even a non-cooperating writer
    # cannot have its file replaced: mkdir, the helper and its publication mark are all exclusive creations.
    root_fd = os.open(directory, os.O_RDONLY | os.O_DIRECTORY)
    try:
        fcntl.flock(root_fd, fcntl.LOCK_EX)
        for slot in count():
            suffix = "" if slot == 0 else "-" + str(slot)
            private = directory / (".mcc-app-agenda-" + expected + suffix)
            target = private / canonical.name
            ready = private / "READY"
            try:
                private.mkdir(mode=0o700)
            except FileExistsError:
                if (not private.is_symlink() and private.is_dir() and not ready.is_symlink()
                        and ready.is_file() and matches(target, expected)):
                    return private.name + "/" + target.name
                # A foreign path or an interrupted installation remains as it was.
                continue
            with target.open("xb") as out:
                out.write(data)
                out.flush()
                os.fsync(out.fileno())
            if not matches(target, expected):
                raise ValueError("Bridge write could not be verified")
            with ready.open("xb") as marker:
                os.fsync(marker.fileno())
            fd = os.open(private, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
            try:
                os.fsync(fd)
            finally:
                os.close(fd)
            os.fsync(root_fd)
            return private.name + "/" + target.name
    finally:
        os.close(root_fd)


if __name__ == "__main__":
    try:
        size, expected = int(sys.argv[2]), sys.argv[3]
        if not 0 < size <= 256 * 1024:
            raise ValueError("Invalid bridge size")
        # RUN_COMMAND_STDIN is a text extra. Termux appends one LF when writing it to the pipe.
        data = sys.stdin.buffer.read(size)
        trailer = sys.stdin.buffer.read(2)
        if len(data) != size or trailer not in (b"", b"\n"):
            raise ValueError("Bridge payload length mismatch")
        path = install(Path(sys.argv[1]), expected, data)
        print(json.dumps({"ok": True, "name": path, "sha256": expected}))
    except (OSError, ValueError, IndexError) as exc:
        print(json.dumps({"ok": False, "error": str(exc)}, ensure_ascii=False))
        sys.exit(1)
