from __future__ import annotations

import sqlite3
from datetime import date, datetime, timedelta
from typing import Any

from .db import get_timezone_name
from .util import (
    local_date,
    median,
    midnight,
    minor_number,
    month_bounds,
    parse_timezone,
    safe_due_date,
    stable_hash,
)


def transactions_for_report(connection: sqlite3.Connection, tz) -> list[dict[str, Any]]:
    # Legacy databases open read-only, with no table or inferred precision.
    has_precision = connection.execute(
        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'transaction_time_precision'"
    ).fetchone()
    if has_precision:
        rows = connection.execute(
            """SELECT t.*, COALESCE(p.time_precision, 'unknown') AS time_precision
               FROM transactions t LEFT JOIN transaction_time_precision p ON p.transaction_id = t.id"""
        )
    else:
        rows = connection.execute(
            "SELECT *, 'unknown' AS time_precision FROM transactions"
        )
    result = []
    for row in rows:
        item = dict(row)
        # A statement date is already a calendar day. Its placeholder midnight must not shift it.
        if item["time_precision"] == "day":
            item["date"] = date.fromisoformat(item["booked_at"][:10])
        else:
            item["date"] = local_date(item["booked_at"], tz)
        result.append(item)

    # Sort instants by time, not the spelling of their offsets. List date-only
    # entries first within their declared day, in stable import order.
    def report_order(item):
        day_only = item["time_precision"] == "day"
        instant = None if day_only else datetime.fromisoformat(item["booked_at"])
        return item["date"], not day_only, instant, item["id"]

    result.sort(key=report_order)
    return result


def _is_subscription(item: dict[str, Any]) -> bool:
    keywords = ("subscription", "spotify", "netflix", "music", "stream", "cinema")
    return item["category"] == "Subscriptions" or any(
        keyword in item["normalized_description"] for keyword in keywords
    )


def _price_change(group: list[dict[str, Any]]) -> tuple[float | None, int | None]:
    if len(group) < 3:
        return None, None
    previous = [-row["amount_minor"] for row in group[:-1]][-3:]
    baseline = median(previous)
    latest = -group[-1]["amount_minor"]
    if baseline <= 0:
        return None, int(baseline)
    change = (latest - baseline) / baseline * 100
    if latest - baseline >= 100 and change >= 5:
        return round(change, 2), int(round(baseline))
    return None, int(round(baseline))


def _manual_recurring(
    connection: sqlite3.Connection,
    expenses: list[dict[str, Any]],
    month: str,
) -> tuple[list[dict[str, Any]], set[str]]:
    result = []
    covered_groups: set[str] = set()
    # Older databases may contain repeated recurring-add calls. Keep the first ID.
    rules = connection.execute(
        """SELECT * FROM recurring WHERE id IN (
               SELECT MIN(id) FROM recurring WHERE active = 1
               GROUP BY name, normalized_match, category, expected_minor, due_day, kind
           ) ORDER BY id"""
    ).fetchall()
    # Resolve each expense once. Rule order cannot establish the purpose of a transfer.
    assigned = {row["id"]: [] for row in rules}
    disputed = {row["id"]: [] for row in rules}
    for item in expenses:
        description = item["normalized_description"]
        choices = [rule["id"] for rule in rules if rule["normalized_match"] in description]
        if not choices:
            continue
        covered_groups.add(description)
        if len(choices) == 1:
            assigned[choices[0]].append(item)
        elif item["date"].isoformat()[:7] == month:
            for candidate in choices:
                disputed[candidate].append(item["id"])

    for row in rules:
        matches = assigned[row["id"]]
        month_matches = [item for item in matches if item["date"].isoformat()[:7] == month]
        price_change, baseline = _price_change(matches)
        result.append(
            {
                "key": f"manual-{row['id']}",
                "name": row["name"],
                "category": row["category"],
                "kind": row["kind"],
                "expected_minor": row["expected_minor"],
                "ambiguous_ids": disputed[row["id"]],
                "due_day": row["due_day"],
                "matched_ids": [item["id"] for item in month_matches],
                "paid_minor": sum(-item["amount_minor"] for item in month_matches),
                "latest_minor": -matches[-1]["amount_minor"] if matches else None,
                "latest_at": matches[-1]["booked_at"] if matches else None,
                "latest_local_day": matches[-1]["date"].isoformat() if matches else None,
                "baseline_minor": baseline,
                "price_change_pct": price_change,
                "source": "manual",
            }
        )
    return result, covered_groups


def _automatic_recurring(
    expenses: list[dict[str, Any]], month: str, covered_groups: set[str]
) -> list[dict[str, Any]]:
    groups: dict[str, list[dict[str, Any]]] = {}
    for item in expenses:
        if item["normalized_description"] not in covered_groups:
            groups.setdefault(item["normalized_description"], []).append(item)
    result = []
    for normalized, group in sorted(groups.items()):
        if len(group) < 3:
            continue
        intervals = [(right["date"] - left["date"]).days for left, right in zip(group, group[1:])]
        if any(interval < 20 or interval > 40 for interval in intervals[-5:]):
            continue
        recent = group[-6:]
        # Every interval between selected transactions must be roughly one month.
        if any(not 20 <= (b["date"] - a["date"]).days <= 40 for a, b in zip(recent, recent[1:])):
            continue
        month_matches = [item for item in group if item["date"].isoformat()[:7] == month]
        latest = group[-1]
        price_change, baseline = _price_change(group)
        display_name = latest["description"].strip() or latest["category"]
        result.append(
            {
                "key": "auto-" + stable_hash(normalized)[:20],
                "name": display_name,
                "category": latest["category"],
                "kind": "subscription" if _is_subscription(latest) else "regular",
                "expected_minor": -latest["amount_minor"],
                "due_day": int(round(median([item["date"].day for item in recent]))),
                "matched_ids": [item["id"] for item in month_matches],
                "paid_minor": sum(-item["amount_minor"] for item in month_matches),
                "latest_minor": -latest["amount_minor"],
                "latest_at": latest["booked_at"],
                "latest_local_day": latest["date"].isoformat(),
                "baseline_minor": baseline,
                "price_change_pct": price_change,
                "source": "automatic",
            }
        )
    return result


def _anomalies(
    expenses: list[dict[str, Any]], month: str
) -> list[dict[str, Any]]:
    result = []
    history: dict[str, list[int]] = {}
    for item in expenses:
        # Use the same chronology as price changes, even for backfilled rows.
        name = item["normalized_description"]
        previous = history.get(name, [])
        history[name] = previous[-7:] + [-item["amount_minor"]]
        if item["date"].isoformat()[:7] != month or len(previous) < 4:
            continue
        baseline = median(previous)
        deviations = [abs(value - baseline) for value in previous]
        mad = median(deviations)
        amount = -item["amount_minor"]
        threshold = max(baseline * 3, baseline + 6 * mad, baseline + 5000)
        if baseline > 0 and amount > threshold:
            ratio = amount / baseline
            result.append(
                {
                    "transaction_id": item["id"],
                    "fingerprint": item["fingerprint"],
                    "occurred_at": item["booked_at"],
                    "time_precision": item["time_precision"],
                    "category": item["category"],
                    "amount_minor": amount,
                    "baseline_minor": int(round(baseline)),
                    "ratio": round(ratio, 2),
                    "level": "high" if ratio >= 5 else "medium",
                    "reason": (
                        f"The amount is {ratio:.2f} times the median of the previous "
                        f"{len(previous)} matching transactions"
                    ),
                }
            )
    return result


def _expense_dynamics(expenses: list[dict[str, Any]], as_of: date) -> list[dict[str, Any]]:
    result = []
    for days in (7, 30, 90):
        start = as_of - timedelta(days=days - 1)
        previous_end = start - timedelta(days=1)
        previous_start = previous_end - timedelta(days=days - 1)
        current = sum(
            -item["amount_minor"] for item in expenses if start <= item["date"] <= as_of
        )
        previous = sum(
            -item["amount_minor"]
            for item in expenses
            if previous_start <= item["date"] <= previous_end
        )
        change = round((current - previous) / previous * 100, 2) if previous else None
        result.append(
            {
                "days": days,
                "start": start.isoformat(),
                "end": as_of.isoformat(),
                "current_minor": current,
                "previous_minor": previous,
                "change_pct": change,
                "daily_average_minor": round(current / days, 2),
            }
        )
    return result


def analyze(connection: sqlite3.Connection, month: str, as_of_value: str | date) -> dict[str, Any]:
    month_bounds(month)
    if isinstance(as_of_value, str):
        try:
            as_of = date.fromisoformat(as_of_value)
        except ValueError as exc:
            raise ValueError("Use YYYY-MM-DD for as_of") from exc
    else:
        as_of = as_of_value
    tz = parse_timezone(get_timezone_name(connection))
    all_transactions = transactions_for_report(connection, tz)
    transactions = [item for item in all_transactions if item["date"] <= as_of]
    expenses = [item for item in transactions if item["amount_minor"] < 0]
    month_transactions = [
        item for item in transactions if item["date"].isoformat()[:7] == month
    ]
    currencies = sorted({item["currency"] for item in transactions})
    if len(currencies) > 1:
        raise ValueError("Use separate databases for different currencies")
    if currencies:
        currency = currencies[0]
    else:
        row = connection.execute("SELECT value FROM meta WHERE key = 'currency'").fetchone()
        currency = row["value"] if row else "PLN"

    recurring, covered = _manual_recurring(connection, expenses, month)
    recurring.extend(_automatic_recurring(expenses, month, covered))
    recurring.sort(key=lambda item: (item["due_day"], item["key"]))
    matched_ids = {tx_id for item in recurring for tx_id in item["matched_ids"]}
    obligations = sum(item["expected_minor"] for item in recurring)
    paid = sum(item["paid_minor"] for item in recurring)
    remaining = sum(
        item["expected_minor"] for item in recurring if not item["matched_ids"]
    )
    ambiguous = {tx_id for item in recurring for tx_id in item.get("ambiguous_ids", [])}
    unallocated = sum(-item["amount_minor"] for item in month_transactions if item["id"] in ambiguous)
    discretionary = sum(
        -item["amount_minor"]
        for item in month_transactions
        if item["amount_minor"] < 0 and item["id"] not in matched_ids and item["id"] not in ambiguous
    )
    incomes = [item for item in month_transactions if item["amount_minor"] > 0]
    income = sum(item["amount_minor"] for item in incomes)
    free = income - obligations - discretionary if incomes else None

    recurring_output = []
    for item in recurring:
        output = dict(item)
        due = safe_due_date(month, item["due_day"])
        output["due_at"] = midnight(due, tz)
        output["status"] = "paid" if item["matched_ids"] else "unpaid"
        if item.get("ambiguous_ids"):
            if not item["matched_ids"]:
                output["status"] = "needs_review"
            output["due_attention"] = {
                "level": "medium",
                "reason": "Multiple rules match this payment.",
                "action": "Check the payment description and refine the rules.",
            }
        elif output["status"] == "unpaid" and month == as_of.isoformat()[:7]:
            days_left = (due - as_of).days
            if days_left < 0:
                output["due_attention"] = {
                    "level": "high",
                    "reason": f"No matching payment found. Days overdue · {-days_left}",
                    "action": "Check whether the payment went through or was rescheduled.",
                }
            elif days_left <= 3:
                output["due_attention"] = {
                    "level": "medium",
                    "reason": f"Days until the next regular payment · {days_left}",
                    "action": "Check the planned charge and the remaining amount due.",
                }
        recurring_output.append(output)

    return {
        "schema_version": "1.0",
        "month": month,
        "as_of": as_of.isoformat(),
        "occurred_at": midnight(as_of, tz),
        "currency": currency,
        "transaction_count": len(transactions),
        "income": {
            "present": bool(incomes),
            "total_minor": income,
            "total": minor_number(income),
        },
        "obligations": {
            "total_minor": obligations,
            "total": minor_number(obligations),
            "paid_minor": paid,
            "paid": minor_number(paid),
            "remaining_minor": remaining,
            "remaining": minor_number(remaining),
            "unallocated_minor": unallocated,
            "unallocated": minor_number(unallocated),
            "discretionary_minor": discretionary,
            "discretionary": minor_number(discretionary),
            "count": len(recurring_output),
        },
        "free_balance": {
            "available": free is not None,
            "minor": free,
            "value": minor_number(free) if free is not None else None,
            "reason": None if free is not None else "No income imported for the selected month",
        },
        "expense_dynamics": _expense_dynamics(expenses, as_of),
        "recurring": recurring_output,
        "anomalies": _anomalies(expenses, month),
    }
