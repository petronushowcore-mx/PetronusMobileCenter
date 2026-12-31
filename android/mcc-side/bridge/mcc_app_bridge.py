#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Connect the MCC Android app to the capture service.

It is a separate file. It never edits MCC code. New records always go through the public CLI
`bash ~/mcc/mcc-capture.sh ...`, so MCC keeps its own journals. Since 0.3.0 four commands (correct,
readback-undo, trash, restore) also change the status fields of an EXISTING queue item; they do it only with
MCC's own python functions (mcc_capture.load_items / find_items / set_status / write_item / CaptureJournal),
never with own file writing, signing or transport, and never on an item that was pushed, promoted or handed
to Coura. raw_text is never changed. Nothing is ever deleted: "trash" is MCC's status "cancelled" (the file
stays) and "restore" brings it back.
It is only ever started by Termux RUN_COMMAND (OS permission com.termux.permission.RUN_COMMAND) or by hand.
It opens no port itself, never runs `push`, never reads ~/mcc/gh_token or any token file. Since 0.4.0 it can,
ONLY when the user taps a button in the app, start or stop two existing programs: llama-server through MCC's own
`mcc-model.sh <alias> --bg` / `mcc-model.sh stop`, and the optional MCP tool server `mcc_mcp.py --read-only`
(127.0.0.1:8765, no token added, no file control tools). Nothing is started on its own: no service, no hook,
no autostart.

Install (one time, by the user): ~/mcc/app-bridge/mcc_app_bridge.py   (MCC dir = parent dir, or $MCC_HOME)

Commands (one JSON object on stdout, always with "ok" and "bridge"):
  doctor                       read-only checks (python, MCC files, whisper, Download/MCC, model, MCP port, CLI flags)
  items [--limit=N]           read-only: queue items (compact), newest first
  vocab                        read-only: `mcc-capture.sh --vocab` lines
  capture-text --mode=exec --text=TEXT [--autostart]   (--mode=exec required, else refusal; 0.2 form "capture-text TEXT" still accepted)
  capture-audio --mode=exec --audio=PATH [--autostart]  --mode=exec required; 0.7.1: the app recording (Opus/Ogg only; WAV removed) -> ffmpeg -> whisper-cli (MCC's own whisper settings), then capture-text; only mcc-<time>.opus directly in MCC_APP_AUDIO_DIR (realpath, no symlink/hardlink, never vault/capture/notes/journal/ideas)
  item --id=ID                 read-only: one item in full (raw_text verbatim, normalized_text, stt_raw, history)
  correct --id=ID --text=TEXT [--autostart]
                               NEW revision: a fresh capture of TEXT through `mcc-capture.sh --text=` (MCC
                               classifies and journals it, no "yes" yet), then the old item gets status
                               "cancelled", readback_by "superseded", superseded_by=<new id>; the new one gets
                               supersedes=<old id>. Old raw_text stays verbatim. Journal: intent + action.
  readback-undo --id=ID        takes back a read-back "yes" (readback_ok false, readback_by "app_undo") while the
                               item is still queued on the phone (not pushed, not promoted, no Coura receipt).
                               Words MCC learned on that "yes" (commit_words) stay in the vocab.
                               0.6.1: a promotion_basis made by that "yes" (ok_cli_combined, readback_combined)
                               is withdrawn too (null; the old one in readback_undo_history), so the task stays
                               on the phone; a basis from --promote is kept.
  trash --id=ID                status "cancelled", readback_by "app_trash", trashed_at, trash_until (+--days=N, the user period;
                               default TRASH_DAYS from trash_period.json);
                               the file stays in the queue (MCC never pushes a cancelled item)
  restore --id=ID              undoes "trash" (only an item this bridge trashed)
  vocab-list                   read-only: the vocab as JSON (section, term, aliases, origin, uses, last_seen)
  vocab-search --q=TEXT        read-only: MCC's own search (mcc_vocab Index.exact / Index.similar) + substring
  vault-alert --install=ID --seq=N --at=MS records a failed vault password attempt (installation ID and two numbers)
                               -> termux-notification and ~/mcc/journal/vault-fail/vault-fail.jsonl. Duplicate installation and sequence return code 5.
                               The alert contains fixed text. No password, idea, token or push operation is involved.
  vocab-edit --old=TERM --term=NEW [--aliases=a,~b] [--section=S]
                               one term edited in ONE save with MCC's own mcc_vocab functions: the old line goes
                               to MCC's vocab trash (~/mcc/trash/vocab, never a hard delete), the new line is
                               checked (is_clean, ALIASES_MAX, fits) before anything is written; on any refusal
                               nothing changes. "~" before an alias = a mishearing the user confirmed.

0.2.0 (MCC 3.1.5): every task item carries its revision as MCC computes it (mcc_coura.task_revision, imported
read-only), the Coura key "mcc/task/<task_id>/rev/<rev12>", and the stored Coura receipt as MCC wrote it
(transport_fact, unmeasured_facts, held_by_key, bytes_delivered, supersedes, legacy 3.1.4 key) with MCC's own
honest words (mcc_coura.status_ru). The bridge never calls Coura itself; a retry is MCC's own `--coura <id>`.
0.4.0 (MCC 3.1.6): capture-text --source=voice-android|voice-whisper|keyboard (the phone's own recognizer sends
voice-android); stage markers in ~/mcc/capture/app-stage.json (MCC_CAPTURE_STAGE_FILE) read by `stage`;
capture-audio builds the whisper prompt in-process (mcc_capture.whisper_prompt), uses MCC's whisper_argv
(-bs 1 -bo 1 -ac, -t 6) under MCC's model lock and hands whisper_ms to MCC (MCC_CAPTURE_STT_MS); byte code is
allowed (MCC's ~/mcc/.pycache). New: stack-status, model-start [--alias=fast|medium], model-stop, mcp-start,
mcp-stop, stack-up [--mcp] (all with real health: 8080 /health, 8765 POST /mcp ping).
"""
import hashlib
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

BRIDGE_VERSION = "0.7.8"          # Approval receipts
PROTOCOL = 6
UNDO_BASIS_KINDS = ("ok_cli_combined", "readback_combined")   # bases made by the approval itself
COMMANDS = ("doctor", "items", "vocab", "capture-text", "capture-audio", "item", "correct", "readback-undo", "trash",
            "restore", "vocab-list", "vocab-search", "vocab-edit", "stage", "stack-status", "model-start", "model-stop",
            "mcp-start", "mcp-stop", "stack-up", "vault-alert", "accept-ui", "accept-ui-pair", "accept-ui-confirm",
            "accept-ui-status")
SOURCES = ("voice-android", "voice-whisper", "keyboard")
MODEL_ALIASES = ("fast", "medium")
# The app supplies a retention period explicitly. Use server defaults for older callers.
# Retention limits in days for callers that omit a period.
TRASH_DAYS = 21
TRASH_DAYS_MIN = 1
TRASH_DAYS_MAX = 3650
# 0.5.0: capabilities that are not separate commands (the app reads commands + features from doctor)
# 0.6.0: items carry the server split (tasks with after, tasks_source, after_warnings, task.subtasks),
# raw_sha256 of every record and the task proposal/priority/acceptance (MCC 3.1.8 / 3.1.8.1, read-only)
FEATURES = ("trash-365", "trash-pending", "mcp-log", "wake-lock", "server-split", "raw-sha256", "task-proposal", "task-delete-request")
FULL_TEXT_MAX = 20000
MIN_RELEASE = (3, 1, 6)   # Minimum MCC for revisions and Coura. Execution commands have separate version checks.
JOURNAL_TEXT_MAX = 16000           # Match the journal size limit in mcc_capture.
BRIDGE_WHITELIST_SHA = "37c74763e9b713ed37152a42b0d7a4d14525db554cf5e64b6f4dd34806b55bf2"  # generated by tools/gen_whitelist.py
MODE_EXEC = "exec"                   # The bridge only accepts execution mode. Ideas stay in the app.
MODE_REFUSAL = "The bridge cannot accept an idea. Ideas stay in the app vault."
WHITELIST_REFUSAL = "Record types differ between the app and MCC. All requests are refused."
MAX_TEXT = JOURNAL_TEXT_MAX         # Keep the entire recording within the journal limit.
ITEM_TEXT_MAX = 600
SAVED_RX = re.compile(r"saved(?: without parsing)?: (\S+\.json)")
CANCEL_RX = re.compile(r"cancelled: (\S+\.json)")
READBACK_OK_BY = ("yes", "llm_yes", "cli_ok")       # MCC 3.1.4+ mcc_capture.READBACK_OK_BY
FLAG_RX = re.compile(r"(--[a-z][a-z0-9-]+)")
KEEP = ("id", "created", "source", "kind", "quadrant", "product", "deadline", "deadline_raw", "summary",
        "target_agent", "tasks", "confidence", "classified", "unclear_words", "suggested_fixes",
        "pending_word_fixes", "status", "readback_ok", "readback_by", "promoted_at", "pushed_at", "classify_error",
        "supersedes", "superseded_by", "trashed_at", "trash_until", "readback_undo_at", "prev_status",
        "agent_by", "timing", "tasks_source", "after_warnings", "tasks_model", "task_trash")


def mcc_home():
    if os.environ.get("MCC_HOME"):
        return os.environ["MCC_HOME"]
    here = os.path.dirname(os.path.abspath(__file__))
    if os.path.isfile(os.path.join(os.path.dirname(here), "mcc-capture.sh")):
        return os.path.dirname(here)
    return os.path.join(os.path.expanduser("~"), "mcc")


def capture_sh():
    return os.path.join(mcc_home(), "mcc-capture.sh")


def queue_dir():
    return (os.environ.get("MCC_CAPTURE_QUEUE") or os.environ.get("MCC_CAPTURE_DIR")
            or os.path.join(mcc_home(), "capture", "queue"))


# All bridge replies pass through a single output filter before they leave this process.
# The filter redacts idea text and summaries in any field.
# It also checks free-form messages for idea IDs and the beginning of idea content.
# Keep structured identifiers such as id, supersedes and items for navigation.
# Never expose the underlying text of an idea, including through error messages.
# Do not echo a matching phone input through the top-level result.
# Return an empty string on a protected text match.
# The app can retrieve the original typed text from its own vault.
VAULT_REDACTED = "[hidden in idea vault]"
VAULT_KEEP_TOP = ("heard", "stt_raw")
VAULT_PROBE = 24                      # Characters from the beginning of protected text used as a probe.
_OWN_INPUT = []


def _norm_low(s):
    return " ".join(str(s or "").split()).lower()


def vault_marks(own=True):
    """Return idea IDs and prefixes of queued texts and summaries, including the caller's own input."""
    ids, probes = set(), set()
    try:
        q = queue_dir()
        names = [n for n in os.listdir(q) if n.endswith(".json")]
    except OSError:
        names = []
    for n in names:
        try:
            it = read_item(os.path.join(q, n))
        except (OSError, ValueError):
            continue
        if not idea_like(it):
            continue
        ids.add(str(it["id"]))
        for k in ("raw_text", "normalized_text", "summary", "stt_raw"):
            v = _norm_low(it.get(k))
            if len(v) >= 4:
                probes.add(v[:VAULT_PROBE])
    for v in (_OWN_INPUT if own else ()):
        v = _norm_low(v)
        if len(v) >= 4:
            probes.add(v[:VAULT_PROBE])
    return ids, probes


def _leaks(s, ids, probes):
    t = _norm_low(s)
    return any(p in t for p in probes) or any(i in s for i in ids)


def vault_scrub(v, ids, probes):
    if isinstance(v, dict):
        return {k: vault_scrub(x, ids, probes) for k, x in v.items()}
    if isinstance(v, list):
        return [vault_scrub(x, ids, probes) for x in v]
    if not isinstance(v, str) or v in ids or not _leaks(v, ids, probes):
        return v
    lines = v.split("\n")
    if len(lines) > 1:
        return "\n".join(VAULT_REDACTED if _leaks(ln, ids, probes) else ln for ln in lines)
    return VAULT_REDACTED


def vault_filter(obj):
    ids, probes = vault_marks()
    item = obj.get("item") if isinstance(obj.get("item"), dict) else None
    about_idea = item is not None and idea_like(item)
    if not ids and not probes and not about_idea:
        return obj
    idea_ids, idea_probes = vault_marks(own=False)
    keep, hidden = {}, False
    for k in VAULT_KEEP_TOP:
        if k not in obj:
            continue
        v = obj[k]
        if about_idea or (isinstance(v, str) and _leaks(v, idea_ids, idea_probes)):
            keep[k], hidden = "", True
        else:
            keep[k] = v
    out = vault_scrub(obj, ids, probes)
    out.update(keep)
    if hidden:
        out["vault_redacted"] = True
    return out


def emit(obj, code=0):
    obj = vault_filter(obj)
    obj.setdefault("bridge", BRIDGE_VERSION)
    obj.setdefault("protocol", PROTOCOL)
    sys.stdout.write(json.dumps(obj, ensure_ascii=False))
    sys.stdout.write("\n")
    sys.stdout.flush()
    return code


def fail(cmd, why, **extra):
    d = {"ok": False, "cmd": cmd, "error": why}
    d.update(extra)
    return emit(d, 1)


def stage_file():
    return os.environ.get("MCC_CAPTURE_STAGE_FILE") or os.path.join(mcc_home(), "capture", "app-stage.json")


def run_capture(args, timeout=600, extra_env=None):
    """the public MCC CLI; stdin closed (a read-back reply = silence = saved WITHOUT confirmation), no TTS
    (the app speaks), no autostart unless asked. 0.4.0: byte code allowed (MCC's ~/mcc/.pycache), stage
    markers go to stage_file()"""
    env = dict(os.environ, MCC_TTS_CMD="off", MCC_CAPTURE_STAGE_FILE=stage_file())
    env["MCC_WHITELIST_SHA"] = BRIDGE_WHITELIST_SHA   # The service compares this value with its own allowlist hash.
    env.pop("PYTHONDONTWRITEBYTECODE", None)
    env.update(extra_env or {})
    if "--autostart" not in args:
        env["MCC_CAPTURE_AUTOSTART"] = "0"
    args = [a for a in args if a != "--autostart"]
    p = subprocess.run(["bash", capture_sh()] + args, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                       stderr=subprocess.PIPE, timeout=timeout, env=env, close_fds=True)
    return p.returncode, p.stdout.decode("utf-8", "replace"), p.stderr.decode("utf-8", "replace")


def clip(s, n):
    s = s or ""
    return s if len(s) <= n else s[:n] + "..."


_K = []


def mcc_coura():
    """MCC's own Coura adapter, read-only use (task_revision, status_ru, HELD, ROLE, FACTS). None on 3.1.4-."""
    if not _K:
        try:
            sys.path.insert(0, mcc_home())
            import mcc_coura as K  # noqa: E402
            _K.append(K if hasattr(K, "task_revision") and hasattr(K, "status_ru") else None)
        except Exception:
            _K.append(None)
    return _K[0]


FACTS_FALLBACK = ("delivered_to_reader", "execution", "verification", "acceptance", "deployment")
RECEIPT_KEEP = ("status", "held_status", "transport_fact", "unmeasured_facts", "key", "revision", "supersedes",
                "held_by_key", "bytes_delivered", "attempt_id", "read", "dispatch", "ts", "recipient")


def receipt_view(rec, K):
    """one stored Coura receipt, as MCC wrote it, plus MCC's own wording for it. Never invents a fact:
    transport_fact is copied only if MCC wrote it; unmeasured_facts are the facts MCC does not measure."""
    if not isinstance(rec, dict):
        return None
    r = {k: rec.get(k) for k in RECEIPT_KEEP if k in rec}
    r["detail"] = clip(rec.get("detail") or "", 240) or None
    key = rec.get("key") or ""
    r["legacy_key"] = bool(key) and "/rev/" not in key            # a 3.1.4 receipt: which text went is unknown
    r["rev12"] = key.split("/rev/", 1)[1] if "/rev/" in key else None
    if not isinstance(r.get("unmeasured_facts"), list):
        r["unmeasured_facts"] = list(getattr(K, "FACTS", FACTS_FALLBACK))
    try:
        r["status_ru"] = K.status_ru(rec) if K else rec.get("status")
    except Exception:
        r["status_ru"] = rec.get("status")
    r["held"] = bool(K) and (rec.get("status") in K.HELD or rec.get("held_status") in K.HELD)
    return r


def task_view(it, K):
    t = it.get("task")
    if not isinstance(t, dict):
        return None
    # the task status exactly as recorded; the app and this bridge never set it
    d = {k: t.get(k) for k in ("task_id", "status", "capture_id", "raw_sha256", "created_at", "promoted_at")}
    # 0.6.0 (MCC 3.1.8 / 3.1.8.1): read-only extras, copied only when MCC wrote them
    for k in ("subtasks", "proposal", "status_legacy", "status_origin", "priority", "acceptance"):
        if k in t:
            d[k] = t.get(k)
    rev = None
    if K and t.get("task_id"):
        try:
            rev = K.task_revision(it)
        except Exception:
            rev = None
    d["revision"] = rev
    # The card shows the proposal revision ID and the content_digest that binds the approval.
    revs = [r for r in (t.get("revisions") or []) if isinstance(r, dict) and r.get("revision_id")]
    d["proposal_revision"] = ({"revision_id": revs[-1].get("revision_id"), "content_digest": revs[-1].get("content_digest")}
                              if revs else None)
    d["rev12"] = rev[:12] if rev else None
    d["coura_key"] = ("mcc/task/%s/rev/%s" % (t["task_id"], rev[:12])) if rev else None
    rec = receipt_view(it.get("coura"), K)
    d["coura"] = rec
    hist = it.get("coura_history")
    d["coura_history_n"] = len(hist) if isinstance(hist, list) else 0
    # was THIS revision handed? None = no receipt / unknown (3.1.4 key), True/False otherwise
    d["revision_handed"] = (None if not rec or not rev or rec.get("legacy_key") or not rec.get("revision")
                            else rec.get("revision") == rev and bool(rec.get("held")))
    if K:
        d["payload_role"] = getattr(K, "ROLE", None)            # what MCC hands: a capture proposal, not a decision
        d["target_agent_is"] = "suggestion"
        d["agenda_ref"] = None
    return d


# Filter all idea-like records, including unparsed entries, as in Kind.isIdeaLike.
# Include only the metadata needed to locate the item in the app.
IDEA_HIDDEN = ("summary", "tasks", "unclear_words", "suggested_fixes", "pending_word_fixes", "classify_error",
               "after_warnings", "deadline_raw", "product")


def idea_like(it):
    return it.get("kind") != "task"


def compact(it):
    K = mcc_coura()
    d = {k: it.get(k) for k in KEEP if k in it}
    if idea_like(it):
        for k in IDEA_HIDDEN:
            d.pop(k, None)
        d["text"] = ""
        d["text_len"] = 0
        d["vault"] = True                     # The idea text stays inside the app vault.
        d["readback_ok"] = d.get("readback_ok") is True and d.get("readback_by") in READBACK_OK_BY
        return d
    text = it.get("normalized_text") or it.get("raw_text") or ""
    d["text"] = clip(text, ITEM_TEXT_MAX)
    d["text_len"] = len(text)
    # 0.6.0: the hash of the raw text exactly as MCC computes it (mcc_capture.raw_sha256): the server split names it
    d["raw_sha256"] = hashlib.sha256((it.get("raw_text") or "").encode("utf-8")).hexdigest()
    hist = it.get("tasks_history")
    if isinstance(hist, list) and hist:
        d["tasks_history_n"] = len(hist)
    if "readback_ok" not in it and "confirmed" in it:          # 3.1.3 item, not migrated on disk yet
        d["readback_ok"] = it.get("confirmed") is True and it.get("confirmed_by") in READBACK_OK_BY
        d["readback_by"] = it.get("confirmed_by")
    # strict, as MCC 3.1.5: only a JSON true with one of MCC's yes-answers counts as a read-back yes
    d["readback_ok"] = d.get("readback_ok") is True and d.get("readback_by") in READBACK_OK_BY
    tv = task_view(it, K)
    if tv is not None:
        d["task"] = tv
    return d


def read_item(path):
    with open(path, encoding="utf-8") as f:
        it = json.load(f)
    if not isinstance(it, dict) or not it.get("id"):
        raise ValueError("Missing ID")
    return it


def cmd_items(argv):
    limit = 200
    try:
        if opt(argv, "limit") is not None:
            limit = max(1, min(1000, int(opt(argv, "limit"))))
        elif "--limit" in argv:                           # 0.2 form
            limit = max(1, min(1000, int(argv[argv.index("--limit") + 1])))
    except (ValueError, IndexError):
        return fail("items", "Invalid --limit")
    q = queue_dir()
    items, probs = [], []
    try:
        names = sorted((n for n in os.listdir(q) if n.endswith(".json") and not n.startswith(".")), reverse=True)
    except OSError as e:
        return emit({"ok": True, "cmd": "items", "items": [], "problems": ["Cannot read queue. %s" % e],
                     "total": 0})
    for n in names:
        try:
            items.append(compact(read_item(os.path.join(q, n))))
        except (OSError, ValueError) as e:
            probs.append("%s: %s" % (n, e))
    items.sort(key=lambda i: i.get("created") or "", reverse=True)
    total = len(items)
    return emit({"ok": True, "cmd": "items", "items": items[:limit], "total": total, "problems": probs})


def cmd_vocab(argv):
    code, out, err = run_capture(["--vocab"], timeout=60)
    return emit({"ok": code == 0, "cmd": "vocab", "exit": code, "lines": out.splitlines(),
                  "stderr": clip(err, 2000)}, 0 if code == 0 else 1)


def said_lines(out):
    return [ln[2:].strip() for ln in out.splitlines() if ln.startswith("> ")]


def find_saved(out, text):
    for rx in (SAVED_RX, CANCEL_RX):
        m = rx.search(out)
        if m:
            p = os.path.expanduser(m.group(1))
            if p.startswith("~/mcc/"):
                p = os.path.join(mcc_home(), p[len("~/mcc/"):])
            if os.path.isfile(p):
                return p
    q = queue_dir()
    try:
        names = sorted((n for n in os.listdir(q) if n.endswith(".json")), reverse=True)[:20]
    except OSError:
        return None
    for n in names:
        try:
            it = read_item(os.path.join(q, n))
        except (OSError, ValueError):
            continue
        if (it.get("raw_text") or "").strip() == text.strip():
            return os.path.join(q, n)
    return None


VOICE_PROMOTE_REFUSAL = "Start work on ideas in the app vault only."
IDEA_CORRECT_REFUSAL = "Edit an idea only in the app vault."


def mode_refusal(argv):
    """Require exactly one --mode=exec argument. Reject a missing, repeated or different mode.
    The refusal never carries the text."""
    ms = [a[len("--mode="):] for a in argv if isinstance(a, str) and a.startswith("--mode=")]
    if len(ms) != 1 or type(ms[0]) is not str or ms[0] != MODE_EXEC:
        return MODE_REFUSAL
    return None


def whitelist_refusal():
    """The mcc_whitelist module in MCC_HOME must be intact and match the bridge checksum."""
    try:
        sys.path.insert(0, mcc_home())
        import mcc_whitelist as W  # noqa: E402
    except Exception:
        return WHITELIST_REFUSAL
    try:
        if not W.self_ok() or W.SHA256 != BRIDGE_WHITELIST_SHA:
            return WHITELIST_REFUSAL
    except Exception:
        return WHITELIST_REFUSAL
    return None


def capture_gate(argv):
    return mode_refusal(argv) or whitelist_refusal()


def capture_text(text, argv, extra):
    why = capture_gate(argv)
    if why:
        return fail("capture", why, **{k: v for k, v in extra.items() if k == "audio"})
    text = " ".join((text or "").split())
    if not text:
        return fail("capture", "Text is empty", **extra)
    _OWN_INPUT.append(text)
    pr = getattr(mcc_capture(), "promote_request", None)
    if pr is None or pr(text) is not None:     # Promotion phrases can identify ideas. Refuse them at this boundary.
        return fail("capture", VOICE_PROMOTE_REFUSAL, **extra)
    if len(text) > MAX_TEXT:
        return fail("capture", "Text exceeds %d characters" % MAX_TEXT, **extra)
    args = ["--text=" + text, "--mode=exec"]      # "=" form: a text starting with "-" is never an option
    # Forward the mode after capture_gate accepts it. The service refuses captures without it.
    src = opt(argv, "source")
    if src is not None:
        if src not in SOURCES:
            return fail("capture", "Unknown source %s (%s)" % (src, ", ".join(SOURCES)), **extra)
        args.append("--source=" + src)
        extra["source"] = src
    if "--autostart" in argv:
        args.append("--autostart")
    else:
        args.append("--no-autostart")
    env = {}
    if extra.get("whisper_ms") is not None:
        env["MCC_CAPTURE_STT_MS"] = str(int(extra["whisper_ms"]))
    code, out, err = run_capture(args, extra_env=env)
    path = find_saved(out, text)
    item = None
    if path:
        try:
            item = compact(read_item(path))
        except (OSError, ValueError) as e:
            extra.setdefault("problems", []).append("Cannot read record. %s" % e)
    d = {"ok": code == 0 and item is not None, "cmd": "capture", "exit": code, "heard": text,
         "said": said_lines(out), "stdout_tail": clip(out[-3000:], 3000), "stderr": clip(err[-1500:], 1500),
         "item": item}
    d.update(extra)
    return emit(d, 0 if d["ok"] else 1)


def mcc_voice():
    sys.path.insert(0, mcc_home())
    import mcc_voice  # noqa: E402  (MCC's own module, read-only use)
    return mcc_voice


def whisper_prompt():
    """0.4.0: in-process (mcc_capture.whisper_prompt, no second python start); the CLI only as a fallback"""
    try:
        C = mcc_capture()
        if hasattr(C, "whisper_prompt"):
            return (C.whisper_prompt(dict(os.environ)) or "").strip()
    except Exception:
        pass
    code, out, _ = run_capture(["--whisper-prompt"], timeout=60)
    return out.strip() if code == 0 else ""


def write_stage(stage, **extra):
    try:
        C = mcc_capture()
        if hasattr(C, "write_stage"):
            C.write_stage(dict(os.environ, MCC_CAPTURE_STAGE_FILE=stage_file()), stage, **extra)
    except Exception:
        pass


class _NoLock(object):
    def __enter__(self):
        return True

    def __exit__(self, *a):
        return False


def model_lock():
    """MCC's own flock (3.1.6 mcc_capture.model_lock): whisper never runs next to a model request"""
    try:
        C = mcc_capture()
        if hasattr(C, "model_lock"):
            return C.model_lock(dict(os.environ))
    except Exception:
        pass
    return _NoLock()


# Accept only app recordings from the designated directory.
# Reject links, multiple hard links, subdirectories and paths outside that directory.
# Reject vault or journal paths and filenames outside the recording convention.
AUDIO_DIR_DEFAULT = "/storage/emulated/0/Download/MCC"
_OWN_REC = re.compile(r"^mcc-[0-9]{8}-[0-9]{6}(?: \([0-9]{1,3}\))?\.(?:opus|ogg)$")
_VAULT_PARTS = ("vault", "capture", "notes", "journal", "ideas")


def audio_dir():
    return os.environ.get("MCC_APP_AUDIO_DIR") or AUDIO_DIR_DEFAULT


def audio_path_ok(src):
    """Return (realpath, None) or (None, reason) without reading the recording."""
    if not isinstance(src, str) or not src:
        return None, "Missing recording path"
    if not _OWN_REC.match(os.path.basename(src)):
        return None, "Expected an app recording named mcc-<time>.opus"
    if os.path.islink(src):
        return None, "Path is a symbolic link"
    real = os.path.realpath(src)
    allowed = os.path.realpath(audio_dir())
    if os.path.dirname(real) != allowed:
        return None, "File is outside the recordings folder"
    low = [x.lower() for x in real.split(os.sep)]
    if any(x in _VAULT_PARTS for x in low) or real.startswith(os.path.realpath(mcc_home()) + os.sep):
        return None, "Path leads to the vault or MCC data"
    try:
        st = os.lstat(real)
    except OSError:
        return None, "File missing or inaccessible"
    import stat as _st
    if not _st.S_ISREG(st.st_mode):
        return None, "Expected a regular file"
    if st.st_nlink > 1:
        return None, "File has hard links"
    return real, None


def cmd_capture_audio(argv):
    """Accept Opus/Ogg. Decode temporary PCM for whisper-cli. Reject WAV input."""
    why = capture_gate(argv)
    if why:
        return fail("capture", why)
    src = opt(argv, "audio")
    if src is None:
        if not argv or argv[0] == "--autostart":
            return fail("capture", "Missing recording path")
        src = argv[0]
    extra = {"audio": src}
    real, bad = audio_path_ok(src)
    if bad:
        return fail("capture", "Recording rejected. " + bad, **extra)
    src = real
    if not os.path.isfile(src):
        return fail("capture", "File missing or inaccessible (termux-setup-storage). %s" % src, **extra)
    try:
        V = mcc_voice()
    except Exception as e:
        return fail("capture", "Cannot load mcc_voice. %s" % e, **extra)
    env = dict(os.environ)
    env["MCC_WHISPER_PROMPT"] = whisper_prompt() or env.get("MCC_WHISPER_PROMPT", "")
    ch = V.resolve_stt(env)
    c = ch.whisper
    if c.get("missing") and (not c.get("bin") or not c.get("model")):
        return fail("capture", "Whisper unavailable. %s" % ", ".join(c["missing"]), **extra)
    d = tempfile.mkdtemp(prefix="mcc-app-stt-")
    try:
        if not hasattr(V, "decode_for_whisper") or not V.is_audio_input(src):
            return fail("capture", "Only Opus recordings (.opus/.ogg) are supported", **extra)
        pcm, outb = os.path.join(d, "rec.pcm.wav"), os.path.join(d, "out")
        ok, why = V.decode_for_whisper(c.get("ffmpeg"), src, pcm)
        if not ok:
            return fail("capture", why, **extra)
        wav = pcm                                          # Temporary decoded audio for the recogniser.
        rms = V.wav_rms(wav)
        extra["rms"] = rms
        if rms is not None and rms < int(c.get("min_rms") or 0):
            return fail("capture", "Silence detected. Level %d < %d" % (rms, c["min_rms"]), **extra)
        if hasattr(V, "whisper_argv"):                    # MCC 3.1.6: one argv for CLI and app
            a = V.whisper_argv(c, wav, outb, V.wav_seconds(wav) if hasattr(V, "wav_seconds") else None, env)
        else:
            a = [c["bin"], "-m", c["model"], "-f", wav, "-l", "en", "-t",
                 str(c.get("threads") or 4), "-nt", "-np", "-sns", "-otxt", "-of", outb]
            if c.get("prompt"):
                a += ["--prompt", c["prompt"]]
        extra["whisper_model"] = os.path.basename(c.get("model") or "")
        write_stage("recognizing")
        with model_lock() as got:
            if not got:
                write_stage("failed", error="Model is busy")
                return fail("capture", "Model is processing another recording. Try again later.", **extra)
            t0 = time.monotonic()
            try:
                p = subprocess.run(a, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                   timeout=getattr(V, "WHISPER_TIMEOUT", 180), close_fds=True)
            except (subprocess.TimeoutExpired, OSError) as e:
                write_stage("failed", error="whisper")
                return fail("capture", "whisper-cli: %s" % e, **extra)
            extra["whisper_ms"] = int((time.monotonic() - t0) * 1000)
        raw = ""
        if os.path.isfile(outb + ".txt"):
            with open(outb + ".txt", encoding="utf-8", errors="replace") as f:
                raw = f.read()
        if not raw.strip():
            raw = p.stdout.decode("utf-8", "replace")
        extra["stt_raw"] = clip(raw, FULL_TEXT_MAX)   # Return the complete transcript to the app vault.
        if p.returncode != 0:
            return fail("capture", "whisper-cli exited with code %s. %s" % (p.returncode, clip(p.stderr.decode("utf-8", "replace")[-300:], 300)), **extra)
        text, why = V.clean_whisper(raw, c.get("prompt"))
        if not text:
            write_stage("failed", error="No speech detected")
            return fail("capture", why or "No speech detected", **extra)
        if opt(argv, "source") is None:
            argv = list(argv) + ["--source=voice-whisper"]
        return capture_text(text, argv, extra)
    finally:
        shutil.rmtree(d, ignore_errors=True)


def release_tuple(r):
    try:
        return tuple(int(x) for x in (r or "").split(".")[:3])
    except ValueError:
        return ()


def port_open(port):
    s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    s.settimeout(1.5)
    try:
        s.connect(("127.0.0.1", port))
        return True
    except OSError:
        return False
    finally:
        s.close()


def llm_health():
    try:
        with urllib.request.urlopen("http://127.0.0.1:%d/health" % llm_port(), timeout=2) as r:
            return r.status == 200
    except Exception:
        return False


def cmd_doctor(argv):
    h = mcc_home()
    checks = {"python": sys.version.split()[0], "mcc_home": h, "capture_sh": os.path.isfile(capture_sh()),
              "queue_dir": os.path.isdir(queue_dir())}
    flags, release = [], None
    if checks["capture_sh"]:
        try:
            code, out, err = run_capture(["--help"], timeout=60)
            flags = sorted(set(FLAG_RX.findall(out)))
            code, out, err = run_capture(["--version"], timeout=60)
            m = re.search(r"MCC ([0-9][0-9.]*)", out + err)
            release = m.group(1) if m else None
        except Exception as e:
            checks["capture_error"] = str(e)
    checks["mcc_release"] = release
    checks["release_ok"] = release_tuple(release) >= MIN_RELEASE
    checks["min_release"] = ".".join(map(str, MIN_RELEASE))
    checks["flags"] = flags
    K = mcc_coura()
    checks["coura"] = {
        "adapter": getattr(K, "VERSION", None) if K else None,
        "module_present": os.path.isfile(os.path.join(h, "coura_vendor", "courier.py")),
        "config_present": os.path.isfile(os.path.join(h, "state", "coura", "coura.json")),
        "enabled": (os.environ.get("MCC_COURA") or "1").strip().lower() not in ("0", "no", "off", "false"),
        "key_format": "mcc/task/<task_id>/rev/<rev12>" if K else None,
        "payload_role": getattr(K, "ROLE", None) if K else None,
        "unmeasured_facts": list(getattr(K, "FACTS", ())) if K else [],
    }
    try:
        V = mcc_voice()
        c = V.resolve_stt(dict(os.environ)).whisper
        checks["whisper"] = {"bin": bool(c.get("bin")), "model": bool(c.get("model")),
                             "missing": c.get("missing") or []}
    except Exception as e:
        checks["whisper"] = {"bin": False, "model": False, "missing": ["mcc_voice: %s" % e]}
    dl = audio_dir()
    checks["audio_dir"] = dl
    checks["audio_dir_readable"] = os.path.isdir(dl) and os.access(dl, os.R_OK | os.X_OK)
    checks["llm_8080"] = llm_health()
    checks["mcp_8765"] = port_open(8765)
    checks["stack"] = stack_view()
    try:
        C = mcc_capture()
        checks["item_functions"] = all(hasattr(C, n) for n in ITEM_FUNCS)
    except Exception as e:
        checks["item_functions"] = False
        checks["item_functions_error"] = "%s: %s" % (type(e).__name__, e)
    try:
        W = mcc_vocab()
        checks["vocab_functions"] = all(hasattr(W, n) for n in VOCAB_FUNCS)
    except Exception as e:
        checks["vocab_functions"] = False
        checks["vocab_functions_error"] = "%s: %s" % (type(e).__name__, e)
    return emit({"ok": True, "cmd": "doctor", "checks": checks, "commands": list(COMMANDS), "features": list(FEATURES)})


# =====================================================================  0.3.0: one item, corrections, trash

ITEM_FUNCS = ("load_items", "find_items", "set_status", "write_item", "CaptureJournal", "iso_z")
_C = []


def mcc_capture():
    """MCC's own capture module (3.1.5): its item functions and journal. Imported, never copied or edited."""
    if not _C:
        sys.path.insert(0, mcc_home())
        import mcc_capture as C  # noqa: E402
        missing = [n for n in ITEM_FUNCS if not hasattr(C, n)]
        if missing:
            raise RuntimeError("Missing from mcc_capture. %s" % ", ".join(missing))
        _C.append(C)
    return _C[0]


def opt(argv, name):
    """--name=value only (argv in the --opt=value form, so a text starting with "-" is never an option)"""
    pre = "--%s=" % name
    for a in argv:
        if a.startswith(pre):
            return a[len(pre):]
    return None


def one_item(C, key, cmd):
    """-> (items list, item) or raises ValueError with a reason; exact id only"""
    if not key or not re.match(r"^[A-Za-z0-9][A-Za-z0-9_.:-]{2,80}$", key):
        raise ValueError("Invalid ID")
    items, _ = C.load_items(C.queue_dir())
    found = [i for i in C.find_items(items, key) if i.get("id") == key]
    if len(found) != 1:
        raise ValueError("Record not found. %s" % key)
    return items, found[0]


def on_phone_only(it, allow_pending=False):
    """None if the item is still only on the phone and may change; else the reason why not.
    allow_pending (0.5.0, trash only): a record MCC has not classified yet may also go to the trash"""
    t = it.get("task") if isinstance(it.get("task"), dict) else {}
    if it.get("pushed_at") or it.get("status") == "pushed":
        return "Record already sent"
    if it.get("promoted_at") or t.get("promoted_at"):
        return "Work has already started on this record"
    if t.get("coura") or it.get("coura"):
        return "Already transferred to Coura"
    if it.get("status") == "queued" or (allow_pending and it.get("status") == "pending"):
        return None
    return "Record is outside the queue (status %s)" % it.get("status")


def full_view(it):
    d = compact(it)
    if idea_like(it):                         # Omit raw text and summaries for ideas.
        return d
    for k in ("raw_text", "normalized_text", "stt_raw"):
        if k in it:
            d[k] = clip(it.get(k), FULL_TEXT_MAX)
    d["raw_len"] = len(it.get("raw_text") or "")
    d["corrections"] = it.get("corrections") or []
    d["status_history"] = (it.get("status_history") or [])[-20:]
    return d


def cmd_item(argv):
    C = mcc_capture()
    try:
        _, it = one_item(C, opt(argv, "id"), "item")
    except ValueError as e:
        return fail("item", str(e))
    return emit({"ok": True, "cmd": "item", "item": full_view(it)})


def journal_action(C, it, raw, event, **fields):
    """MCC's own capture journal: an intent (the words) and an action (what was done)"""
    jn = C.CaptureJournal()
    ref = jn.intent(raw, raw, "app-bridge", it.get("id"), {"bridge": BRIDGE_VERSION, "app_event": event})
    jn.action(ref.get("intent_id"), event, capture_id=it.get("id"), **fields)
    return jn.error


def cmd_correct(argv):
    C = mcc_capture()
    text = " ".join((opt(argv, "text") or "").split())
    _OWN_INPUT.append(text)
    try:
        _, old = one_item(C, opt(argv, "id"), "correct")
    except ValueError as e:
        return fail("correct", str(e))
    if idea_like(old):                        # Avoid disclosing idea text through correction feedback.
        return fail("correct", IDEA_CORRECT_REFUSAL)
    why = on_phone_only(old)
    if why:
        return fail("correct", "Cannot correct this record. " + why)
    if not text:
        return fail("correct", "Text is empty")
    if text == " ".join((old.get("raw_text") or "").split()):
        return fail("correct", "Text is unchanged")
    # 1) the corrected text is a NEW capture through MCC's public CLI (MCC classifies, journals, asks "yes" anew)
    args = ["--text=" + text, "--autostart" if "--autostart" in argv else "--no-autostart", "--source=keyboard"]
    code, out, err = run_capture(args, timeout=600)
    path = find_saved(out, text)
    if code != 0 or not path:
        return emit({"ok": False, "cmd": "correct", "error": "Revision was not saved (code %s)" % code,
                     "exit": code, "stdout_tail": clip(out[-2000:], 2000), "stderr": clip(err[-1000:], 1000)}, 1)
    # 2) link both with MCC's own item functions; old raw_text stays as it was
    items, _ = C.load_items(C.queue_dir())
    new = [i for i in items if i.get("_path") == path or (os.path.basename(i.get("_path") or "") ==
                                                           os.path.basename(path))]
    olds = [i for i in items if i.get("id") == old.get("id")]
    if len(new) != 1 or len(olds) != 1:
        return fail("correct", "New record saved, but the link could not be written", new_path=os.path.basename(path))
    new, old = new[0], olds[0]
    now = C.iso_z()
    new["supersedes"] = old["id"]
    C.write_item(C.queue_dir(), new)
    C.set_status(old, "cancelled", readback_ok=False, readback_by="superseded", superseded_by=new["id"],
                 superseded_at=now, prev_status=old.get("status"))
    C.write_item(C.queue_dir(), old)
    jerr = journal_action(C, old, text, "capture_superseded", superseded_by=new["id"], old_raw_len=len(
        old.get("raw_text") or ""))
    return emit({"ok": True, "cmd": "correct", "exit": code, "heard": text, "said": said_lines(out),
                 "item": compact(new), "superseded": compact(old), "journal_error": jerr,
                 "stdout_tail": clip(out[-3000:], 3000), "stderr": clip(err[-1500:], 1500)})


def cmd_readback_undo(argv):
    C = mcc_capture()
    try:
        _, it = one_item(C, opt(argv, "id"), "readback-undo")
    except ValueError as e:
        return fail("readback-undo", str(e))
    why = on_phone_only(it)
    if why:
        return fail("readback-undo", "Cannot undo confirmation. " + why)
    if not (it.get("readback_ok") is True and it.get("readback_by") in READBACK_OK_BY):
        return fail("readback-undo", "No confirmation found")
    was = it.get("readback_by")
    it["readback_ok"] = False
    it["readback_by"] = "app_undo"
    it["readback_undo_at"] = C.iso_z()
    rec = {"ts": it["readback_undo_at"], "was": was}
    # 0.6.1: since MCC 3.1.8 the combined mode turns the approval into promotion_basis (ok_cli_combined /
    # readback_combined); taking the approval back must take that basis back too, or the task would still leave the
    # phone. A basis of its own (promote_*: the user took it into work) is kept. The old basis stays in the history.
    pb = it.get("promotion_basis")
    if isinstance(pb, dict) and pb.get("kind") in UNDO_BASIS_KINDS:
        rec["promotion_basis_was"] = pb
        it["promotion_basis"] = None
    it.setdefault("readback_undo_history", []).append(rec)
    C.write_item(C.queue_dir(), it)
    jerr = journal_action(C, it, it.get("raw_text") or "", "capture_readback_undo", was=was)
    return emit({"ok": True, "cmd": "readback-undo", "item": compact(it), "journal_error": jerr,
                 "note": "Words learned during confirmation stay in Vocabulary"})


def cmd_trash(argv):
    import datetime as dt
    C = mcc_capture()
    try:
        _, it = one_item(C, opt(argv, "id"), "trash")
    except ValueError as e:
        return fail("trash", str(e))
    why = on_phone_only(it, allow_pending=True)
    if why:
        return fail("trash", "Cannot move to Trash. " + why)
    days = TRASH_DAYS
    raw = opt(argv, "days")
    if raw is not None:
        try:
            days = int(raw)
        except ValueError:
            return fail("trash", "Invalid number of days. %s" % raw)
        if days < TRASH_DAYS_MIN or days > TRASH_DAYS_MAX:
            return fail("trash", "Retention must be between %d and %d days" % (TRASH_DAYS_MIN, TRASH_DAYS_MAX))
    now = C.iso_z()
    until = (dt.datetime.now(dt.timezone.utc) + dt.timedelta(days=days)).strftime("%Y-%m-%dT%H:%M:%SZ")
    C.set_status(it, "cancelled", readback_by="app_trash", trashed_at=now, trash_until=until,
                 prev_status=it.get("status"), prev_readback={"ok": it.get("readback_ok"),
                                                              "by": it.get("readback_by")}, readback_ok=False)
    C.write_item(C.queue_dir(), it)
    jerr = journal_action(C, it, it.get("raw_text") or "", "capture_trashed", trash_until=until)
    return emit({"ok": True, "cmd": "trash", "item": compact(it), "journal_error": jerr, "trash_days": days})


def cmd_restore(argv):
    C = mcc_capture()
    try:
        _, it = one_item(C, opt(argv, "id"), "restore")
    except ValueError as e:
        return fail("restore", str(e))
    if it.get("status") != "cancelled" or it.get("readback_by") != "app_trash":
        return fail("restore", "Record is outside the app trash")
    prev = it.get("prev_readback") if isinstance(it.get("prev_readback"), dict) else {}
    ok = prev.get("ok") is True and prev.get("by") in READBACK_OK_BY
    C.set_status(it, it.get("prev_status") or "queued", readback_ok=ok, readback_by=prev.get("by"),
                 restored_at=C.iso_z())
    for k in ("trashed_at", "trash_until", "prev_readback"):
        it.pop(k, None)
    if isinstance(it.get("task_trash"), dict):                  # 0.7.0: a task trashed by mcc-exec task-delete
        tt = dict(it.pop("task_trash"), restored_at=C.iso_z(), restored_by="app_bridge")
        it.setdefault("task_trash_history", []).append(tt)
    C.write_item(C.queue_dir(), it)
    jerr = journal_action(C, it, it.get("raw_text") or "", "capture_restored")
    return emit({"ok": True, "cmd": "restore", "item": compact(it), "journal_error": jerr})


# =====================================================================  0.3.0: vocab editing (MCC's mcc_vocab)

VOCAB_FUNCS = ("Vocab", "Entry", "SECTIONS", "norm", "is_clean", "ALIASES_MAX")
_W = []


def mcc_vocab():
    if not _W:
        sys.path.insert(0, mcc_home())
        import mcc_vocab as W  # noqa: E402  (MCC's own module, imported, never copied or edited)
        missing = [n for n in VOCAB_FUNCS if not hasattr(W, n)]
        if missing:
            raise RuntimeError("Missing from mcc_vocab. %s" % ", ".join(missing))
        _W.append(W)
    return _W[0]


def vocab_env():
    env = dict(os.environ)
    env.setdefault("MCC_HOME", mcc_home())
    return env


def entry_view(e):
    return {"section": e.section, "term": e.term, "aliases": list(e.aliases), "origin": e.origin,
            "uses": int(e.uses or 0), "last_seen": e.last_seen}


def cmd_vocab_list(argv):
    W = mcc_vocab()
    v = W.Vocab.load(vocab_env(), seed=False)
    return emit({"ok": True, "cmd": "vocab-list", "sections": list(W.SECTIONS),
                 "entries": [entry_view(e) for e in v.entries()], "problems": v.problems})


def cmd_vocab_search(argv):
    W = mcc_vocab()
    q = (opt(argv, "q") or "").strip()
    if not q:
        return fail("vocab-search", "Search is empty")
    v = W.Vocab.load(vocab_env(), seed=False)
    idx = v.index()
    hits, seen = [], set()

    def add(e, how, score):
        if id(e) not in seen:
            seen.add(id(e))
            hits.append(dict(entry_view(e), match=how, score=score))
    for e in idx.exact(q):
        add(e, "exact", 1.0)
    for e, variant, score in idx.similar(q, n=10):
        add(e, "similar", score)
    nq = W.norm(q)
    for e in v.entries():
        if any(nq in W.norm(x.lstrip("~")) for x in [e.term] + list(e.aliases)):
            add(e, "substring", 0.5)
    return emit({"ok": True, "cmd": "vocab-search", "q": q, "entries": hits[:50]})


def cmd_vocab_edit(argv):
    W = mcc_vocab()
    old = (opt(argv, "old") or "").strip()
    term = (opt(argv, "term") or "").strip()
    raw_aliases = opt(argv, "aliases")
    section = (opt(argv, "section") or "").strip() or None
    if not old or not term:
        return fail("vocab-edit", "Both --old and --term are required")
    if section is not None and section not in W.SECTIONS:
        return fail("vocab-edit", "Section " + ", ".join(W.SECTIONS))
    if not W.is_clean(term):
        return fail("vocab-edit", "Term rejected. Check for empty or excessive length, commas, tabs or confidential information.")
    v = W.Vocab.load(vocab_env(), seed=False)
    cur = [e for e in v.entries() if W.norm(e.term) == W.norm(old)]
    if len(cur) != 1:
        return fail("vocab-edit", "Unknown term %s" % old)
    e = cur[0]
    clash = [x for x in v.entries() if x is not e and W.norm(x.term) == W.norm(term)]
    if clash:
        return fail("vocab-edit", "Term %s already exists (%s.tsv)" % (term, clash[0].section))
    aliases = list(e.aliases) if raw_aliases is None else []
    if raw_aliases is not None:
        for a in raw_aliases.split(","):
            a = a.strip()
            if not a:
                continue
            if not W.is_clean(a.lstrip("~")):
                return fail("vocab-edit", "Variant %s is empty, too long or contains invalid characters" % a)
            if W.norm(a.lstrip("~")) == W.norm(term) or any(W.norm(a.lstrip("~")) == W.norm(b.lstrip("~")) for b in aliases):
                continue
            other = [x for x in v.entries() if x is not e and W.norm(x.term) == W.norm(a.lstrip("~"))]
            if other:
                return fail("vocab-edit", "Variant %s is already a term (%s.tsv)" % (a.lstrip("~"), other[0].section))
            aliases.append(a)
    if len(aliases) > W.ALIASES_MAX:
        return fail("vocab-edit", "At most %d variants allowed" % W.ALIASES_MAX)
    sec = section or e.section
    new = W.Entry(term, aliases, e.uses, e.last_seen, "cli" if e.origin == "seed" else e.origin, sec)
    before = new.line()
    if (e.term, list(e.aliases), e.section) == (new.term, list(new.aliases), new.section):
        return fail("vocab-edit", "No changes")
    # in memory first: replace, check the size caps, only then write (trash copy of the old line + one save)
    pos = v.sections[e.section].index(e)
    v.sections[e.section].remove(e)
    if sec == e.section:
        v.sections[sec].insert(pos, new)
    else:
        v.sections[sec].append(new)
    if not v.fits(sec):
        return fail("vocab-edit", "Vocabulary size limit reached (%s.tsv)" % sec)
    v.dirty.update({e.section, sec})
    tp = v._to_trash(e.section, [e.line()], "edit")
    v.save()
    return emit({"ok": True, "cmd": "vocab-edit", "old": entry_view(e), "entry": entry_view(new), "line": before,
                 "trash": tp.replace(mcc_home().rstrip("/"), "~/mcc")})


# =====================================================================  0.4.0: stage, model and MCP server (user taps only)

def cmd_stage(argv):
    """read-only: the stage marker MCC writes while a capture runs"""
    p = stage_file()
    try:
        with open(p, encoding="utf-8") as f:
            st = json.loads(f.read(4000) or "{}")
    except (OSError, ValueError):
        st = None
    return emit({"ok": True, "cmd": "stage", "stage": st})


def state_dir():
    return os.path.join(mcc_home(), "state")


def llm_port():
    try:
        return int(os.environ.get("MCC_PORT") or 8080)
    except ValueError:
        return 8080


def mcp_port():
    try:
        return int(os.environ.get("MCC_MCP_PORT") or 8765)
    except ValueError:
        return 8765


def http_ok(url, data=None, timeout=2.0):
    """(status or None, body) for 127.0.0.1 only"""
    h = {"Host": "127.0.0.1"}
    if data is not None:
        h.update({"Content-Type": "application/json", "Accept": "application/json, text/event-stream"})
    req = urllib.request.Request(url, data=data, headers=h, method="POST" if data is not None else "GET")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, r.read(4000).decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        return e.code, ""
    except Exception:
        return None, ""


def mcp_health():
    """real MCP check: POST /mcp {"method":"ping"} -> 200 with a JSON-RPC result. 401/403 = runs, wants a token
    (set by the user, the app never adds one). "other" = the port answers, but not as an MCP server."""
    body = json.dumps({"jsonrpc": "2.0", "id": 1, "method": "ping"}).encode()
    code, text = http_ok("http://127.0.0.1:%d/mcp" % mcp_port(), body)
    if code == 200 and '"result"' in text:
        return "up"
    if code in (401, 403):
        return "token"
    if code is not None or port_open(mcp_port()):
        return "other"
    return "down"


def mcp_pidfile():
    return os.path.join(state_dir(), "mcc_mcp.pid")


def pid_cmdline(pid):
    try:
        with open("/proc/%d/cmdline" % pid, "rb") as f:
            return f.read().replace(b"\0", b" ").decode("utf-8", "replace")
    except OSError:
        return ""


def app_mcp_pid():
    """the pid this bridge started (state/mcc_mcp.pid), only while it is still mcc_mcp.py"""
    try:
        with open(mcp_pidfile(), encoding="utf-8") as f:
            pid = int(f.read().split()[0])
    except (OSError, ValueError, IndexError):
        return None
    return pid if "mcc_mcp.py" in pid_cmdline(pid) else None


def stack_view():
    by_app = app_mcp_pid() is not None
    llm = "up" if llm_health() else ("busy" if port_open(llm_port()) else "down")
    return {"llm_8080": llm, "mcp_8765": mcp_health(), "mcp_by_app": by_app,
            "mcp_mode": "read-only" if by_app else None}


def cmd_stack_status(argv):
    return emit({"ok": True, "cmd": "stack-status", "stack": stack_view()})


def wait_for(fn, seconds):
    end = time.monotonic() + seconds
    while True:
        if fn():
            return True
        if time.monotonic() >= end:
            return False
        time.sleep(0.5)


def model_sh():
    return os.path.join(mcc_home(), "mcc-model.sh")


def wait_opt(argv, default):
    try:
        return max(0, min(600, int(opt(argv, "wait") or default)))
    except ValueError:
        return default


def run_quiet(a, timeout=120):
    p = subprocess.run(a, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                       timeout=timeout, close_fds=True)
    return p.returncode, p.stdout.decode("utf-8", "replace") + p.stderr.decode("utf-8", "replace")


def cmd_model_start(argv):
    """MCC's own start path `mcc-model.sh <alias> --bg`, only if 8080 is down (mcc-model.sh stops a running
    model first, so a healthy one is never touched). --wait=N: seconds to wait for /health (default 0: the app
    polls stack-status and shows progress)."""
    alias = opt(argv, "alias") or "fast"
    if alias not in MODEL_ALIASES:
        return fail("model-start", "Unknown model %s" % alias)
    if llm_health():
        return emit({"ok": True, "cmd": "model-start", "started": False, "already": True, "stack": stack_view()})
    if port_open(llm_port()):
        return fail("model-start", "Port 8080 is busy and /health is unavailable. The model may still be loading or another "
                    "application is using the port. Nothing was started.", stack=stack_view())
    if not os.path.isfile(model_sh()):
        return fail("model-start", "Missing %s" % model_sh())
    code, out = run_quiet(["bash", model_sh(), alias, "--bg"])
    if code != 0:
        return fail("model-start", "mcc-model.sh exited with code %d" % code, said=clip(out[-1500:], 1500))
    wl = wake_lock()
    healthy = wait_for(llm_health, wait_opt(argv, 0))
    return emit({"ok": True, "cmd": "model-start", "started": True, "alias": alias, "healthy": healthy, "wake_lock": wl,
                 "said": clip(out[-1500:], 1500), "stack": stack_view()})


def cmd_model_stop(argv):
    """MCC's own `mcc-model.sh stop` (it stops only its own llama-server)"""
    if not os.path.isfile(model_sh()):
        return fail("model-stop", "Missing %s" % model_sh())
    code, out = run_quiet(["bash", model_sh(), "stop"])
    d = {"ok": code == 0, "cmd": "model-stop", "exit": code, "said": clip(out[-1500:], 1500), "stack": stack_view()}
    return emit(d, 0 if d["ok"] else 1)


def cmd_mcp_start(argv):
    """`python mcc_mcp.py --read-only` in the background (127.0.0.1:8765, no token added, file control OFF),
    log ~/mcc/state/mcc_mcp.log, pid ~/mcc/state/mcc_mcp.pid. Only when the user taps it; never on its own."""
    st = mcp_health()
    if st in ("up", "token"):
        return emit({"ok": True, "cmd": "mcp-start", "started": False, "already": True, "stack": stack_view()})
    if st == "other":
        return fail("mcp-start", "Port 8765 is already in use. Nothing was started.", stack=stack_view())
    srv = os.path.join(mcc_home(), "mcc_mcp.py")
    if not os.path.isfile(srv):
        return fail("mcp-start", "Missing %s" % srv)
    os.makedirs(state_dir(), exist_ok=True)
    log = open(os.path.join(state_dir(), "mcc_mcp.log"), "ab")
    try:
        pr = subprocess.Popen([sys.executable, srv, "--read-only"], stdin=subprocess.DEVNULL, stdout=log,
                              stderr=log, close_fds=True, start_new_session=True, cwd=mcc_home())
    finally:
        log.close()
    with open(mcp_pidfile(), "w", encoding="utf-8") as f:
        f.write("%d\n" % pr.pid)
    wl = wake_lock()
    wait_for(lambda: pr.poll() is not None or mcp_health() in ("up", "token"), wait_opt(argv, 15))
    code = pr.poll()
    healthy = code is None and mcp_health() in ("up", "token")
    d = {"ok": healthy, "cmd": "mcp-start", "started": True, "healthy": healthy, "pid": pr.pid,
         "mode": "read-only", "log": "~/mcc/state/mcc_mcp.log", "wake_lock": wl, "stack": stack_view()}
    if not healthy:
        tail = log_tail(os.path.join(state_dir(), "mcc_mcp.log"))
        d["said"] = tail
        if code is not None:
            d["error"] = "Server exited immediately (code %d). %s" % (code, last_line(tail) or "See ~/mcc/state/mcc_mcp.log")
        else:
            d["error"] = "Server started but /mcp did not respond within %d seconds. %s" % (
                wait_opt(argv, 15), last_line(tail) or "See ~/mcc/state/mcc_mcp.log")
    return emit(d, 0 if healthy else 1)


def log_tail(path, n=1500):
    """0.5.0: the end of a log for the app's error message"""
    try:
        with open(path, "rb") as f:
            f.seek(0, 2)
            size = f.tell()
            f.seek(max(0, size - n))
            return f.read().decode("utf-8", "replace")
    except OSError:
        return ""


def last_line(text):
    lines = [x.strip() for x in (text or "").splitlines() if x.strip()]
    return clip(lines[-1], 300) if lines else ""


def wake_lock():
    """0.5.0: `termux-wake-lock` (best effort) keeps the Termux service alive after the RUN_COMMAND call ends,
    so Android does not kill the background servers with it. Release it in Termux with `termux-wake-unlock`."""
    import shutil
    exe = shutil.which("termux-wake-lock")
    if not exe:
        return False
    try:
        subprocess.Popen([exe], stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                         close_fds=True, start_new_session=True)
        return True
    except OSError:
        return False


def cmd_mcp_stop(argv):
    """stops ONLY the server this bridge started (pid file + cmdline must still be mcc_mcp.py)"""
    import signal
    pid = app_mcp_pid()
    if pid is None:
        if mcp_health() == "down":
            return emit({"ok": True, "cmd": "mcp-stop", "stopped": False, "already": True, "stack": stack_view()})
        return fail("mcp-stop", "The server on port 8765 was started outside the app. Stop it where it was launched.",
                    stack=stack_view())
    os.kill(pid, signal.SIGTERM)
    gone = wait_for(lambda: "mcc_mcp.py" not in pid_cmdline(pid), 5)
    if not gone:
        os.kill(pid, signal.SIGKILL)
        gone = wait_for(lambda: "mcc_mcp.py" not in pid_cmdline(pid), 3)
    if gone:
        try:
            os.remove(mcp_pidfile())
        except OSError:
            pass
    return emit({"ok": gone, "cmd": "mcp-stop", "stopped": gone, "pid": pid, "stack": stack_view()},
                0 if gone else 1)


def _quiet(fn, args):
    import io
    real, buf = sys.stdout, io.StringIO()
    sys.stdout = buf
    try:
        fn(args)
    finally:
        sys.stdout = real
    try:
        return json.loads(buf.getvalue().strip().splitlines()[-1])
    except (ValueError, IndexError):
        return {"ok": False, "error": "No response"}


def cmd_stack_up(argv):
    """Start all brings up the model if port 8080 is down and the MCP server with --mcp. Return both results.
    The app then polls stack-status for /health and /mcp."""
    steps = {"model": _quiet(cmd_model_start, [a for a in argv if a.startswith("--alias=")] + ["--wait=0"])}
    if "--mcp" in argv:
        steps["mcp"] = _quiet(cmd_mcp_start, [])
    ok = all(v.get("ok") for v in steps.values())
    return emit({"ok": ok, "cmd": "stack-up", "steps": steps, "stack": stack_view()}, 0 if ok else 1)


# Vault alerts

VAULT_FAIL_FORMAT = "mcc-vault-fail-2"       # Includes the random installation ID introduced in 0.7.5.
VAULT_FAIL_TEXT = "Incorrect vault password entered. Ignore this alert if that was you."   # Fixed alert text with no user data.
VAULT_ALERT_OK = "vault-alert-ok seq="
VAULT_ALERT_DUP = "vault-alert-dup seq="      # An existing (install, seq, at) journal entry indicates prior delivery.
VAULT_ALERT_CONFLICT = "vault-alert-conflict seq="
VAULT_DUP_RC = 5
VAULT_CONFLICT_RC = 6
_VA_SEQ = r"([1-9][0-9]{0,17})"       # Positive canonical sequence without leading zeros.
_VA_AT = r"(0|[1-9][0-9]{0,17})"       # Canonical timestamp, including zero.
_VA_ARG = (re.compile(r"--install=([0-9a-f]{16})\Z"), re.compile(r"--seq=" + _VA_SEQ + r"\Z"), re.compile(r"--at=" + _VA_AT + r"\Z"))
_VA_LINE = re.compile(r'\{"f":"mcc-vault-fail-2","kind":"wrong_password","install":"([0-9a-f]{16})","seq":' + _VA_SEQ + r',"at":' + _VA_AT + r'\}\Z')


def vault_fail_file():
    return os.path.join(mcc_home(), "journal", "vault-fail", "vault-fail.jsonl")


def vault_fail_line(install, seq, at):
    return '{"f":"%s","kind":"wrong_password","install":"%s","seq":%d,"at":%d}' % (VAULT_FAIL_FORMAT, install, seq, at)


def vault_alert_args(argv):
    """Require --install=16hex --seq=N --at=MS in order, without duplicates or line breaks.
    Reject any other data before it reaches the bridge."""
    if len(argv) != 3:
        raise ValueError("Expected vault-alert --install=ID --seq=N --at=MS")
    m = [rx.match(a) for rx, a in zip(_VA_ARG, argv)]
    if not all(m) or int(m[1].group(1)) < 1:
        raise ValueError("Use 16 hex digits for install and decimal digits without leading zeros for seq and at. seq must be at least 1.")
    return m[0].group(1), int(m[1].group(1)), int(m[2].group(1))


def _vault_fail_parse(data):
    """Return (facts, clean) with (install, seq) keys. Foreign or non-ASCII lines make clean false."""
    facts, clean = {}, True
    try:
        text = data.decode("ascii")
    except UnicodeDecodeError:
        text, clean = data.decode("ascii", "replace"), False
    for ln in text.splitlines():
        if not ln.strip():
            continue
        m = _VA_LINE.match(ln)
        if not m:
            clean = False
            continue
        facts.setdefault((m.group(1), int(m.group(2))), int(m.group(3)))
    return facts, clean


def vault_fail_append(install, seq, at):
    """Append under flock and fsync. Move an invalid journal to quarantine by renaming it.
    Rebuild from valid records only, retaining the original.
    Return new, dup for a matching timestamp or conflict for the same key with a different timestamp."""
    import fcntl
    path = vault_fail_file()
    d = os.path.dirname(path)
    os.makedirs(d, exist_ok=True)
    if os.path.exists(path) and not os.path.isfile(path):
        os.rename(path, "%s.quarantine-%d" % (path, int(time.time() * 1000)))
    with open(path, "a+b") as f:
        fcntl.flock(f, fcntl.LOCK_EX)
        f.seek(0)
        facts, clean = _vault_fail_parse(f.read())
        if not clean:
            q = "%s.quarantine-%d" % (path, int(time.time() * 1000))
            tmp = path + ".part"
            with open(tmp, "wb") as t:
                t.write("".join(vault_fail_line(i, s_, a) + "\n" for (i, s_), a in sorted(facts.items())).encode("ascii"))
                t.flush()
                os.fsync(t.fileno())
            shutil.copyfile(path, q)             # the corrupt original stays as quarantine (copy, never deleted)
            os.replace(tmp, path)
            return vault_fail_append(install, seq, at)
        have = facts.get((install, seq))
        if have is not None:
            return "dup" if have == at else "conflict"
        f.seek(0, os.SEEK_END)
        f.write((vault_fail_line(install, seq, at) + "\n").encode("ascii"))
        f.flush()
        os.fsync(f.fileno())
        return "new"


def vault_notify():
    """Send fixed text through termux-notification via argv without a shell. Return (ok, reason)."""
    exe = os.environ.get("MCC_TERMUX_NOTIFICATION") or shutil.which("termux-notification")
    if not exe:
        return False, "Missing termux-notification (pkg install termux-api)"
    try:
        r = subprocess.run([exe, "--id", "mcc-vault-fail", "--title", "MCC Vault", "--content", VAULT_FAIL_TEXT,
                            "--priority", "max"], stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                           stderr=subprocess.DEVNULL, timeout=15)
    except (OSError, subprocess.TimeoutExpired) as e:
        return False, type(e).__name__
    return r.returncode == 0, "rc=%d" % r.returncode


def cmd_vault_alert(argv):
    try:
        install, seq, at = vault_alert_args(argv)
    except ValueError as e:
        return fail("vault-alert", str(e))
    ok, why = vault_notify()                     # Report notification and journalling separately.
    try:
        state = vault_fail_append(install, seq, at)
    except (OSError, ValueError) as e:
        return fail("vault-alert", "Unable to write alert log. %s" % type(e).__name__, notified=ok, seq=seq)
    if not ok:
        return fail("vault-alert", "Termux notification failed. %s" % why, journaled=True, seq=seq)
    if state == "conflict":
        return emit({"ok": False, "cmd": "vault-alert", "seq": seq, "notified": True, "conflict": True,
                     "mark": VAULT_ALERT_CONFLICT + str(seq)}, VAULT_CONFLICT_RC)
    if state == "dup":
        return emit({"ok": False, "cmd": "vault-alert", "seq": seq, "notified": True, "dup": True,
                     "mark": VAULT_ALERT_DUP + str(seq)}, VAULT_DUP_RC)
    return emit({"ok": True, "cmd": "vault-alert", "seq": seq, "journaled_new": True, "notified": True,
                 "mark": VAULT_ALERT_OK + str(seq)})


# Application consent records
# The app signs the record using its non-exportable Android Keystore ECDSA P-256 key.
# Termux holds only the public key (state/app-accept.pub) and the bridge itself refuses a record without a valid signature, a
# phrase outside the allowed set or an invisible character. The app supplies its public key via stdin. Pairing is pending until
# the owner enters the displayed code in Termux with accept-ui-confirm --code=. Allow one live approval per
# task_id+sha (a second one = duplicate, not journaled); a revoke must name a journaled approve and cancels all of that task+sha.

UI_ACCEPT_FORMAT = "mcc-app-accept-2"     # Must match the server and the Android app.
UI_PUB_FORMAT = "mcc-app-accept-pub-2"    # = mcc_agenda.UI_PUB_FORMAT
UI_PHRASE_MAX = 40                        # Keep in sync with mcc_agenda.UI_PHRASE_MAX and UiYes.PHRASE_MAX.
UI_SIGNED = ("f", "id", "action", "source", "input", "task_id", "revision_id", "proposal_sha", "phrase", "at", "ref")
_UI_SOURCES = {"button": ("button",), "chat_ui": ("keyboard", "voice")}
_UI_ID = r"([A-Za-z0-9][A-Za-z0-9_.:-]{0,199})"
_UI_ARG = (("id", re.compile(r"--id=([0-9a-f]{32})\Z")), ("action", re.compile(r"--action=(approve|reject|revoke)\Z")),
           ("source", re.compile(r"--source=(button|chat_ui)\Z")), ("input", re.compile(r"--input=(button|keyboard|voice)\Z")),
           ("task_id", re.compile(r"--task=" + _UI_ID + r"\Z")), ("revision_id", re.compile(r"--revision=" + _UI_ID + r"\Z")),
           ("proposal_sha", re.compile(r"--sha=([0-9a-f]{64})\Z")), ("phrase", re.compile(r"--phrase-hex=((?:[0-9a-f]{2}){0,160})\Z")),
           ("at", re.compile(r"--at=(0|[1-9][0-9]{0,17})\Z")), ("ref", re.compile(r"--ref=((?:[0-9a-f]{32})?)\Z")),
           ("sig", re.compile(r"--sig=([0-9a-f]{128})\Z")))
UI_ACCEPT_OK = "accept-ui-ok id="
UI_ACCEPT_DUP = "accept-ui-dup id="        # An approval for this task and hash is already active.
UI_ACCEPT_APPLIED = "accept-ui-applied id="  # A withdrawal after MCC applies the approval has no effect.


# Verify ECDSA P-256 signatures with SHA-256 using Python alone. The private key lives only in the
# app (Android Keystore, non-exportable); Termux and MCC hold just the public key. Signature = r||s (64 bytes, low-s).
_P256_P = 0xffffffff00000001000000000000000000000000ffffffffffffffffffffffff
_P256_B = 0x5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b
_P256_N = 0xffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551
_P256_G = (0x6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296,
           0x4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5)


def _p256_add(P, Q):
    if P is None:
        return Q
    if Q is None:
        return P
    p = _P256_P
    if P[0] == Q[0]:
        if (P[1] + Q[1]) % p == 0:
            return None
        lam = (3 * P[0] * P[0] - 3) * pow(2 * P[1], -1, p) % p
    else:
        lam = (Q[1] - P[1]) * pow(Q[0] - P[0], -1, p) % p
    x = (lam * lam - P[0] - Q[0]) % p
    return x, (lam * (P[0] - x) - P[1]) % p


def _p256_mul(k, P):
    R = None
    for bit in bin(k)[2:]:
        R = _p256_add(R, R)
        if bit == "1":
            R = _p256_add(R, P)
    return R


def p256_point(pub):
    """65-byte uncompressed point 04||X||Y on P-256 (not infinity) -> (x, y), else None"""
    if not (isinstance(pub, (bytes, bytearray)) and len(pub) == 65 and pub[0] == 4):
        return None
    x, y = int.from_bytes(pub[1:33], "big"), int.from_bytes(pub[33:], "big")
    p = _P256_P
    if not (0 <= x < p and 0 <= y < p) or (y * y - (x * x * x - 3 * x + _P256_B)) % p != 0:
        return None
    return x, y


def p256_verify(pub, msg, sig):
    """True only for a valid low-s ECDSA-P256-SHA256 signature r||s (64 bytes) of msg under pub (65-byte point)"""
    Q = p256_point(pub)
    if Q is None or not (isinstance(sig, (bytes, bytearray)) and len(sig) == 64):
        return False
    n = _P256_N
    r, s = int.from_bytes(sig[:32], "big"), int.from_bytes(sig[32:], "big")
    if not (1 <= r < n and 1 <= s <= n // 2):          # low-s only: one valid signature per (key, message, k)
        return False
    e = int.from_bytes(hashlib.sha256(msg).digest(), "big")
    w = pow(s, -1, n)
    X = _p256_add(_p256_mul(e * w % n, _P256_G), _p256_mul(r * w % n, Q))
    return X is not None and X[0] % n == r


def ui_pub_code(pub):
    """Return the short pairing code shown in both the app and Termux, using 12 hexadecimal digits of
    SHA-256("mcc-app-accept-2 pub\\n" + point), as xxxx-xxxx-xxxx"""
    h = hashlib.sha256(b"mcc-app-accept-2 pub\n" + bytes(pub)).hexdigest()[:12]
    return "%s-%s-%s" % (h[:4], h[4:8], h[8:12])


# Reject Unicode categories Cf, Cc, Zl and Zp and the listed filler code points in a single-line reply.
# Consent phrases occupy one line. Reject LF even though it is allowed in multiline messages.
_N02_FILLERS = frozenset((0x3164, 0xFFA0, 0x115F, 0x1160, 0x2800, 0x034F, 0x17B4, 0x17B5))


def n02_filtered(cp):
    import unicodedata
    if unicodedata.category(chr(cp)) in ("Cf", "Cc", "Zl", "Zp"):
        return True
    return cp in _N02_FILLERS or 0x180B <= cp <= 0x180F or 0xFE00 <= cp <= 0xFE0F or 0xE0000 <= cp <= 0xE007F


def ui_phrase_clean(ph):
    """Require NFC and reject filtered characters such as U+0085, U+2028, U+202E, U+200B, DEL and LF."""
    import unicodedata
    return isinstance(ph, str) and unicodedata.normalize("NFC", ph) == ph and not any(n02_filtered(ord(c)) for c in ph)


# Use the same closed word list and normalization as mcc.core.accept.UiConsent.
UI_YES_WORDS = ("yes",)
UI_NO_WORDS = ("no", "cancel")


def ui_consent_kind(ph):
    """= UiConsent.classify(text, null): 'yes' | 'no' | None (unclear)"""
    raw = ph.strip() if isinstance(ph, str) else ""
    if not raw or len(raw) > UI_PHRASE_MAX or "?" in raw:
        return None
    n = raw.lower().rstrip(".!").strip()
    return "yes" if n in UI_YES_WORDS else ("no" if n in UI_NO_WORDS else None)


def ui_accept_file():
    """Use the MCC journal directory (mcc_exec.ui_accept_file), separate from the vault and captures."""
    return os.path.join(mcc_home(), "journal", "app-accept", "app-accept.jsonl")


def ui_accept_key_file():
    """Store only the app's public key here, as in mcc_exec.ui_accept_key_file."""
    return os.path.join(mcc_home(), "state", "app-accept.pub")


def ui_canonical(e):
    """= mcc_agenda.ui_canonical = UiRecord.canonical: the bytes the app signs"""
    return ("\n".join([UI_ACCEPT_FORMAT] + ["%s" % e.get(k) for k in UI_SIGNED])).encode("utf-8")


def ui_pub_read():
    """-> the pub file dict {"f","pub","state","code"} or None (absent / not a regular file / not ours); O_NOFOLLOW"""
    import stat as _st
    try:
        fd = os.open(ui_accept_key_file(), os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0))
    except OSError:
        return {"bad": True} if os.path.lexists(ui_accept_key_file()) else None     # a symlink is never followed
    try:
        if not _st.S_ISREG(os.fstat(fd).st_mode):
            return {"bad": True}
        with os.fdopen(fd, "rb") as f:
            fd = None
            d = json.loads(f.read(4096).decode("utf-8"))
    except (OSError, ValueError, UnicodeDecodeError):
        return {"bad": True}
    finally:
        if fd is not None:
            os.close(fd)
    if not (isinstance(d, dict) and d.get("f") == UI_PUB_FORMAT and d.get("state") in ("pending", "confirmed")
            and isinstance(d.get("pub"), str) and re.match(r"04[0-9a-f]{128}\Z", d["pub"])
            and p256_point(bytes.fromhex(d["pub"])) is not None):
        return {"bad": True}
    return d


def ui_pub_write(pub_hex, state):
    """atomic: a new file next to it (0600, O_EXCL|O_NOFOLLOW), fsync, rename over the pub file"""
    p = ui_accept_key_file()
    d = os.path.dirname(p)
    if os.path.islink(d):
        raise OSError("The state directory is a symbolic link")
    os.makedirs(d, exist_ok=True)
    tmp = os.path.join(d, ".app-accept.pub.%s.tmp" % os.urandom(8).hex())
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0), 0o600)
    with os.fdopen(fd, "w", encoding="ascii") as f:
        json.dump({"f": UI_PUB_FORMAT, "pub": pub_hex, "state": state, "code": ui_pub_code(bytes.fromhex(pub_hex))}, f)
        f.flush()
        os.fsync(f.fileno())
    os.rename(tmp, p)


def ui_accept_args(argv):
    """exactly the 11 options in this order, once each; the shape rules of mcc_agenda.ui_record_problem.
    -> the record dict or ValueError"""
    if len(argv) != len(_UI_ARG):
        raise ValueError("Expected accept-ui " + " ".join("--%s=" % rx.pattern[2:].split("=")[0] for _, rx in _UI_ARG))
    e = {"f": UI_ACCEPT_FORMAT}
    for (name, rx), a in zip(_UI_ARG, argv):
        m = rx.match(a) if isinstance(a, str) else None
        if not m:
            raise ValueError("accept-ui received invalid argument %s" % name)
        e[name] = m.group(1)
    try:
        e["phrase"] = bytes.fromhex(e["phrase"]).decode("utf-8")
    except (ValueError, UnicodeDecodeError):
        raise ValueError("accept-ui requires a UTF-8 phrase")
    ph = e["phrase"]
    if len(ph) > UI_PHRASE_MAX or not ui_phrase_clean(ph):
        raise ValueError("accept-ui requires one line of at most %d characters without invisible characters" % UI_PHRASE_MAX)
    if e["input"] not in _UI_SOURCES.get(e["source"], ()):
        raise ValueError("accept-ui input does not match the source")
    if e["source"] == "chat_ui" and not ph.strip():
        raise ValueError("accept-ui requires a phrase for chat_ui")
    if e["source"] == "button" and ph:
        raise ValueError("accept-ui does not accept a phrase for button input")
    if (e["action"] == "revoke") != bool(e["ref"]):
        raise ValueError("accept-ui requires ref for revoke only")
    if e["action"] == "revoke" and e["source"] != "button":
        raise ValueError("Revoke using the button only")
    if e["source"] == "chat_ui" and ui_consent_kind(ph) != {"approve": "yes", "reject": "no"}.get(e["action"]):
        raise ValueError("Phrase outside the consent list")
    e["at"] = int(e["at"])
    return e


def ui_mcc_applied(task_id, approve_ids):
    """Return the approval ID if MCC applied this task and hash, or None. Read only the queue entry for
    the task's current proposal.acceptance whose carrier.ref = <approve id>#<idempotency_key> (user_da_message_id)."""
    q = queue_dir()
    try:
        names = [n for n in os.listdir(q) if n.endswith(".json") and not n.startswith(".")]
    except OSError:
        return None
    for n in names:
        try:
            it = read_item(os.path.join(q, n))
        except (OSError, ValueError):
            continue
        t = it.get("task") if isinstance(it.get("task"), dict) else {}
        if t.get("task_id") != task_id:
            continue
        acc = (t.get("proposal") or {}).get("acceptance") if isinstance(t.get("proposal"), dict) else None
        if not isinstance(acc, dict):
            continue
        c = ((acc.get("authority") or {}).get("carrier") or {}) if isinstance(acc.get("authority"), dict) else {}
        r, k = c.get("ref") if isinstance(c, dict) else None, acc.get("idempotency_key")
        if isinstance(r, str) and isinstance(k, str) and r.endswith("#" + k) and r[:-(len(k) + 1)] in approve_ids:
            return r[:-(len(k) + 1)]
    return None


class ui_exec_lock(object):
    """Use the same lock as mcc_exec.exec_lock (~/mcc/capture/exec.lock). A withdrawal is checked
    against «applied» and journaled while MCC can not apply. Order: exec.lock, then the journal lock (MCC never takes the
    journal lock). No capture dir -> no MCC executor -> nothing to wait for. Symlinked capture dir -> refused."""

    def __enter__(self):
        import fcntl
        self.f = None
        d = os.path.join(mcc_home(), "capture")
        if os.path.islink(d):
            raise OSError("The capture directory is a symbolic link")
        if not os.path.isdir(d):
            return self
        fd = os.open(os.path.join(d, "exec.lock"), os.O_RDWR | os.O_CREAT | getattr(os, "O_NOFOLLOW", 0), 0o600)
        self.f = os.fdopen(fd, "a+")
        fcntl.flock(self.f.fileno(), fcntl.LOCK_EX)
        return self

    def __exit__(self, *a):
        if self.f is not None:
            self.f.close()
        return False


def cmd_accept_ui(argv):
    import fcntl
    try:
        e = ui_accept_args(argv)
    except ValueError as ex:
        return fail("accept-ui", str(ex))
    kd = ui_pub_read()
    if kd is None or kd.get("bad"):
        return fail("accept-ui", "Missing app approval key. Pair first with accept-ui-pair.")
    if kd["state"] != "confirmed":
        return fail("accept-ui", "Pairing pending. Check code %s in the app and run accept-ui-confirm in Termux with "
                    "--code=<code from app>" % kd["code"], code=kd["code"], paired="pending")
    if not p256_verify(bytes.fromhex(kd["pub"]), ui_canonical(e), bytes.fromhex(e["sig"])):
        return fail("accept-ui", "App signature missing. The record did not come from the app UI.")
    if e["action"] != "revoke":
        return _accept_ui_journal(e, kd)
    try:
        with ui_exec_lock():                         # Prevent MCC from applying the approval between the check and the journal entry.
            return _accept_ui_journal(e, kd)
    except OSError as ex:
        return fail("accept-ui", "Cannot lock MCC for revocation (%s)" % ex.__class__.__name__)


def _accept_ui_journal(e, kd):
    import fcntl
    path = ui_accept_file()
    if any(os.path.islink(d) for d in (os.path.dirname(os.path.dirname(path)), os.path.dirname(path))):
        return fail("accept-ui", "The approval log at journal/app-accept must be a regular directory, not a symbolic link.")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    if os.path.islink(path) or (os.path.exists(path) and not os.path.isfile(path)):
        return fail("accept-ui", "Approval log is not a regular file")
    line = json.dumps({k: e[k] for k in UI_SIGNED + ("sig",)}, ensure_ascii=False, separators=(",", ":"))
    try:
        fd = os.open(path, os.O_RDWR | os.O_CREAT | os.O_APPEND | getattr(os, "O_NOFOLLOW", 0), 0o600)
    except OSError as ex:
        return fail("accept-ui", "Cannot open the approval log. %s" % ex.__class__.__name__)
    with os.fdopen(fd, "r+b") as f:
        fcntl.flock(f, fcntl.LOCK_EX)
        f.seek(0)
        old = []
        for ln in f.read().decode("utf-8", "replace").splitlines():
            try:
                o = json.loads(ln)
            except ValueError:
                continue
            if isinstance(o, dict) and o.get("f") == UI_ACCEPT_FORMAT:
                old.append(o)
        if any(o.get("id") == e["id"] for o in old):
            return emit({"ok": True, "cmd": "accept-ui", "id": e["id"], "dup": True, "mark": UI_ACCEPT_OK + e["id"]})
        key = (e["task_id"], e["proposal_sha"])
        # Track active approvals in journal order. Withdrawal cancels all prior approvals for that task and hash.
        # Only signed lines of this task count: a forged line can not block an honest approval.
        pub = bytes.fromhex(kd["pub"])
        approves, live = {}, {}
        for o in old:
            if o.get("task_id") != e["task_id"] or not (isinstance(o.get("sig"), str) and re.match(r"[0-9a-f]{128}\Z", o["sig"])
                                                        and p256_verify(pub, ui_canonical(o), bytes.fromhex(o["sig"]))):
                continue
            ok = (o.get("task_id"), o.get("proposal_sha"))
            if o.get("action") == "approve":
                approves[o.get("id")] = ok
                live.setdefault(ok, o.get("id"))
            elif o.get("action") == "revoke" and o.get("ref") in approves:
                live.pop(approves[o["ref"]], None)
        if e["action"] == "approve" and key in live:
            return emit({"ok": True, "cmd": "accept-ui", "id": e["id"], "dup": "task_sha", "of": live[key],
                         "mark": UI_ACCEPT_DUP + e["id"]})
        if e["action"] == "revoke":
            if approves.get(e["ref"]) != key:
                return fail("accept-ui", "No approval for this task and SHA in the journal")
            # Report an applied approval without journalling a revocation.
            done = ui_mcc_applied(e["task_id"], {i for i, k in approves.items() if k == key})
            if done:
                return emit({"ok": True, "cmd": "accept-ui", "id": e["id"], "applied": done,
                             "mark": UI_ACCEPT_APPLIED + e["id"]})
        f.seek(0, os.SEEK_END)
        f.write((line + "\n").encode("utf-8"))
        f.flush()
        os.fsync(f.fileno())
    return emit({"ok": True, "cmd": "accept-ui", "id": e["id"], "action": e["action"], "mark": UI_ACCEPT_OK + e["id"],
                 "code": kd["code"]})


def cmd_accept_ui_pair(argv):
    """Read the app's public key (65-byte P-256 point, 130 hex characters on stdin). A new key becomes pending. A known key returns
    its state. A different key replaces a pending key with a new code. A confirmed key requires a manual reset.
    Always answers the short code, which the owner compares with the app and types into accept-ui-confirm."""
    if argv != ["--pub-stdin"]:
        return fail("accept-ui-pair", "Expected accept-ui-pair --pub-stdin (public key on one line of 130 hex characters)")
    pub = (sys.stdin.readline() or "").strip()
    if not (re.match(r"04[0-9a-f]{128}\Z", pub) and p256_point(bytes.fromhex(pub)) is not None):
        return fail("accept-ui-pair", "Expected a P-256 point on stdin as 130 hex digits starting with 04")
    code = ui_pub_code(bytes.fromhex(pub))
    d = ui_pub_read()
    if d is not None and d.get("bad"):
        return fail("accept-ui-pair", "Approval key file is invalid. Inspect it manually.")
    if d is not None and d["pub"] == pub:
        return emit({"ok": True, "cmd": "accept-ui-pair", "paired": d["state"], "code": code})
    if d is not None and d["state"] == "confirmed":
        return fail("accept-ui-pair", "Another approval key is already confirmed in Termux (code %s). Replacement is manual only." % d["code"],
                    code=d["code"])
    try:
        ui_pub_write(pub, "pending")
    except OSError as ex:
        return fail("accept-ui-pair", "Key was not saved. %s" % ex)
    return emit({"ok": True, "cmd": "accept-ui-pair", "paired": "pending", "code": code})


def cmd_accept_ui_confirm(argv):
    """Require the owner to enter the code shown in the app manually in Termux. Only the pending key's code confirms it.
    The app never calls this (not in its command list)."""
    m = re.match(r"--code=([0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4})\Z", argv[0]) if len(argv) == 1 else None
    if not m:
        return fail("accept-ui-confirm", "Expected accept-ui-confirm --code=xxxx-xxxx-xxxx (code from app)")
    d = ui_pub_read()
    if d is None or d.get("bad"):
        return fail("accept-ui-confirm", "Missing approval key. Select Yes in the app to pair first.")
    if d["code"] != m.group(1) or ui_pub_code(bytes.fromhex(d["pub"])) != m.group(1):
        return fail("accept-ui-confirm", "Code mismatch. The Termux key has code %s. If your app shows another code, "
                    "do not confirm this key." % d["code"], code=d["code"])
    if d["state"] == "confirmed":
        return emit({"ok": True, "cmd": "accept-ui-confirm", "paired": "confirmed", "code": d["code"]})
    try:
        ui_pub_write(d["pub"], "confirmed")
    except OSError as ex:
        return fail("accept-ui-confirm", "Not saved. %s" % ex)
    return emit({"ok": True, "cmd": "accept-ui-confirm", "paired": "confirmed", "code": d["code"]})


def cmd_accept_ui_status(argv):
    """Show the state and short code of the approval key in Termux for comparison with the app."""
    if argv:
        return fail("accept-ui-status", "No arguments allowed")
    d = ui_pub_read()
    if d is None:
        return emit({"ok": True, "cmd": "accept-ui-status", "paired": "none"})
    if d.get("bad"):
        return fail("accept-ui-status", "Approval key file is invalid")
    return emit({"ok": True, "cmd": "accept-ui-status", "paired": d["state"], "code": d["code"]})


def main(argv):
    if not argv:
        return fail("?", "Missing command. Choose from " + " | ".join(COMMANDS) + "")
    cmd, rest = argv[0], argv[1:]
    try:
        if cmd == "doctor":
            return cmd_doctor(rest)
        if cmd == "items":
            return cmd_items(rest)
        if cmd == "vocab":
            return cmd_vocab(rest)
        if cmd in ("capture-text", "capture-audio") and capture_gate(rest):
            return fail("capture", capture_gate(rest))
        if cmd == "capture-text":
            t = opt(rest, "text")
            if t is None:
                if not rest or rest[0] == "--autostart":
                    return fail("capture", "Missing text")
                t = rest[0]
            return capture_text(t, rest, {})
        if cmd == "capture-audio":
            return cmd_capture_audio(rest)
        if cmd == "item":
            return cmd_item(rest)
        if cmd == "correct":
            return cmd_correct(rest)
        if cmd == "readback-undo":
            return cmd_readback_undo(rest)
        if cmd == "trash":
            return cmd_trash(rest)
        if cmd == "restore":
            return cmd_restore(rest)
        if cmd == "vocab-list":
            return cmd_vocab_list(rest)
        if cmd == "vocab-search":
            return cmd_vocab_search(rest)
        if cmd == "vocab-edit":
            return cmd_vocab_edit(rest)
        if cmd == "stage":
            return cmd_stage(rest)
        if cmd == "stack-status":
            return cmd_stack_status(rest)
        if cmd == "model-start":
            return cmd_model_start(rest)
        if cmd == "model-stop":
            return cmd_model_stop(rest)
        if cmd == "mcp-start":
            return cmd_mcp_start(rest)
        if cmd == "mcp-stop":
            return cmd_mcp_stop(rest)
        if cmd == "stack-up":
            return cmd_stack_up(rest)
        if cmd == "vault-alert":
            return cmd_vault_alert(rest)
        if cmd == "accept-ui":
            return cmd_accept_ui(rest)
        if cmd == "accept-ui-pair":
            return cmd_accept_ui_pair(rest)
        if cmd == "accept-ui-confirm":
            return cmd_accept_ui_confirm(rest)
        if cmd == "accept-ui-status":
            return cmd_accept_ui_status(rest)
        return fail(cmd, "Unknown command")
    except subprocess.TimeoutExpired as e:
        return fail(cmd, "Time limit exceeded. %s" % e)
    except Exception as e:                                # always one JSON line for the app
        return fail(cmd, "%s: %s" % (type(e).__name__, e))


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
