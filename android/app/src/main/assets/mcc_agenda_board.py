"""Termux bridge for the filtered mobile Agenda and append-only capture events (no Agenda write authority)."""
import base64
import contextlib
import datetime as dt
import fcntl
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import uuid
import zlib

import mcc_capture as C
import mcc_journal as J
import mcc_whitelist as WL

# Older versions of the MCC service in Termux may lack repository helpers required by this bridge.
# These include repo_dir_fd, read_regular, repo_read, repo_write and read_token_file.
# Use the service helpers when available. Otherwise the bridge supplies compatible
# implementations with the service's GitError and logging functions.
_COMPAT_NAMES = ("repo_link_refusal", "_repo_parts", "repo_dir_fd", "open_regular", "read_regular", "repo_read",
                 "REPO_NEW_PREFIX", "repo_write", "TOKEN_FILE_MAX", "read_token_file")
_COMPAT_SRC = r'''
def repo_link_refusal(rel, e):
    return ("Refused to open %s in the capture repository. This path traverses a symlink or is not a regular file (%s). "
            "A previous clone may contain a symlink. After checking your data, remove the clone directory to "
            "clone it again on the next transfer." % (rel, getattr(e, "strerror", None) or e))


def _repo_parts(rel):
    parts = rel.split("/")
    if any(p in ("", ".", "..") for p in parts):
        raise GitError("Invalid repository path: %r" % rel)
    return parts


def repo_dir_fd(repo, parts, create=False):
    """-> an fd of the directory <repo>/<parts...>, walked one component at a time with O_NOFOLLOW (the repo root
    itself is the user's own setting). create=True makes missing directories. A link on the way -> OSError."""
    nofollow = getattr(os, "O_NOFOLLOW", None)
    if nofollow is None:
        raise GitError("This system cannot open files without following symlinks")
    fd = os.open(repo, os.O_RDONLY | os.O_DIRECTORY)
    try:
        for name in parts:
            if create:
                try:
                    os.mkdir(name, 0o700, dir_fd=fd)
                except FileExistsError:
                    pass
            nfd = os.open(name, os.O_RDONLY | os.O_DIRECTORY | nofollow, dir_fd=fd)
            os.close(fd)
            fd = nfd
        return fd
    except BaseException:
        os.close(fd)
        raise


def open_regular(name, dir_fd=None):
    """Open a regular file and return its descriptor. Do not follow a link at the file name (O_NOFOLLOW raises ELOOP). The
    folders on the way are the caller's: repo_dir_fd walks them link-free) and a FIFO never holds the reader
    (O_NONBLOCK: a plain open() waits for a writer before any check can run); the kind is checked on the opened fd: a
    FIFO, a device or a folder -> OSError "not a regular file". The caller closes the fd."""
    nofollow = getattr(os, "O_NOFOLLOW", None)
    if nofollow is None:
        raise OSError(errno.ENOSYS, "This system cannot open files without following symlinks")
    flags = os.O_RDONLY | nofollow | os.O_NONBLOCK | getattr(os, "O_NOCTTY", 0) | getattr(os, "O_CLOEXEC", 0)
    fd = os.open(name, flags, dir_fd=dir_fd)
    try:
        if not stat.S_ISREG(os.fstat(fd).st_mode):
            raise OSError(errno.EINVAL, "not a regular file")
    except BaseException:
        os.close(fd)
        raise
    return fd


def read_regular(name, dir_fd=None, limit=None):
    """Read the bytes of a regular file opened by open_regular. With a limit, read at most limit + 1 bytes
    (a longer file shows as longer than limit, the rest is never read)"""
    with os.fdopen(open_regular(name, dir_fd), "rb") as f:
        return f.read(-1 if limit is None else limit + 1)


def repo_read(repo, rel):
    """Return bytes from <repo>/<rel> or None if absent. Raise GitError on symlinks or non-regular files.
    The read_regular helper rejects a FIFO immediately without waiting for a writer."""
    parts = _repo_parts(rel)
    try:
        dfd = repo_dir_fd(repo, parts[:-1])
    except FileNotFoundError:
        return None
    except OSError as e:
        raise GitError(repo_link_refusal(rel, e))
    try:
        return read_regular(parts[-1], dfd)
    except FileNotFoundError:
        return None
    except OSError as e:
        raise GitError(repo_link_refusal(rel, e))
    finally:
        os.close(dfd)


REPO_NEW_PREFIX = ".mcc-new-"     # repo_write(replace=True) writes a temporary sibling before renaming it.


def repo_write(repo, rel, data, replace=False):
    """Write <repo>/<rel> without following symlinks. Create missing directories.
    replace=False only creates (-> False when the name is already taken). replace=True never opens the old
    file for writing: a new temp file in the same folder (O_EXCL, random name, 0600) is renamed over the name, so a
    hard link of the old file under another name keeps its bytes (the former O_TRUNC wrote through it). A link or a
    non-file under the name is refused, as before."""
    parts = _repo_parts(rel)
    try:
        dfd = repo_dir_fd(repo, parts[:-1], create=True)
    except OSError as e:
        raise GitError(repo_link_refusal(rel, e))
    try:
        name = parts[-1]
        if replace:
            try:
                st = os.stat(name, dir_fd=dfd, follow_symlinks=False)
            except FileNotFoundError:
                st = None
            except OSError as e:
                raise GitError(repo_link_refusal(rel, e))
            if st is not None and not stat.S_ISREG(st.st_mode):
                why = "symbolic link" if stat.S_ISLNK(st.st_mode) else "not a regular file"
                raise GitError(repo_link_refusal(rel, why))
            name = REPO_NEW_PREFIX + _secrets.token_hex(8)
        try:
            fd = os.open(name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600, dir_fd=dfd)
        except FileExistsError:
            return False
        except OSError as e:
            raise GitError(repo_link_refusal(rel, e))
        try:
            with os.fdopen(fd, "wb") as f:
                f.write(data)
            if replace:
                os.replace(name, parts[-1], src_dir_fd=dfd, dst_dir_fd=dfd)
        except BaseException:
            if replace:
                try:
                    os.unlink(name, dir_fd=dfd)     # only our own temp file, never the name
                except OSError:
                    pass
            raise
        return True
    finally:
        os.close(dfd)


TOKEN_FILE_MAX = 4096     # Reject oversized gh_token files before reading their contents.


def read_token_file(path):
    """Use this reader for ~/mcc/gh_token during push, push --vault-alert and mcc_exec pull. Check the file
    before a byte of it is read. open_regular (gh_token itself a link -> refused, a FIFO never waited for), then on the
    opened fd: a regular file of this user (os.getuid()); group/other bits are narrowed with fchmod to 600 and checked
    again - a mode that stays wider gives no token. At most TOKEN_FILE_MAX bytes.
    -> (token, None); ("", None) when there is no file or it is empty; ("", why) when it is refused: why names the
    cause, never the content"""
    try:
        fd = open_regular(path)
    except FileNotFoundError:
        return "", None
    except OSError as e:
        why = "Refused to follow a symbolic link" if e.errno == errno.ELOOP else (e.strerror or type(e).__name__)
        return "", why
    with os.fdopen(fd, "rb") as f:
        st = os.fstat(f.fileno())
        if st.st_uid != os.getuid():
            return "", "Different file owner (UID %d)" % st.st_uid
        if st.st_mode & 0o077:
            err = ""
            try:
                os.fchmod(f.fileno(), 0o600)
            except OSError as e:
                err = " (%s)" % (e.strerror or type(e).__name__)
            if os.fstat(f.fileno()).st_mode & 0o077:
                return "", "Cannot restrict permissions %03o to 600%s" % (stat.S_IMODE(st.st_mode), err)
            log("Set permissions on %s to 600" % path)
        raw = f.read(TOKEN_FILE_MAX + 1)
    if len(raw) > TOKEN_FILE_MAX:
        return "", "Token exceeds %d bytes" % TOKEN_FILE_MAX
    try:
        return raw.decode("utf-8").strip(), None
    except UnicodeDecodeError:
        return "", "Invalid UTF-8 text"
'''


def _install_compat(module):
    """Attach the copies the server lacks; -> the names attached (empty for a current server)."""
    missing = [name for name in _COMPAT_NAMES if not hasattr(module, name)]
    if not missing:
        return []
    import errno
    import secrets
    import stat
    ns = {"os": os, "errno": errno, "stat": stat, "_secrets": secrets, "GitError": module.GitError, "log": module.log}
    exec(compile(_COMPAT_SRC, "<mcc_capture compatibility>", "exec"), ns)
    for name in missing:
        setattr(module, name, ns[name])
    return missing


COMPAT = _install_compat(C)

# Intentionally offline until an operator pins a private HTTPS repository here.
REMOTE = None
PAGE = 24 * 1024
LIMIT = 4 * 1024 * 1024
ID = re.compile(r"[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
SHA = re.compile(r"[0-9a-f]{64}")
ANCHOR = re.compile(r"[a-z0-9][a-z0-9-]*")
COMMON = {"format", "event_id", "by", "at", "device", "seen_source_commit"}
MOVE = "mcc-agenda-quadrant-move-1"
KIND = "mcc-agenda-kind-change-1"
DISPATCH = "mcc-automation-dispatch-1"
# The Agenda protocol lets phone users change due dates, close items and create entries.
DEADLINE = "mcc-agenda-deadline-1"
CLOSE = "mcc-agenda-close-1"
CREATE = "mcc-agenda-create-1"
# A choice prompt waits on the phone and the answer comes
# back. The computer publishes board/decisions.json (mcc-decisions-1); the phone answers by option position (it sees
# redacted text) with mcc-decision-answer-1; the receipt is the usual mcc-agenda-receipt-1.
DECISIONS_BOARD = "mcc-decisions-1"
DECISION = "mcc-decision-answer-1"
DECISION_FIELDS = {"format", "event_id", "by", "at", "device", "qid", "choices", "seen_decisions_sha256"}
STEP = re.compile(r"s[1-9][0-9]{0,2}(?:/s[1-9][0-9]{0,2}){0,7}")
QID = re.compile(r"q-\d{8}T\d{6}-[0-9a-f]{6}")
BOARD_FILES = {"agenda": "board/agenda.json", "decisions": "board/decisions.json"}
ITEM = {"anchor", "seen_item_sha256", "from", "to"}
STATES = {"accepted", "applied", "conflict", "rejected"}
# Version 0.8.24 adds timed pauses, task deletion and edits, as well as the
# three answers to a broken seal, a dispatch of the marked items, the set of the automation and the set of auto-answer
# rules. Every format of 0.8.23 stays as it was; a computer that does not know a new one answers rejected with the
# reason. The phone validates the same request formats before adding them to the queue.
PAUSE = "mcc-agenda-pause-1"
DELETE = "mcc-agenda-delete-1"
EDIT = "mcc-agenda-edit-1"
SEAL = "mcc-agenda-seal-1"
DISPATCH_MARKED = "mcc-automation-dispatch-2"
SETTINGS = "mcc-automation-settings-1"
RULES = "mcc-decision-rules-1"
STEP_VERDICT_V2 = "mcc-agenda-step-verdict-2"
SIGNED_STEP_VERDICT = "mcc-agenda-signed-step-verdict-1"
SIGNED_MESSAGE = "mcc-agenda-signed-message-1"
MESSAGE_V2 = "mcc-agenda-message-2"
CLOSE_V2 = "mcc-agenda-close-2"
SIGNED_CLOSE = "mcc-agenda-signed-close-1"
SIGNED_COMMANDS = {
    "submit-signed-verdict": (True, SIGNED_STEP_VERDICT), "receipt-signed-verdict": (False, SIGNED_STEP_VERDICT),
    "submit-signed-message": (True, SIGNED_MESSAGE), "receipt-signed-message": (False, SIGNED_MESSAGE),
    "submit-signed-close": (True, SIGNED_CLOSE), "receipt-signed-close": (False, SIGNED_CLOSE),
}
SIGNED_DIRECTORIES = {
    SIGNED_STEP_VERDICT: "agenda-board-signed-verdict",
    SIGNED_MESSAGE: "agenda-board-signed-message",
    SIGNED_CLOSE: "agenda-board-signed-close",
}
BOARD_FORMATS = (MOVE, KIND, DISPATCH, DEADLINE, CLOSE, CREATE, PAUSE, DELETE, EDIT, SEAL, DISPATCH_MARKED, SETTINGS,
                 STEP_VERDICT_V2)
SUBMISSION_ID = re.compile(r"[A-Za-z0-9_.:-]{1,100}")
MAX_CRITERIA_REVISION = 2**53 - 1
RULES_FIELDS = {"format", "event_id", "by", "at", "device", "seen_decisions_sha256", "enabled", "rules"}
OWN = {DISPATCH: {"scope", "seen_count"}, CREATE: {"title", "quadrant"}, EDIT: {"anchor", "seen_item_sha256", "set"},
       SEAL: {"anchor", "seen_item_sha256", "action"}, DISPATCH_MARKED: {"scope", "seen_count", "anchors"},
       SETTINGS: {"settings"},
       STEP_VERDICT_V2: {"anchor", "step", "seen_status", "action", "note", "seen_submission_id",
                         "seen_criteria_revision"}}
EDIT_KEYS = {"title", "details", "product", "chat", "deadline"}
SEAL_ACTIONS = ("resume", "revert", "stop")
ALLOW = ("take", "move", "close", "delete", "write")
RULE_FIELDS = {"id", "client", "chat", "kind", "answer", "after_s"}
RULE_ID = re.compile(r"[a-z0-9-]{1,32}")
CLIENT = re.compile(r"[a-z][a-z0-9-]{0,31}")
PAYLOAD = 16000     # base64 signs of one request: a set of 16 rules or a correction with every text at its limit fits
RECEIPT_TIMES = ("received_at", "applied_at")


class BoardError(Exception):
    pass


def require(ok, message):
    if not ok:
        raise BoardError(message)


def encoded(obj):
    return (json.dumps(obj, sort_keys=True, ensure_ascii=False, separators=(",", ":")) + "\n").encode()


def digest(data):
    return hashlib.sha256(data).hexdigest()


def home(env):
    return Path(C.mcc_home(env))


def clone(env):
    return Path(env.get("MCC_CAPTURE_REPO_DIR") or home(env) / "capture" / "repo")


def fixed_remote(env):
    if not REMOTE:
        return False
    remote, _ = C.capture_repo(env)
    return remote in (REMOTE, REMOTE + ".git") and env.get("MCC_CAPTURE_BRANCH", C.DEFAULT_BRANCH) == "main"


def _pull_result(env):
    if not fixed_remote(env):
        return None
    import mcc_exec
    try:
        with contextlib.redirect_stdout(io.StringIO()):
            rc, result = mcc_exec.pull(env)
            return result if rc == 0 else None
    except (ValueError, OSError, C.GitError):
        return None


def refresh(env):
    return _pull_result(env) is not None


def read_board_file(repo, name, limit):
    try:
        dfd = C.repo_dir_fd(str(repo), name.split("/")[:-1])
        try:
            raw = C.read_regular(name.split("/")[-1], dfd, limit)
        finally:
            os.close(dfd)
    except FileNotFoundError:
        return None
    require(len(raw) <= limit, "board_file_too_large")
    return raw


# Optional first-page hints. Only already-filtered snapshots and stable row addresses participate.
def _row_anchor(value):
    return isinstance(value, str) and len(value) <= 192 and ANCHOR.fullmatch(value)


def _agenda_index(items):
    values, blocked = {}, set()
    unaddressed_hidden = 0
    for row in items:
        anchor = row.get("anchor")
        hidden = bool(row.get("withheld") or row.get("anchor_ambiguous"))
        if not _row_anchor(anchor):
            unaddressed_hidden += int(hidden)
            continue
        key = (anchor, "")
        if hidden or key in values or key in blocked:
            blocked.add(key)
            continue
        fields = {k:v for k,v in row.items() if k not in ("anchor", "line", "plan", "trimmed")}
        if isinstance(fields.get("pulse"),dict):
            # The observation clock moves when the board is sampled, even if
            # the underlying task evidence, state and dates have not changed.
            fields["pulse"] = {k:v for k,v in fields["pulse"].items() if k != "measured_at"}
        values[key] = digest(encoded(fields))
        plan = row.get("plan") or {}
        if plan.get("withheld"):
            blocked.add((anchor, "*"))
            continue
        # A plan revision can change with a withheld step. It is for synchronisation;
        # the public plan properties and individual public steps are compared directly.
        if plan.get("state") is not None:
            values[(anchor, "*")] = digest(encoded(plan["state"]))
        # A visible plan history can represent work on a redacted step. Omit
        # its update notice when either version contains incomplete step detail.
        if plan.get("history"):
            values[(anchor, "~")] = digest(encoded(plan["history"]))
        if row.get("trimmed"):
            blocked.add((anchor, "*"))
        for step in plan.get("steps", []):
            sid = step.get("id")
            if not isinstance(sid, str) or not STEP.fullmatch(sid):
                blocked.add((anchor, "*"))
                continue
            key = (anchor, sid)
            if key in values or step.get("withheld") or step.get("anchor_ambiguous"):
                blocked.add(key)
                blocked.add((anchor, "~"))
            else:
                values[key] = digest(encoded(step))
    return values, blocked, unaddressed_hidden


def _agenda_addresses(old, new):
    before, old_blocks, old_unknown = _agenda_index(old)
    after, new_blocks, new_unknown = _agenda_index(new)
    blocked = old_blocks | new_blocks
    def masked(anchor, step):
        if (anchor, "") in blocked:
            return True
        if not step:
            return False
        parts = step.split("/")
        return (anchor, "*") in blocked or any(
            (anchor, "/".join(parts[:n])) in blocked for n in range(1, len(parts) + 1))

    addresses = set()
    for key in before.keys() | after.keys():
        anchor, step = key
        if before.get(key) == after.get(key) or masked(anchor, step):
            continue
        if (key not in after and new_unknown > old_unknown) or (key not in before and old_unknown > new_unknown):
            continue
        addresses.add((anchor, ""))
        if step and step not in ("*", "~"):
            addresses.add(key)

    # A reorder changes position, even when every step's bytes stay the same.
    # Compare only common unambiguous siblings so insertion of an unrelated or
    # withheld step cannot highlight all later rows.
    def orders(items):
        groups = {}
        for row in items:
            anchor = row.get("anchor")
            if not _row_anchor(anchor) or masked(anchor, "*"):
                continue
            for step in (row.get("plan") or {}).get("steps", []):
                sid = step.get("id")
                if isinstance(sid, str) and (anchor, sid) in before and (anchor, sid) in after and not masked(anchor, sid):
                    groups.setdefault((anchor, sid.rpartition("/")[0]), []).append(sid)
        return groups
    old_groups, new_groups = orders(old), orders(new)
    for key in old_groups.keys() & new_groups.keys():
        anchor = key[0]
        for left, right in zip(old_groups[key], new_groups[key]):
            if left != right:
                addresses.update(((anchor, ""), (anchor, left), (anchor, right)))
    return addresses


def _decision_index(items):
    values, blocked = {}, set()
    for row in items:
        qid = row.get("qid")
        if not isinstance(qid,str) or not QID.fullmatch(qid):
            raise ValueError("invalid decision identity")
        anchor = row.get("anchor")
        if qid in values or row.get("withheld") or row.get("anchor_ambiguous") or not _row_anchor(anchor):
            blocked.add(qid)
        else:
            values[qid] = anchor, digest(encoded(row))
    return values, blocked


def _decision_addresses(old, new):
    before, old_blocks = _decision_index(old)
    after, new_blocks = _decision_index(new)
    addresses = set()
    for qid in (before.keys() | after.keys()) - old_blocks - new_blocks:
        if before.get(qid) != after.get(qid):
            for table in (before,after):
                if qid in table:
                    addresses.add((table[qid][0], ""))
    return addresses


def _checked_rows(raw, which):
    doc = json.loads(raw)
    rows = doc.get("items")
    expected = "agenda-export-1" if which == "agenda" else DECISIONS_BOARD
    if (doc.get("format") != expected or not isinstance(rows,list)
            or type(doc.get("count")) is not int or doc["count"] != len(rows)
            or which == "agenda" and doc.get("projection_format") != "mcc-phone-board-1"):
        raise ValueError("incomplete mobile projection")
    if (not all(isinstance(row,dict) for row in rows)
            or type(doc.get("withheld_count")) is not int
            or doc["withheld_count"] != sum(row.get("withheld") is True for row in rows)):
        raise ValueError("invalid filtered row counts")
    if which == "agenda" and (doc.get("scope") != "open" or type(doc.get("unreadable_rows")) is not int
            or doc["unreadable_rows"] != 0 or doc.get("policy_error")
            or not isinstance(doc.get("source_commit"), str)
            or not re.fullmatch(r"[a-f0-9]{40}|[a-f0-9]{64}", doc["source_commit"])):
        raise ValueError("unfinished Agenda projection")
    return rows


def _row_git(repo, *args):
    cmd = ["git", "--no-optional-locks", "--no-replace-objects", "-C", str(repo), *args]
    env = dict(os.environ, GIT_ALLOW_PROTOCOL="", GIT_NO_LAZY_FETCH="1", GIT_TERMINAL_PROMPT="0")
    return subprocess.check_output(cmd,env=env,stderr=subprocess.DEVNULL,timeout=1.5)


def _trusted_origin(repo):
    if not REMOTE:
        return False
    url = _row_git(repo,"config","--local","--get","remote.origin.url").strip()
    return url in (REMOTE.encode(),(REMOTE+".git").encode())


def _blob_agrees(data, oid):
    git_hash = hashlib.sha1 if len(oid)==40 else hashlib.sha256
    return git_hash(b"blob "+str(len(data)).encode("ascii")+b"\0"+data).hexdigest() == oid


def _small_blob(repo, oid, limit):
    size = int(_row_git(repo,"cat-file","-s",oid))
    if not 0 < size <= limit:
        return None
    data = _row_git(repo,"cat-file","blob",oid)
    return data if len(data)==size and _blob_agrees(data,oid) else None


def _confirmed_decisions_file(repo, head, raw, which="decisions"):
    if not isinstance(head, str) or not re.fullmatch(r"[a-f0-9]{40}|[a-f0-9]{64}", head) or not head.strip("0"):
        return False
    try:
        if not _trusted_origin(repo):
            return False
        path = BOARD_FILES[which]
        tree = _row_git(repo, "ls-tree", "-z", head, "--", path)
        match = re.fullmatch(rb"100644 blob ([a-f0-9]{40}|[a-f0-9]{64})\t" + path.encode("ascii") + rb"\0", tree)
        return bool(match and len(match[1]) == len(head) and _blob_agrees(raw, match[1].decode("ascii")))
    except (OSError, ValueError, subprocess.SubprocessError):
        return False


def _previous_file(repo, rel, target):
    # One local path-limited Git diff provides both blob ids even when a read of
    # the other board has already refreshed the checkout. No pull or credential use.
    if not _trusted_origin(repo):
        return None
    delta = _row_git(repo, "log", "-1", "--first-parent", "--raw", "--no-renames", "--no-ext-diff", "--no-textconv",
                     "--no-abbrev", "--format=", "refs/remotes/origin/main", "--", rel).strip()
    match = re.fullmatch(rb":100644 100644 ([a-f0-9]{40}|[a-f0-9]{64}) ([a-f0-9]{40}|[a-f0-9]{64}) M\t"
                         + re.escape(rel.encode("ascii")), delta)
    if not match:
        return None
    previous, current = (field.decode("ascii") for field in match.groups())
    if len(previous) != len(current) or not _blob_agrees(target,current):
        return None
    return _small_blob(repo,previous,LIMIT)


def _snapshot_row_changes(repo, raw, sha, which):
    try:
        before = _previous_file(repo, BOARD_FILES[which], raw)
        if not before or before == raw:
            return None
        old, new = _checked_rows(before, which), _checked_rows(raw, which)
        diff = _agenda_addresses if which == "agenda" else _decision_addresses
        changed = diff(old, new)
        if not changed or len(changed) > 64:
            return None
        rows = [dict(anchor=a, step_id=s) if s else dict(anchor=a) for a,s in sorted(changed)]
        hint = dict(base_sha256=digest(before), target_sha256=sha, rows=rows)
        return hint if len(encoded(hint)) <= 4096 else None
    except (ValueError, TypeError, AttributeError, KeyError, OSError, RecursionError, subprocess.SubprocessError):
        return None


NOTICE_PATH = "board/notice.json"
NOTICE_LIMIT = 4096


def _notice(raw):
    def unique(pairs):
        obj = dict(pairs)
        if len(obj) != len(pairs):
            raise ValueError("duplicate notice field")
        return obj
    if not raw or len(raw) > NOTICE_LIMIT:
        return None
    doc = json.loads(raw, object_pairs_hook=unique)
    required = {"format", "notice_id", "base_sha256", "rows"}
    if (not isinstance(doc,dict) or doc.keys() not in (required, required | {"target_sha256"})
            or doc["format"] != "mcc-agenda-notice-1"):
        return None
    for key in ("notice_id", "base_sha256", "target_sha256"):
        if key in doc and (not isinstance(doc[key], str) or not SHA.fullmatch(doc[key])):
            return None
    if doc.get("target_sha256") == doc["base_sha256"]:
        return None
    rows = doc["rows"]
    if not isinstance(rows,list) or not 1 <= len(rows) <= 64:
        return None
    seen = set()
    for row in rows:
        if (not isinstance(row, dict) or row.keys() not in ({"anchor"}, {"anchor", "step_id"})
                or not _row_anchor(row["anchor"])):
            return None
        step = row.get("step_id", "")
        if "step_id" in row and (not isinstance(step,str) or not STEP.fullmatch(step)):
            return None
        key = row["anchor"], step
        if key in seen:
            return None
        seen.add(key)
    return doc


def _notice_addresses_visible(doc, base):
    rows, blocks, _ = _agenda_index(_checked_rows(base, "agenda"))
    for row in doc["rows"]:
        anchor, step = row["anchor"], row.get("step_id", "")
        if (anchor, step) not in rows or (anchor, "") in blocks:
            return False
        if step:
            parts = step.split("/")
            if (anchor, "*") in blocks or any((anchor, "/".join(parts[:n])) in blocks for n in range(1,len(parts)+1)):
                return False
    return True


def _notice_transition(repo, raw, sha, changes):
    """Tie hints to one immutable local tracking commit; unrelated board commits may follow it."""
    agenda_path = BOARD_FILES["agenda"]
    # Most reads have no notice. The local worktree is a presence/size fast path;
    # data used below must also match a regular blob in the trusted commit.
    notice_bytes = read_board_file(repo, NOTICE_PATH, NOTICE_LIMIT)
    doc = _notice(notice_bytes)
    if doc is None:
        return None, changes
    if not _trusted_origin(repo):
        return None, changes
    tip = _row_git(repo, "rev-parse", "--verify", "refs/remotes/origin/main^{commit}").strip().decode("ascii")
    if not re.fullmatch(r"[0-9a-f]{40}|[0-9a-f]{64}", tip):
        return None, changes
    names = [agenda_path, NOTICE_PATH]
    tree = {}
    for entry in _row_git(repo,"ls-tree","-z",tip,"--",*names).rstrip(b"\0").split(b"\0"):
        match = re.fullmatch(rb"100644 blob ([a-f0-9]{40}|[a-f0-9]{64})\t(board/(?:agenda|notice)\.json)",entry)
        if not match:
            return None, changes
        tree[match[2].decode()] = match[1].decode()
    if (set(tree) != set(names) or not _blob_agrees(raw,tree[agenda_path])
            or not _blob_agrees(notice_bytes,tree[NOTICE_PATH])):
        return None, changes
    # Read a single last commit affecting either file, excluding intervening
    # commits that touched only decisions or unrelated paths.
    edges = {}
    delta = _row_git(repo,"log","-1","--first-parent","--raw","--no-renames","--no-ext-diff","--no-textconv",
                     "--no-abbrev","--format=",tip,"--",*names)
    for entry in delta.strip().splitlines():
        match = re.fullmatch(rb":(100644|000000) 100644 ([a-f0-9]{40}|[a-f0-9]{64}) ([a-f0-9]{40}|[a-f0-9]{64}) ([AM])\t(board/(?:agenda|notice)\.json)",entry)
        if not match:
            return None, changes
        name=match[5].decode()
        if tree.get(name) != match[3].decode():
            return None, changes
        edges[name]=(match[4].decode(), match[2].decode())
    if "target_sha256" not in doc:
        if (set(edges) == {NOTICE_PATH} and doc["base_sha256"] == sha
                and _notice_addresses_visible(doc,raw)):
            return {k:doc[k] for k in ("notice_id", "base_sha256", "rows")}, changes
        return None, changes
    if (not changes or set(edges) != set(names) or any(value[0] != "M" for value in edges.values())
            or doc["base_sha256"] != changes["base_sha256"] or doc["target_sha256"] != sha):
        return None, changes
    last_commit = _row_git(repo,"log","-1","--first-parent","--format=%H",tip,"--",*names).strip().decode("ascii")
    if not re.fullmatch(r"[a-f0-9]{40}|[a-f0-9]{64}",last_commit):
        return None, changes
    previous_edge = _row_git(repo,"log","-1","--first-parent","--raw","--no-renames","--no-ext-diff",
                             "--no-textconv","--no-abbrev","--format=",last_commit+"^1","--",*names).strip()
    earlier = re.fullmatch(rb":(?:000000|100644) 100644 [a-f0-9]{40,64} ([a-f0-9]{40}|[a-f0-9]{64}) [AM]\tboard/notice\.json",previous_edge)
    if not earlier or earlier[1].decode() != edges[NOTICE_PATH][1]:
        return None, changes
    old_notice = _notice(_small_blob(repo,edges[NOTICE_PATH][1],NOTICE_LIMIT))
    prior = _small_blob(repo,edges[agenda_path][1],LIMIT)
    if (old_notice != {k:v for k,v in doc.items() if k != "target_sha256"} or not prior
            or digest(prior) != doc["base_sha256"] or not _notice_addresses_visible(old_notice,prior)):
        return None, changes
    actual = {(r["anchor"],r.get("step_id")) for r in changes["rows"]}
    if any((r["anchor"],r.get("step_id")) not in actual for r in doc["rows"]):
        return None, changes
    joined = dict(changes, notice_id=doc["notice_id"])
    return None, joined if len(encoded(joined)) <= NOTICE_LIMIT else changes


def _optional_notice(repo, raw, sha, changes):
    try:
        return _notice_transition(repo,raw,sha,changes)
    except (ValueError,TypeError,AttributeError,KeyError,OSError,RecursionError,subprocess.SubprocessError,BoardError,C.GitError):
        return None, changes


def snapshot(env, offset, expected, which="agenda"):
    offset = int(offset)
    live = which == "agenda-live"
    if live:
        which = "agenda"
    require(which in BOARD_FILES, "bad_board_file")
    require(offset >= 0 and (SHA.fullmatch(expected) or offset == 0 and expected == "-"), "bad_page")
    repo = clone(env)
    fresh = expected == "-" and which == "agenda" and not live and refresh(env)
    pull = _pull_result(env) if expected == "-" and (live or which == "decisions") else None
    raw = read_board_file(repo, BOARD_FILES[which], LIMIT)
    require(raw, "snapshot_unavailable")
    if isinstance(pull, dict):
        fresh = _confirmed_decisions_file(repo, pull.get("capture_head"), raw, which)
    sha = digest(raw)
    require(expected == "-" or expected == sha, "snapshot_changed")
    require(offset < len(raw), "bad_page")
    if offset == 0:
        obj = json.loads(raw)
        if which == "agenda":
            require(obj.get("format") == "agenda-export-1" and obj.get("projection_format") == "mcc-phone-board-1"
                    and isinstance(obj.get("items"), list) and obj.get("count") == len(obj["items"]),
                    "invalid_projection")
        else:
            require(obj.get("format") == DECISIONS_BOARD and isinstance(obj.get("items"), list)
                    and obj.get("count") == len(obj["items"]), "invalid_decisions")
    hint = _snapshot_row_changes(clone(env), raw, sha, which) if offset == 0 else None
    notice = None
    if offset == 0 and which == "agenda":
        notice, hint = _optional_notice(clone(env),raw,sha,hint)
    metadata = {"bridge_formats": sorted((*BOARD_FORMATS, *DECISION_VALIDATORS, *SIGNED_DIRECTORIES))} if offset == 0 else {}
    if hint:
        metadata["row_changes"] = hint
    if notice:
        metadata["row_notice"] = notice
    # Only the versioned reader understands wire offsets. SHA and size always
    # refer to the uncompressed Git blob. Keep the legacy mode byte compatible.
    wire = raw
    if live and len(raw) > PAGE:
        packed = zlib.compress(raw, 3)
        if len(packed) < len(raw):
            metadata.update(encoding="zlib", wire_size=len(packed))
            wire = packed
    require(offset < len(wire), "bad_page")
    # Trade base64 payload for optional metadata; the existing reply budget stays intact.
    reserve = 3 * ((len(encoded(metadata)) + 15) // 4) if metadata else 0
    require(reserve < PAGE, "bad_page")
    chunk = wire[offset:offset+PAGE-reserve]
    end = offset + len(chunk)
    page = dict(sha256=sha, size=len(raw), offset=offset, data=base64.b64encode(chunk).decode(),
                next=end if end < len(wire) else None, refresh="remote" if fresh else "cache")
    page.update(metadata)
    return page


def deadline_ok(value):
    """A deadline is an ISO time with its offset (the phone sends one); a time without a zone is not a deadline."""
    try:
        return isinstance(value, str) and dt.datetime.fromisoformat(value.replace("Z", "+00:00")).tzinfo is not None
    except ValueError:
        return False


def moment(value):
    """The instant of a time with its offset (deadline_ok has passed it)."""
    return dt.datetime.fromisoformat(value.replace("Z", "+00:00"))


def breaks_row(value):
    """True when the text holds a sign a reader of the Agenda's file ends a row at (Python's str.splitlines(): LF, CR,
    VT, FF, FS, GS, RS, NEL, the line separator and the paragraph separator) or another control sign; a tab stays.
    0.8.24: one such sign inside a title made a second row of its tail, and no reader could read the file after it.
    The signs are named by their numbers: none of them is visible."""
    return any((ord(c) < 32 and c != "\t") or ord(c) in (0x7F, 0x85, 0x2028, 0x2029) for c in value)


def line_ok(value, limit, empty=False):
    """One line of text for the Agenda's file, by the rule of a new task's title: a string as it is typed, trimmed, of
    at most limit signs, with no sign that ends a row and no comment marks. empty=True lets the empty string through
    (it wipes)."""
    return (isinstance(value, str) and value == value.strip() and (empty or len(value) > 0) and len(value) <= limit
            and not breaks_row(value) and "<!--" not in value and "-->" not in value)


def name_ok(value, limit):
    """A chat's name as data (it is not written into the Agenda's file): one trimmed line, not empty."""
    return (isinstance(value, str) and value == value.strip() and 0 < len(value) <= limit
            and not breaks_row(value))


def settings_ok(s):
    """The set of the automation, whole: every key, nothing besides."""
    return (isinstance(s, dict) and set(s) == {"mode", "exec_chat", "how", "plan_first", "allow", "limit"}
            and s["mode"] in ("executor", "exec_chat") and (s["exec_chat"] is None or name_ok(s["exec_chat"], 80))
            and s["how"] in ("batch", "single") and type(s["plan_first"]) is bool
            and isinstance(s["allow"], dict) and set(s["allow"]) == set(ALLOW)
            and all(type(v) is bool for v in s["allow"].values())
            and type(s["limit"]) is int and 1 <= s["limit"] <= 20)


def rule_ok(r):
    """One auto-answer rule: where (client and chat, or any), to which kind of question, which answer, after how long."""
    return (isinstance(r, dict) and set(r) == RULE_FIELDS
            and isinstance(r["id"], str) and RULE_ID.fullmatch(r["id"]) is not None
            and isinstance(r["client"], str) and CLIENT.fullmatch(r["client"]) is not None
            and (r["chat"] == "any" or name_ok(r["chat"], 80))
            and r["kind"] in ("yes_no", "recommended") and r["answer"] in ("yes", "recommended")
            and type(r["after_s"]) is int and 0 <= r["after_s"] <= 3600)


def valid_rules(req):
    """The whole set of auto-answer rules (it replaces the previous one). Like an answer to a question it names the
    list of questions the phone saw, not the board."""
    require(set(req) == RULES_FIELDS, "bad_event_fields")
    require(isinstance(req["event_id"], str) and ID.fullmatch(req["event_id"]), "bad_event_id")
    require(req["by"] == "user" and isinstance(req["device"], str)
            and re.fullmatch(r"[A-Za-z0-9_.:-]{1,100}", req["device"]), "bad_origin")
    stamp = dt.datetime.fromisoformat(req["at"].replace("Z", "+00:00"))
    require(stamp.tzinfo is not None, "bad_time")
    require(isinstance(req["seen_decisions_sha256"], str) and SHA.fullmatch(req["seen_decisions_sha256"]), "bad_source")
    require(type(req["enabled"]) is bool, "bad_enabled")
    rules = req["rules"]
    require(isinstance(rules, list) and len(rules) <= 16 and all(rule_ok(r) for r in rules)
            and len({r["id"] for r in rules}) == len(rules), "bad_rules")
    return req


def valid_decision(req):
    """An answer to a chat's choice question: positions of the chosen options, one list per question."""
    require(set(req) == DECISION_FIELDS, "bad_event_fields")
    require(isinstance(req["event_id"], str) and ID.fullmatch(req["event_id"]), "bad_event_id")
    require(req["by"] == "user" and isinstance(req["device"], str)
            and re.fullmatch(r"[A-Za-z0-9_.:-]{1,100}", req["device"]), "bad_origin")
    stamp = dt.datetime.fromisoformat(req["at"].replace("Z", "+00:00"))
    require(stamp.tzinfo is not None, "bad_time")
    require(isinstance(req["qid"], str) and QID.fullmatch(req["qid"]), "bad_qid")
    require(isinstance(req["seen_decisions_sha256"], str) and SHA.fullmatch(req["seen_decisions_sha256"]), "bad_source")
    choices = req["choices"]
    require(isinstance(choices, list) and 0 < len(choices) <= 4
            and all(isinstance(c, list) and 0 < len(c) <= 16 and len(set(c)) == len(c)
                    and all(type(i) is int and 0 <= i < 64 for i in c) for c in choices), "bad_choices")
    return req


DECISION_VALIDATORS = {DECISION: valid_decision, RULES: valid_rules}


def valid_request(req):
    require(isinstance(req, dict), "bad_event")
    fmt = req.get("format")
    require(isinstance(fmt, str), "unknown_event_format")
    if fmt in DECISION_VALIDATORS:
        return DECISION_VALIDATORS[fmt](req)
    require(fmt in BOARD_FORMATS, "unknown_event_format")
    require(set(req) == COMMON | OWN.get(fmt, ITEM), "bad_event_fields")
    require(isinstance(req["event_id"], str) and ID.fullmatch(req["event_id"]), "bad_event_id")
    require(req["by"] == "user" and re.fullmatch(r"[A-Za-z0-9_.:-]{1,100}", req["device"]), "bad_origin")
    require(re.fullmatch(r"[0-9a-f]{40}", req["seen_source_commit"]), "bad_source")
    stamp = dt.datetime.fromisoformat(req["at"].replace("Z", "+00:00"))
    require(stamp.tzinfo is not None, "bad_time")
    if fmt == DISPATCH:
        require(req["scope"] == "auto" and type(req["seen_count"]) is int and req["seen_count"] >= 0, "bad_dispatch")
    elif fmt == CREATE:
        title = req["title"]
        require(isinstance(title, str) and title == title.strip() and 0 < len(title) <= 300
                and not breaks_row(title) and "<!--" not in title and "-->" not in title, "bad_title")
        require(req["quadrant"] in ("none", "Q1", "Q2", "Q3", "Q4"), "bad_quadrant")
    elif fmt == DISPATCH_MARKED:
        anchors = req["anchors"]
        require(req["scope"] == "auto" and type(req["seen_count"]) is int and req["seen_count"] >= 0, "bad_dispatch")
        require(isinstance(anchors, list) and 0 < len(anchors) <= 50
                and all(isinstance(a, str) and ANCHOR.fullmatch(a) for a in anchors)
                and len(set(anchors)) == len(anchors), "bad_anchors")
    elif fmt == SETTINGS:
        require(settings_ok(req["settings"]), "bad_settings")
    elif fmt == STEP_VERDICT_V2:
        require(isinstance(req["anchor"], str) and ANCHOR.fullmatch(req["anchor"]), "bad_item")
        require(isinstance(req["step"], str) and STEP.fullmatch(req["step"]), "bad_step")
        require(req["seen_status"] == "submitted" and req["action"] == "rework", "bad_action")
        require(stamp.utcoffset() == dt.timedelta(0), "bad_time")
        submission = req["seen_submission_id"]
        require(isinstance(submission, str) and SUBMISSION_ID.fullmatch(submission), "bad_submission_id")
        revision = req["seen_criteria_revision"]
        require(type(revision) is int and 1 <= revision <= MAX_CRITERIA_REVISION, "bad_criteria_revision")
        note = req["note"]
        require(name_ok(note, 500) and not any(ord(c) < 32 or 127 <= ord(c) <= 159 for c in note), "bad_note")
    else:
        require(isinstance(req["anchor"], str) and ANCHOR.fullmatch(req["anchor"])
                and isinstance(req["seen_item_sha256"], str) and SHA.fullmatch(req["seen_item_sha256"]), "bad_item")
        if fmt == PAUSE:
            was, to = req["from"], req["to"]
            require(all(v == "none" or deadline_ok(v) for v in (was, to)) and was != to, "bad_pause")
            require(to == "none" or moment(to) > stamp, "bad_pause")
        elif fmt == DELETE:
            require(req["from"] == "open" and req["to"] == "deleted", "bad_delete")
        elif fmt == EDIT:
            change = req["set"]
            require(isinstance(change, dict) and len(change) > 0 and set(change) <= EDIT_KEYS, "bad_edit")
            require("title" not in change or line_ok(change["title"], 300), "bad_title")
            require("details" not in change or line_ok(change["details"], 1000, empty=True), "bad_details")
            require("product" not in change or change["product"] == "none" or line_ok(change["product"], 60), "bad_product")
            require("chat" not in change or change["chat"] == "none" or line_ok(change["chat"], 80), "bad_chat")
            require("deadline" not in change or change["deadline"] == "none" or deadline_ok(change["deadline"]),
                    "bad_deadline")
        elif fmt == SEAL:
            require(req["action"] in SEAL_ACTIONS, "bad_seal")
        elif fmt == MOVE:
            allowed = {"none","Q1","Q2","Q3","Q4"}
            require(req["from"] in allowed and req["to"] in allowed, "bad_quadrant")
        elif fmt == KIND:
            require(req["from"] in (None,"none","user","auto") and req["to"] in ("user","auto"), "bad_kind")
        elif fmt == DEADLINE:
            require(all(v == "none" or deadline_ok(v) for v in (req["from"], req["to"])) and req["from"] != req["to"],
                    "bad_deadline")
        else:
            require(req["from"] == "open" and req["to"] == "done", "bad_close")
    return req


def capture(env, req):
    journal_dir = C.capture_journal_dir(env)
    iid = "i-board-" + req["event_id"]
    h = digest(encoded(req))
    # Crash recovery: the original, immutable intent is reused if power was lost before saving the outgoing file.
    for file in reversed(J.list_files(journal_dir, "intent")):
        with open(file, "rb") as f:
            for line in f:
                record = json.loads(line)
                if record.get("intent_id") == iid:
                    require(record.get("board_request_sha256") == h and J.entry_hash(record) == record.get("entry_sha256"),
                            "event_id_conflict")
                    return record
    return J.Journal(journal_dir).append("intent", {"intent_id": iid, "session_id": J.new_id("s"), "channel":"app_action",
        "status":"captured", "sent_to_model":False, "event_id":req["event_id"], "board_request_sha256":h, "device":req["device"]})


def deliver(env, event):
    return _deliver_bytes(env, event["event_id"], encoded(event))


def _deliver_bytes(env, event_id, data, *, admit=None):
    """A disposable clone, only the explicitly named board file is ever staged. Retry means checking remote bytes again."""
    if not fixed_remote(env):
        return False
    keypath = str(home(env) / "gh_token")
    token, error = C.read_token_file(keypath)
    if error or not token:
        return False
    git = C.Git(keypath, token, env)
    remote, _ = C.capture_repo(env)
    path = "board/events/" + event_id + ".json"
    try:
        with tempfile.TemporaryDirectory(prefix="mcc-board-send-") as temp:
            repo = str(Path(temp) / "repo")
            git.ident = ["-c", "core.hooksPath=/dev/null", "-c", "user.name=MCC capture", "-c", "user.email=mcc-capture@localhost"]
            git.run(["clone", "--quiet", "--depth", "1", "--no-tags", "--single-branch", "--branch", "main", remote, repo])
            # For a scoped operation, validate the remote commit that will parent the event.
            # A concurrent change of main then makes the normal fast-forward push fail.
            may_create = admit(repo) if admit is not None else True
            old = read_board_file(repo, path, 20000)
            if old is not None:
                require(old == data, "event_id_conflict")
                return True
            require(may_create, "message_delivered_event_missing")
            C.repo_write(repo, path, data)
            git.run(["add", "--", path], repo)
            git.run(["commit", "--quiet", "-m", "MCC board action by the user", "--", path], repo)
            git.run(["push", "origin", "HEAD:refs/heads/main"], repo)
            return True
    except (OSError, C.GitError):
        return False
    finally:
        git.close()


def state_dir(env, *, step_verdict_v2=False):
    # Older APKs share the legacy outbox and may resend from their receipt path.
    folder = home(env) / "state" / ("agenda-board-v2" if step_verdict_v2 else "agenda-board")
    folder.mkdir(parents=True, exist_ok=True, mode=0o700)
    return folder


def load_local(folder, eid):
    raw = C.repo_read(str(folder), eid + ".json")
    return json.loads(raw) if raw else None


def status_or_submit(env, verb, value, peer):
    read_only_close = verb == "receipt-close-readonly"
    is_receipt = read_only_close or verb in ("receipt", "receipt-v2")
    require(verb == "submit" or is_receipt, "bad_arguments")
    require(WL.peer_ok({**env, WL.ENV_PEER: peer}), "whitelist_mismatch")
    if verb == "submit":
        require(len(value) <= PAYLOAD and re.fullmatch(r"[A-Za-z0-9_-]+", value), "bad_payload")
        req = valid_request(json.loads(base64.urlsafe_b64decode(value + "=" * (-len(value) % 4))))
        eid = req["event_id"]
    else:
        eid, req = value, None
        require(ID.fullmatch(eid), "bad_event_id")
    step_verdict_v2 = verb == "receipt-v2" or (req is not None and req["format"] == STEP_VERDICT_V2)
    folder = state_dir(env, step_verdict_v2=step_verdict_v2)
    with open(folder / ".lock", "a+b") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        event = load_local(folder, eid)
        if req and event:
            require({k:v for k,v in event.items() if k not in ("carrier","capture_intent")} == req, "event_id_conflict")
        if req and not event:
            intent = capture(env, req)
            carrier = dict(kind="app_action", journal="capture", intent_id=intent["intent_id"],
                           seq=intent["seq"], sha256=intent["entry_sha256"])
            event = dict(req, carrier=carrier, capture_intent=intent)
            C.repo_write(str(folder), eid + ".json", encoded(event), replace=True)
        if read_only_close and event is None:
            return dict(event_id=eid, status="pending", delivery="not_stored")
        require(event, "unknown_local_event")
        is_v2_event = event.get("format") == STEP_VERDICT_V2
        require(verb != "receipt-v2" or is_v2_event, "bad_receipt_format")
        require(not read_only_close or event.get("format") == CLOSE, "bad_receipt_format")
        if is_receipt:
            refresh(env)
            raw = read_board_file(clone(env), "board/receipts/" + eid + ".json", 12000)
            if raw:
                receipt = json.loads(raw)
                require(receipt.get("format") == "mcc-agenda-receipt-1" and receipt.get("event_id") == eid
                        and receipt.get("event_sha256") == digest(encoded(event)) and receipt.get("status") in STATES,
                        "receipt_mismatch")
                # The computer's own times of the receipt, each a time with its offset; a receipt of 0.8.23
                # carries none
                require(all(receipt.get(k) is None or deadline_ok(receipt[k]) for k in RECEIPT_TIMES), "bad_receipt_time")
                answer = {k: receipt[k] for k in ("event_id","status","reason") if k in receipt}
                answer.update({k: receipt[k] for k in RECEIPT_TIMES if receipt.get(k) is not None})
                return answer
        saved = C.repo_read(str(folder), eid + ".delivered")
        delivered = saved == digest(encoded(event)).encode()
        if is_receipt and (is_v2_event or read_only_close):
            # These receipt calls never submit a request that does not already have a receipt.
            return dict(event_id=eid, status="pending", delivery="delivered" if delivered else "queued")
        if not delivered:
            delivered = deliver(env, event)
            if delivered:
                C.repo_write(str(folder), eid + ".delivered", digest(encoded(event)).encode(), replace=True)
        if is_receipt:
            return dict(event_id=eid, status="pending", delivery="delivered" if delivered else "queued")
        return dict(event_id=eid, status="delivered" if delivered else "queued")


def signed_b64(value):
    require(isinstance(value, str) and 1 <= len(value) <= PAYLOAD and len(value) % 4 != 1
            and re.fullmatch(r"[A-Za-z0-9_-]+", value), "bad_signed_base64")
    decoded = base64.urlsafe_b64decode(value + "=" * (-len(value) % 4))
    require(base64.urlsafe_b64encode(decoded).decode("ascii").rstrip("=") == value, "bad_signed_base64")
    return decoded


def signed_json(raw):
    try:
        value = json.loads(raw)
        require(isinstance(value, dict) and encoded(value) == raw, "noncanonical_signed_json")
        return value
    except (ValueError, RecursionError) as exc:
        raise BoardError("noncanonical_signed_json") from exc


def valid_operator_message(inner):
    require(inner.keys() == COMMON | {"anchor", "step", "intent", "seen_item_sha256", "message_binding"}
            and all(isinstance(v, str) for v in inner.values()), "bad_message_fields")
    require(inner["by"] == "user" and deadline_ok(inner["at"]) and inner["device"].startswith("mcc-")
            and ID.fullmatch(inner["device"][4:]) and re.fullmatch(r"[a-z0-9][a-z0-9-]{0,199}", inner["anchor"])
            and re.fullmatch(r"none|s[1-9][0-9]*(?:/s[1-9][0-9]*)*", inner["step"])
            and inner["intent"] in ("nudge", "where") and SHA.fullmatch(inner["seen_item_sha256"])
            and re.fullmatch(r"[0-9a-f]{40}", inner["seen_source_commit"]) and SHA.fullmatch(inner["message_binding"]),
            "bad_message_fields")


def message_remote_file(repo, path, limit):
    """Only a regular blob in the fixed origin/main. A dirty checkout cannot supply authority or a receipt."""
    try:
        require(_trusted_origin(repo), "message_remote_unavailable")
        tree = _row_git(repo, "ls-tree", "-z", "refs/remotes/origin/main", "--", path)
        if not tree:
            return None
        match = re.fullmatch(rb"100644 blob ([0-9a-f]{40}|[0-9a-f]{64})\t" + re.escape(path.encode()) + rb"\0", tree)
        require(match, "message_remote_file_invalid")
        raw = _small_blob(repo, match[1].decode("ascii"), limit)
        require(raw is not None, "message_remote_file_invalid")
        return raw
    except (OSError, ValueError, subprocess.SubprocessError) as exc:
        raise BoardError("message_remote_unavailable") from exc


def distinct_board_keys(pairs):
    result = dict(pairs)
    require(len(result) == len(pairs), "message_ambiguous_json")
    return result


def require_message_target(repo, inner, proof):
    raw = message_remote_file(repo, BOARD_FILES["agenda"], LIMIT)
    require(raw, "message_board_unavailable")
    board = json.loads(raw, object_pairs_hook=distinct_board_keys)
    require(isinstance(board, dict) and board.get("format") == "agenda-export-1"
            and board.get("projection_format") == "mcc-phone-board-1" and board.get("scope") == "open"
            and isinstance(board.get("items"), list) and type(board.get("count")) is int
            and board["count"] == len(board["items"]), "invalid_projection")
    require(isinstance(board.get("formats"), list) and board["formats"].count(SIGNED_MESSAGE) == 1
            and isinstance(board.get("capabilities"), dict)
            and board["capabilities"].get(SIGNED_MESSAGE) == {"audience": proof["audience"]},
            "message_capability_unavailable")
    matches = [row for row in board["items"] if isinstance(row, dict) and row.get("anchor") == inner["anchor"]]
    require(len(matches) == 1, "message_target_changed")
    row = matches[0]
    current = row.get("current_step")
    require(row.get("status") == "open" and row.get("claim_active") is True
            and not row.get("withheld") and not row.get("anchor_ambiguous")
            and inner["step"] == ("none" if current is None else current)
            and row.get("item_sha256") == inner["seen_item_sha256"]
            and board.get("source_commit") == inner["seen_source_commit"]
            and isinstance(row.get("message_bindings"), dict)
            and row["message_bindings"].get(proof["key_id"]) == inner["message_binding"], "message_target_changed")


def signed_envelope(raw, fmt):
    outer = signed_json(raw)
    shape_error = {SIGNED_MESSAGE: "bad_signed_message", SIGNED_CLOSE: "bad_signed_close"}.get(fmt, "bad_signed_verdict")
    require(outer.keys() == {"format", "event_id", "request_b64", "proof"}
            and outer["format"] == fmt, shape_error)
    eid = outer["event_id"]
    require(isinstance(eid, str) and ID.fullmatch(eid), "bad_event_id")
    proof = outer["proof"]
    require(isinstance(proof, dict) and proof.keys() == {"audience", "key_id", "signature"}, "bad_signed_proof")
    require(isinstance(proof["audience"], str) and ID.fullmatch(proof["audience"])
            and isinstance(proof["key_id"], str) and SHA.fullmatch(proof["key_id"])
            and isinstance(proof["signature"], str) and re.fullmatch(r"[0-9a-f]{128}", proof["signature"]),
            "bad_signed_proof")
    request = signed_b64(outer["request_b64"])
    inner = signed_json(request)
    expected = {SIGNED_MESSAGE: MESSAGE_V2, SIGNED_CLOSE: CLOSE_V2}.get(fmt, STEP_VERDICT_V2)
    require(inner.get("format") == expected and inner.get("event_id") == eid, "bad_signed_inner")
    if fmt == SIGNED_MESSAGE:
        valid_operator_message(inner)
        # This hop checks the encoding. PC verifies the P-256 signature and live grant.
        order = 0xffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551
        sig = proof["signature"]
        require(0 < int(sig[:64], 16) < order and 0 < int(sig[64:], 16) <= order // 2, "bad_signed_proof")
    elif fmt == SIGNED_CLOSE:
        legacy = dict(inner)
        binding = legacy.pop("close_binding", None)
        require(isinstance(binding, str) and SHA.fullmatch(binding), "bad_close_binding")
        legacy["format"] = CLOSE
        valid_request(legacy)
    else:
        valid_request(inner)
    return eid, request, proof


def signed_verdict(raw):
    eid, request, _ = signed_envelope(raw, SIGNED_STEP_VERDICT)
    return eid, request


def signed_status_or_submit(env, verb, value, peer):
    require(verb in SIGNED_COMMANDS, "bad_arguments")
    require(WL.peer_ok({**env, WL.ENV_PEER: peer}), "whitelist_mismatch")
    submit, fmt = SIGNED_COMMANDS[verb]
    message = fmt == SIGNED_MESSAGE
    if submit:
        raw = signed_b64(value)
        eid, request, proof = signed_envelope(raw, fmt)
    else:
        eid = value
        require(isinstance(eid, str) and ID.fullmatch(eid), "bad_event_id")
    folder = home(env) / "state" / SIGNED_DIRECTORIES[fmt]
    folder.mkdir(parents=True, exist_ok=True, mode=0o700)
    event_file = eid + ".json"
    delivered_file = eid + ".delivered"
    with open(folder / ".lock", "a+b") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        previous = C.repo_read(str(folder), event_file)
        if submit:
            require(previous is None or previous == raw, "event_id_conflict")
            if previous is None and not message:
                C.repo_write(str(folder), event_file, raw)
        else:
            require(previous is not None, "unknown_local_event")
            raw = previous
            stored_eid, request, proof = signed_envelope(raw, fmt)
            require(stored_eid == eid, "event_id_conflict")
        event_sha = digest(raw)
        request_sha = digest(request)
        marker = event_sha.encode("ascii")
        delivered = C.repo_read(str(folder), delivered_file) == marker
        hashes = {"event_sha256": event_sha, "request_sha256": request_sha} if message else {}
        if not submit:
            fresh = refresh(env)
            path = "board/receipts/" + event_file
            if message:
                receipt_raw = message_remote_file(clone(env), path, 12000) if fresh else None
            else:
                receipt_raw = read_board_file(clone(env), path, 12000)
            if receipt_raw:
                receipt = json.loads(receipt_raw, object_pairs_hook=distinct_board_keys if message else None)
                require(isinstance(receipt, dict) and receipt.get("format") == "mcc-agenda-receipt-1"
                        and receipt.get("event_id") == eid and receipt.get("event_sha256") == event_sha
                        and receipt.get("request_sha256") == request_sha and receipt.get("status") in STATES,
                        "receipt_mismatch")
                require(all(receipt.get(k) is None or deadline_ok(receipt[k]) for k in RECEIPT_TIMES), "bad_receipt_time")
                answer_keys = ("event_id", "status", "reason", "event_sha256", "request_sha256")
                answer = {k: receipt[k] for k in answer_keys if k in receipt}
                answer.update({k: receipt[k] for k in RECEIPT_TIMES if receipt.get(k) is not None})
                return answer
            return dict(event_id=eid, status="pending", delivery="delivered" if delivered else "queued", **hashes)
        if message:
            admitted = False

            def admit(repo):
                nonlocal admitted
                require_message_target(repo, json.loads(request), proof)
                if previous is None:
                    C.repo_write(str(folder), event_file, raw)
                    require(C.repo_read(str(folder), event_file) == raw, "message_outbox_mismatch")
                admitted = True
                return not delivered

            sent = _deliver_bytes(env, eid, raw, admit=admit)
            require(admitted, "message_remote_unavailable")
            if sent and not delivered:
                C.repo_write(str(folder), delivered_file, marker, replace=True)
            return dict(event_id=eid, status="delivered" if sent or delivered else "queued", **hashes)
        # The exact signed bytes are durable before delivery and never wrapped in a local capture intent.
        if not delivered and _deliver_bytes(env, eid, raw):
            C.repo_write(str(folder), delivered_file, marker, replace=True)
            delivered = True
        return dict(event_id=eid, status="delivered" if delivered else "queued")

def main(args):
    try:
        if len(args) in (3, 4) and args[0] == "read":
            answer = snapshot(dict(os.environ), args[1], args[2], args[3] if len(args) == 4 else "agenda")
        elif len(args) == 3 and args[0] in ("submit", "receipt", "receipt-v2", "receipt-close-readonly"):
            answer = status_or_submit(dict(os.environ), *args)
        elif len(args) == 3 and args[0] in SIGNED_COMMANDS:
            answer = signed_status_or_submit(dict(os.environ), *args)
        else:
            raise BoardError("bad_arguments")
        print(json.dumps(dict(ok=True, **answer), ensure_ascii=False, separators=(",",":")))
        return 0
    except (BoardError, ValueError, TypeError, KeyError, OSError, C.GitError) as exc:
        print(json.dumps({"ok":False,"error":str(exc) if isinstance(exc, BoardError) else "board_io_or_format_error"}))
        return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
