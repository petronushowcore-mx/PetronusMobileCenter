from __future__ import annotations

import json
import math
import sqlite3
from datetime import date, datetime
from pathlib import Path
from typing import Any

from .analysis import analyze, transactions_for_report
from .db import get_timezone_name
from .export_paths import check_output
from .util import atomic_text_output, minor_number, parse_timezone

SOURCE = "money"
SCHEMA_VERSION = "1.0"


def _base(kind: str, external_id: str, type_name: str, title: str, occurred_at: str) -> dict[str, Any]:
    return {
        "schema_version": SCHEMA_VERSION,
        "kind": kind,
        "source": SOURCE,
        "external_id": external_id,
        "domain": "finance",
        "type": type_name,
        "title": title,
        "occurred_at": occurred_at,
    }


def _transaction_events(connection: sqlite3.Connection, as_of: date) -> list[dict[str, Any]]:
    tz = parse_timezone(get_timezone_name(connection))
    result = []
    for row in transactions_for_report(connection, tz):
        if row["date"] > as_of:
            continue
        direction = "income" if row["amount_minor"] > 0 else "expense"
        title = "Income" if direction == "income" else f"Expense · {row['category']}"
        record = _base("event", f"tx-{row['fingerprint']}", "transaction", title, row["booked_at"])
        record.update(
            {
                "status": "posted",
                "tags": ["transaction", direction],
                "payload": {
                    "amount": minor_number(row["amount_minor"]),
                    "currency": row["currency"],
                    "direction": direction,
                    "category": row["category"],
                    "time_precision": row["time_precision"],
                },
            }
        )
        result.append(record)
    return result


def _attention_for_recurring(item: dict[str, Any], month: str) -> dict[str, str] | None:
    signals = []
    if item.get("due_attention"):
        signals.append(item["due_attention"])
    latest_day = item.get("latest_local_day")
    if item.get("price_change_pct") is not None and latest_day and latest_day[:7] == month:
        signals.append(
            {
                "level": "medium",
                "reason": (
                    f"The latest recurring payment is {item['price_change_pct']:.2f}% "
                    "above the median of previous payments"
                ),
                "change": f"+{item['price_change_pct']:.2f}%",
                "action": "Check the rate and update the planned amount if needed.",
            }
        )
    if not signals:
        return None
    level = "high" if any(signal["level"] == "high" for signal in signals) else "medium"
    result = {
        "level": level,
        "reason": "; ".join(signal["reason"] for signal in signals),
        "action": " ".join(signal["action"] for signal in signals),
    }
    changes = [signal["change"] for signal in signals if "change" in signal]
    if changes:
        result["change"] = ", ".join(changes)
    return result


def build_records(
    connection: sqlite3.Connection, month: str, as_of_value: str | date, *, synthetic: bool = False
) -> tuple[list[dict[str, Any]], dict[str, Any]]:
    as_of = date.fromisoformat(as_of_value) if isinstance(as_of_value, str) else as_of_value
    report = analyze(connection, month, as_of)
    currency = report["currency"]
    occurred_at = report["occurred_at"]
    records = _transaction_events(connection, as_of)

    for window in report["expense_dynamics"]:
        external_id = f"expenses-{window['days']}d-{report['as_of']}"
        record = _base(
            "metric",
            external_id,
            "expense_window",
            f"Spending over {window['days']} days",
            occurred_at,
        )
        record.update(
            {
                "value": minor_number(window["current_minor"]),
                "unit": currency,
                "payload": {
                    "days": window["days"],
                    "start": window["start"],
                    "end": window["end"],
                    "previous_amount": minor_number(window["previous_minor"]),
                    "change_pct": window["change_pct"],
                    "daily_average": minor_number(int(round(window["daily_average_minor"]))),
                },
            }
        )
        records.append(record)

    obligations = report["obligations"]
    record = _base(
        "metric", f"obligations-{month}", "monthly_obligations", f"Obligations for {month}", occurred_at
    )
    record.update(
        {
            "value": obligations["total"],
            "unit": currency,
            "payload": {
                "month": month,
                "paid": obligations["paid"],
                "remaining": obligations["remaining"],
                "discretionary": obligations["discretionary"],
                "recurring_count": obligations["count"],
            },
        }
    )
    if obligations["unallocated_minor"]:
        record["payload"]["unallocated"] = obligations["unallocated"]
    records.append(record)

    if report["income"]["present"]:
        income = _base("metric", f"income-{month}", "monthly_income", f"Income for {month}", occurred_at)
        income.update({"value": report["income"]["total"], "unit": currency})
        records.append(income)
        free = _base(
            "metric", f"free-balance-{month}", "free_balance", f"Available balance for {month}", occurred_at
        )
        free.update(
            {
                "value": report["free_balance"]["value"],
                "unit": currency,
                "payload": {
                    "formula": "income - obligations - discretionary_expenses",
                    "month": month,
                },
            }
        )
        if report["free_balance"]["minor"] < 0:
            free["attention"] = {
                "level": "high",
                "reason": "Planned obligations and other costs exceed imported income this month",
                "action": "Review obligations and optional expenses for the month.",
            }
        records.append(free)
    else:
        unavailable = _base(
            "observation",
            f"free-balance-unavailable-{month}",
            "free_balance_unavailable",
            f"Could not calculate the available balance for {month}",
            occurred_at,
        )
        unavailable.update(
            {
                "status": "insufficient_data",
                "summary": report["free_balance"]["reason"],
                "payload": {"month": month},
            }
        )
        records.append(unavailable)

    kind_names = {"mandatory": "Mandatory payment", "regular": "Recurring payment", "subscription": "Subscription"}
    for item in report["recurring"]:
        record = _base(
            "event",
            f"recurring-{item['key']}-{month}",
            "recurring_obligation",
            f"{kind_names[item['kind']]}: {item['category']}",
            item["due_at"],
        )
        record.update(
            {
                "status": item["status"],
                "due_at": item["due_at"],
                "tags": ["recurring", item["kind"]],
                "payload": {
                    "expected_amount": minor_number(item["expected_minor"]),
                    "paid_amount": minor_number(item["paid_minor"]),
                    "currency": currency,
                    "category": item["category"],
                    "recurring_kind": item["kind"],
                    "detection": item["source"],
                },
            }
        )
        if item["status"] == "needs_review":
            # Keep the planned date without issuing an automatic overdue alert in SQL.
            record["payload"]["scheduled_due_at"] = record.pop("due_at")
        attention = _attention_for_recurring(item, month)
        if attention:
            record["attention"] = attention
        records.append(record)

    for anomaly in report["anomalies"]:
        record = _base(
            "event",
            f"anomaly-{anomaly['fingerprint']}",
            "transaction_anomaly",
            f"Unusual expense · {anomaly['category']}",
            anomaly["occurred_at"],
        )
        record.update(
            {
                "tags": ["anomaly", "transaction"],
                "summary": anomaly["reason"],
                "payload": {
                    "amount": minor_number(anomaly["amount_minor"]),
                    "currency": currency,
                    "category": anomaly["category"],
                    "time_precision": anomaly["time_precision"],
                    "history_median": minor_number(anomaly["baseline_minor"]),
                    "ratio_to_median": anomaly["ratio"],
                },
                "attention": {
                    "level": anomaly["level"],
                    "reason": anomaly["reason"],
                    "change": f"x{anomaly['ratio']:.2f}",
                    "action": "Check the original payment details in your banking app.",
                },
            }
        )
        records.append(record)

    for record in records:
        payload = record.setdefault("payload", {})
        if record["type"] not in {"transaction", "transaction_anomaly"}:
            payload["time_precision"] = "day"
        if synthetic:
            payload["synthetic"] = True
            record.setdefault("tags", []).append("synthetic")
    records.sort(key=lambda item: (item["kind"], item["type"], item["external_id"]))
    _validate_records(records)
    return records, report


def _validate_records(records: list[dict[str, Any]]) -> None:
    required = {"schema_version", "kind", "source", "external_id", "domain", "type", "title", "occurred_at"}
    seen = set()
    for record in records:
        missing = required - record.keys()
        if missing:
            raise RuntimeError(f"Missing export fields {sorted(missing)}")
        identity = (record["source"], record["kind"], record["external_id"])
        if identity in seen:
            raise RuntimeError(f"Duplicate export ID {identity}")
        seen.add(identity)
        parsed = datetime.fromisoformat(record["occurred_at"].replace("Z", "+00:00"))
        if parsed.tzinfo is None:
            raise RuntimeError("occurred_at is missing a time zone")
        if record["kind"] == "metric":
            if "value" not in record or "unit" not in record:
                raise RuntimeError("Metric requires value and unit")
            if isinstance(record["value"], bool) or not isinstance(record["value"], (int, float)):
                raise RuntimeError("Metric value must be numeric")
            if not math.isfinite(record["value"]):
                raise RuntimeError("Metric value must be finite")
        if "attention" in record and record["attention"]["level"] not in {"high", "medium", "low", "none"}:
            raise RuntimeError("Invalid attention level")


def export_core(
    connection: sqlite3.Connection,
    output_path: str | Path,
    month: str,
    as_of_value: str | date,
    *,
    synthetic: bool = False,
) -> dict[str, Any]:
    databases = [row[2] for row in connection.execute("PRAGMA database_list") if row[2]]
    check_output(output_path, *databases)
    records, report = build_records(connection, month, as_of_value, synthetic=synthetic)
    target = Path(output_path)
    with atomic_text_output(target) as handle:
        for record in records:
            handle.write(json.dumps(record, ensure_ascii=False, sort_keys=True, allow_nan=False) + "\n")
    return {
        "output": str(target),
        "records": len(records),
        "transactions": report["transaction_count"],
        "metrics": sum(record["kind"] == "metric" for record in records),
        "attention": sum("attention" in record for record in records),
        "month": month,
        "as_of": report["as_of"],
    }
