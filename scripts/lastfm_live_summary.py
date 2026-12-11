#!/usr/bin/env python3
"""Summarize Last.fm live observations without treating partial evidence as coverage."""
from __future__ import annotations

import json
import sys
from pathlib import Path
from typing import Any

EXPECTED_SCENARIOS = set(range(1, 13))
EXPECTED_TAGS = (
    "indie pop", "alternative rock", "trap", "house", "neo soul", "jazz fusion",
    "death metal", "black metal", "baroque", "indie folk", "dark ambient", "post-punk",
)
METRIC_KEYS = (
    "raw_rows",
    "rows_with_mbid",
    "accepted_hints",
    "editorial_raw",
    "editorial_verified",
    "mbid_intersection",
    "selected",
    "requests",
)


def _number(row: dict[str, Any], key: str) -> int:
    value = row.get(key, 0)
    return value if isinstance(value, int) and not isinstance(value, bool) and value >= 0 else 0


def classify(rows: list[dict[str, Any]], configured: bool, malformed: int = 0) -> str:
    scenarios = [row.get("scenario") for row in rows]
    def valid_row(row: dict[str, Any]) -> bool:
        if not (
            isinstance(row.get("scenario"), int)
            and not isinstance(row.get("scenario"), bool)
            and isinstance(row.get("tag"), str)
            and 0 < len(row.get("tag").strip()) <= 80
            and isinstance(row.get("status"), str)
            and row.get("status") in {
                "success", "denied", "rate_limited", "unavailable", "timeout"
            }
            and isinstance(row.get("editorial_status"), str)
            and row.get("editorial_status") in {
                "not_requested", "success", "unavailable_or_timeout"
            }
        ):
            return False
        metrics = (
            "raw_rows", "rows_with_mbid", "accepted_hints", "editorial_raw",
            "editorial_verified", "mbid_intersection", "selected", "requests",
        )
        if any(not isinstance(row.get(key), int) or isinstance(row.get(key), bool)
               or row.get(key) < 0 for key in metrics):
            return False
        if (
            row["raw_rows"] > 50
            or row["rows_with_mbid"] > row["raw_rows"]
            or row["accepted_hints"] > row["rows_with_mbid"]
            or row["accepted_hints"] > 50
            or row["editorial_verified"] > row["editorial_raw"]
            or row["editorial_raw"] > 40
            or row["mbid_intersection"] > min(row["accepted_hints"], row["editorial_verified"])
            or row["selected"] > row["mbid_intersection"]
            or row["selected"] > 24
            or row["requests"] > 1
        ):
            return False
        # The transport records the actual response status (or None if no
        # response was obtained). A local cache/backoff must never count as
        # live success, and failed HTTP responses cannot contain track rows.
        http_status = row.get("http_status")
        if "http_status" not in row or (
            http_status is not None and
            (type(http_status) is not int or not 100 <= http_status <= 599)
        ):
            return False
        if row["requests"] == 0 and http_status is not None:
            return False
        if row["status"] == "success" and (row["requests"] != 1 or http_status != 200):
            return False
        if http_status != 200 and (row["raw_rows"] or row["rows_with_mbid"]):
            return False
        if row["accepted_hints"] == 0 and row["editorial_status"] != "not_requested":
            return False
        if row["accepted_hints"] > 0 and row["editorial_status"] == "not_requested":
            return False
        if row["editorial_status"] != "success" and any(
            row[key] for key in ("editorial_raw", "editorial_verified", "mbid_intersection", "selected")
        ):
            return False
        if row["status"] != "success" and (
            row["accepted_hints"] or row["selected"] or row["mbid_intersection"]
        ):
            return False
        return True

    valid_rows = all(valid_row(row) for row in rows)
    complete = (
        malformed == 0
        and valid_rows
        and len(rows) == len(EXPECTED_SCENARIOS)
        and set(scenarios) == EXPECTED_SCENARIOS
        and all(row["tag"] == EXPECTED_TAGS[row["scenario"] - 1] for row in rows)
    )
    if configured:
        return "not_configured" if not rows and malformed == 0 else "incomplete"
    if not complete:
        return "incomplete"

    successful = sum(row.get("status") == "success" for row in rows)
    selected = sum(_number(row, "selected") for row in rows)
    mbid_intersections = sum(_number(row, "mbid_intersection") for row in rows)
    editorial_requested = sum(row.get("editorial_status") != "not_requested" for row in rows)
    editorial_success = sum(row.get("editorial_status") == "success" for row in rows)

    if successful == 0:
        return "no_successful_responses"
    if selected:
        if successful == len(EXPECTED_SCENARIOS) and editorial_success == editorial_requested:
            return "observed_with_verified_intersection"
        return "partial_verified_intersection"
    if successful < len(EXPECTED_SCENARIOS):
        return "partial_mbid_overlap" if mbid_intersections else "partial_responses"
    if editorial_requested > editorial_success:
        return "editorial_unavailable" if editorial_success == 0 else "editorial_incomplete"
    if mbid_intersections:
        return "mbid_overlap_unverified"
    return "observed_without_verified_intersection"


def _unique_fields(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    result: dict[str, Any] = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate JSON field")
        result[key] = value
    return result


def render_summary(root: Path) -> tuple[str, str]:
    rows: list[dict[str, Any]] = []
    malformed = 0
    for path in sorted(root.glob("scenario_*.json")):
        try:
            row = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=_unique_fields)
            if (
                not isinstance(row, dict)
                or type(row.get("scenario")) is not int
                or path.name != f"scenario_{row['scenario']}.json"
                or type(row.get("schema")) is not int
                or row["schema"] != 1
                or row.get("source_payloads_retained") is not False
            ):
                malformed += 1
                continue
            rows.append(row)
        except (OSError, UnicodeError, ValueError):
            malformed += 1

    marker = root / "configuration.json"
    configured = marker.exists()
    if configured:
        try:
            configuration = json.loads(marker.read_text(encoding="utf-8"), object_pairs_hook=_unique_fields)
            if configuration != {"status": "not_configured", "source_payloads_retained": False} or (
                configuration.get("source_payloads_retained") is not False
            ):
                malformed += 1
        except (OSError, UnicodeError, ValueError, AttributeError):
            malformed += 1

    status = classify(rows, configured, malformed)
    successful = sum(row.get("status") == "success" for row in rows)
    editorial_requested = sum(row.get("editorial_status") != "not_requested" for row in rows)
    editorial_success = sum(row.get("editorial_status") == "success" for row in rows)
    intersecting_cases = sum(_number(row, "selected") > 0 for row in rows)
    mbid_overlap_cases = sum(_number(row, "mbid_intersection") > 0 for row in rows)

    summary = [
        "## Last.fm public genre observation",
        "",
        f"Observation status: **{status}**",
        f"Cases: {len(rows)}/12",
        f"Successful responses: {successful}/12",
        f"Editorial responses: {editorial_success}/{editorial_requested} requested",
        f"Cases with MBID overlap: {mbid_overlap_cases}/12",
        f"Cases with verified selection: {intersecting_cases}/12",
        f"Malformed metric files: {malformed}",
        "This is an observational report, not an automatic acceptance of coverage.",
        "",
    ]
    for key in METRIC_KEYS:
        summary.append(f"- {key}: {sum(_number(row, key) for row in rows)}")
    summary.extend([
        "",
        "| Case | Genre | Last.fm | Editorial | Hints | Verified | MBID ∩ | Selected | HTTP | Requests |",
        "| ---: | --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |",
    ])
    for row in sorted(
        rows,
        key=lambda item: (
            item.get("scenario")
            if isinstance(item.get("scenario"), int) and not isinstance(item.get("scenario"), bool)
            else 0
        ),
    ):
        scenario = row.get("scenario")
        scenario_label = scenario if isinstance(scenario, int) and not isinstance(scenario, bool) else "?"
        tag_label = row.get("tag") if row.get("tag") in EXPECTED_TAGS else "invalid"
        lastfm_label = row.get("status") if row.get("status") in (
            "success", "denied", "rate_limited", "unavailable", "timeout"
        ) else "invalid"
        editorial_label = row.get("editorial_status") if row.get("editorial_status") in (
            "not_requested", "success", "unavailable_or_timeout"
        ) else "invalid"
        http = row.get("http_status")
        http_label = http if type(http) is int and 100 <= http <= 599 else "-"
        summary.append(
            f"| {scenario_label} | {tag_label} | {lastfm_label} | {editorial_label} | {_number(row, 'accepted_hints')} | "
            f"{_number(row, 'editorial_verified')} | {_number(row, 'mbid_intersection')} | "
            f"{_number(row, 'selected')} | {http_label} | {_number(row, 'requests')} |"
        )
    return "\n".join(summary) + "\n", status


def main() -> int:
    if len(sys.argv) != 3:
        raise SystemExit("usage: lastfm_live_summary.py METRICS_DIR GITHUB_STEP_SUMMARY")
    summary, status = render_summary(Path(sys.argv[1]))
    print(summary, end="")
    with Path(sys.argv[2]).open("a", encoding="utf-8") as output:
        output.write("\n" + summary)
    if status != "observed_with_verified_intersection":
        print(f"::warning::Last.fm coverage not homologated: {status}")
    return 1 if status == "incomplete" else 0


if __name__ == "__main__":
    raise SystemExit(main())
