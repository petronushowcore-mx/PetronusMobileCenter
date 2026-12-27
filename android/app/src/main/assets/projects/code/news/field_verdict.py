"""Weight five verdicts across digest events.

The digest normally uses scores to rank events. A score contributes
to a verdict only after the event passes the eligibility check.
The calculation is deterministic and independent of the clock.
"""

from __future__ import annotations

import argparse
from collections import Counter
import hashlib
import json
import math
from pathlib import Path
from typing import Any

from news_core import matches_term, normalized_title

# Earlier entries win ties.
# Check admissibility first, before considering the score.
VERDICTS: tuple[tuple[str, str, tuple[str, ...]], ...] = (
    ("admissibility", "admissibility", (
        "admissib", "admission", "prerequisite", "governance", "preventable",
        "feasible", "pause", "gate", "control as code",
    )),
    ("authority", "authority", (
        "authori", "discretion", "accountab", "signoff", "sign off", "commit",
    )),
    ("identity", "identity", (
        "provenance", "identity", "canonical", "intent", "blind", "lineage", "norm",
    )),
    ("viability", "viability", (
        "comprehension", "understanding", "confidence", "tool call", "context access",
    )),
    ("action", "action", (
        "steer", "swarm", "encircle", "encirclement", "skill", "trajectory", "tool call",
    )),
)

# Only admissibility and authority can qualify an event.
# Action, identity and viability alone cannot qualify it.
GATE_IDS = ("admissibility", "authority")

GLOSS = {
    "admissibility": "Admissibility is gaining weight. A good score alone cannot authorize an action.",
    "authority": "Authority is gaining weight. Who can approve the record matters more than who gave the best reply.",
    "identity": "Identity is gaining weight. Check provenance, intent and the canonical object before identifying two agents as the same.",
    "viability": "Viability is gaining weight. Confidence and understanding can be spent without recovering.",
    "action": "Action is gaining weight. A useful response enables the next step.",
}


def _keywords() -> dict[str, tuple[str, ...]]:
    return {verdict_id: words for verdict_id, _name, words in VERDICTS}


def _names() -> dict[str, str]:
    return {verdict_id: name for verdict_id, name, _words in VERDICTS}


def event_text(event: dict[str, Any]) -> str:
    raw = f"{event.get('title') or ''} {event.get('summary') or ''}"
    return f" {normalized_title(raw)} "


def _matches(text: str, words: tuple[str, ...]) -> bool:
    return any(matches_term(text, word) for word in words)


def _score(event: dict[str, Any]) -> float:
    value = event.get("score") or 0
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return 0.0
    try:
        return round(float(value), 2) if math.isfinite(value) and value >= 0 else 0.0
    except OverflowError:
        return 0.0


def _title(event: dict[str, Any]) -> str:
    return str(event.get("title") or "").strip()


def event_keys(events: list[dict[str, Any]]) -> list[str]:
    """Older digests can contain cards without IDs or with repeated IDs."""
    keys = [str(event.get("id") or "") for event in events]
    counts = Counter(keys)
    for index, key in enumerate(keys):
        if not key or counts[key] > 1:
            raw = json.dumps(events[index], ensure_ascii=True, sort_keys=True).encode()
            key = "entry:" + hashlib.sha256(raw).hexdigest()
            while key in counts:
                key = "entry:" + key
            keys[index] = key
    return keys


def weigh_verdicts(events: list[dict[str, Any]]) -> dict[str, Any]:
    """The same list of events always produces the same weights."""
    words = _keywords()
    names = _names()
    gate_words = tuple(word for verdict_id in GATE_IDS for word in words[verdict_id])
    prepared = []
    keys = event_keys(events)
    for index, event in enumerate(events):
        text = event_text(event)
        prepared.append({
            "index": index,
            "id": keys[index],
            "title": _title(event),
            "score": _score(event),
            "admitted": _matches(text, gate_words),
            "hits": tuple(verdict_id for verdict_id, _name, _words in VERDICTS if _matches(text, words[verdict_id])),
            "is_new": "announce type new" in text,
        })

    def sort_key(item: dict[str, Any]) -> tuple[float, str, str, int]:
        return (-item["score"], item["title"], item["id"], item["index"])

    verdicts = []
    for verdict_id, name, _words in VERDICTS:
        chosen = [item for item in prepared if item["admitted"] and verdict_id in item["hits"]]
        chosen.sort(key=sort_key)
        verdicts.append({
            "id": verdict_id,
            "name": name,
            "weight": round(sum(item["score"] for item in chosen), 2),
            "titles": [item["title"] for item in chosen if item["title"]],
            "event_ids": [item["id"] for item in chosen if item["title"]],
        })

    admitted = [item for item in prepared if item["admitted"]]
    outside = [item for item in prepared if not item["admitted"]]
    admitted.sort(key=sort_key)
    outside.sort(key=sort_key)
    action_outside = [item for item in outside if "action" in item["hits"]]
    action_outside.sort(key=sort_key)
    fresh = [item for item in admitted if item["is_new"]]
    fresh.sort(key=sort_key)

    capacity = round(sum(item["score"] for item in prepared), 2)
    burden = round(sum(item["score"] for item in admitted), 2)
    ranked = sorted(verdicts, key=lambda item: (-item["weight"], [row[0] for row in VERDICTS].index(item["id"])))
    return {
        "verdicts": verdicts,
        "ranked": [{"id": item["id"], "name": item["name"], "weight": item["weight"]} for item in ranked],
        "admitted_ids": [item["id"] for item in admitted if item["title"]],
        "admitted_titles": [item["title"] for item in admitted if item["title"]],
        "outside_titles": [item["title"] for item in outside if item["title"]],
        "action_outside_titles": [item["title"] for item in action_outside if item["title"]],
        "new_titles": [item["title"] for item in fresh if item["title"]],
        "new_weight": round(sum(item["score"] for item in fresh), 2),
        "capacity": capacity,
        "burden": burden,
        "remaining": round(capacity - burden, 2),
        "names": names,
    }


def _cite(titles: list[str]) -> str:
    if not titles:
        return "No sources contribute to this weight."
    return "Sources include " + "; ".join(f"“{title}”" for title in titles) + "."


def render_picture(result: dict[str, Any]) -> str:
    by_id = {item["id"]: item for item in result["verdicts"]}
    first, second = result["ranked"][0], result["ranked"][1]
    lines = [
        "Check eligibility before scoring. Each verdict receives the sum of scores for events "
        "that match its keywords, provided those events also match admissibility "
        "or authority keywords. Freshness, extra feeds and feed weight have no separate "
        "vote. The same events always produce the same weights. "
        f"Burden Φ = {result['burden']}. Score capacity C = {result['capacity']}. "
        f"Remaining τ = {result['remaining']}. High scores outside the eligible group cannot increase the balance.",
        "",
        "Verdict weights · "
        + "; ".join(f"{item['name']} {item['weight']}" for item in result["verdicts"])
        + ".",
        "",
        GLOSS[first["id"]] + f" The highest weight belongs to “{first['name']}” ({first['weight']}).",
        _cite(by_id[first["id"]]["titles"]),
        "",
        f"“{second['name']}” comes next with a weight of {second['weight']}. "
        + GLOSS[second["id"]],
        _cite(by_id[second["id"]]["titles"]),
        "",
        f"Eligible new events have a weight of {result['new_weight']}. "
        "The event text determines which events count as new.",
        _cite(result["new_titles"]),
        "",
    ]
    action = by_id["action"]
    if action["weight"] > 0:
        lines.append(
            f"Only eligible actions enable the next step. "
            f"Their weight is {action['weight']}."
        )
        lines.append(_cite(action["titles"]))
    else:
        lines.append(
            "No qualifying action. Swarms, external training and early stopping "
            "may affect ranking, but their contribution to the next step is zero."
        )
        lines.append(_cite(result["action_outside_titles"]))
    lines.append("")
    lines.append(
        "Each direction corresponds to a verdict. "
        "Ties follow this order. Admissibility comes first, then authority, identity, "
        "viability and action."
    )
    shown = {first["id"], second["id"], "action"}
    for item in result["verdicts"]:
        if item["id"] in shown:
            continue
        lines.append(f"“{item['name']}” has a weight of {item['weight']}. " + GLOSS[item["id"]])
        lines.append(_cite(item["titles"]))
    lines.extend([
        "",
        "Each eligible event adds its score to every matching verdict. "
        f"Φ = {result['burden']}, τ = {result['remaining']}. "
        "A high score outside the eligible group leaves τ and the budget unchanged.",
        _cite(result["outside_titles"]),
    ])
    return "\n".join(lines).rstrip() + "\n"


def load_events(path: Path) -> list[dict[str, Any]]:
    payload = json.loads(path.read_text(encoding="utf-8"))
    events = payload.get("events") if isinstance(payload, dict) else payload
    if not isinstance(events, list):
        raise ValueError(f"{path} does not contain an events list")
    return [event for event in events if isinstance(event, dict)]


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Weight verdicts in an existing digest")
    parser.add_argument("--digest", type=Path, required=True)
    parser.add_argument("--picture", type=Path, help="Output path for the narrative report")
    parser.add_argument("--json", action="store_true")
    args = parser.parse_args(argv)
    result = weigh_verdicts(load_events(args.digest))
    picture = render_picture(result)
    if args.picture:
        args.picture.write_text(picture, encoding="utf-8")
    if args.json:
        print(json.dumps(result, ensure_ascii=False, indent=2))
    else:
        print(picture, end="")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
