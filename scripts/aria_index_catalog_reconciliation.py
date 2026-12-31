#!/usr/bin/env python3
"""Apply study matching to a live evidence dump and classify remaining inconclusives."""
from __future__ import annotations

import argparse
import json
from collections import Counter
from pathlib import Path

from aria_recording_identity import catalog_identity
from aria_index_catalog_matching import (
    INCONCLUSIVE,
    STRONG,
    classify_baseline_inconclusive,
    match_identity,
    summarize,
)

PRIORITY = ("djent", "thrash metal", "v-pop")


def load(path: Path) -> dict:
    return json.loads(path.read_text(encoding="utf-8"))


def improved_row(sample: dict) -> dict:
    evidence = {
        "title": sample.get("title"),
        "credit": sample.get("credit"),
        "isrcs": sample.get("isrcs") or [],
        "duration_ms": sample.get("duration_ms"),
        "release_titles": sample.get("release_titles") or [],
        "linked_song_ids": sample.get("linked_song_ids") or [],
    }
    mb_http = str(sample.get("mb_http") or "")
    if mb_http not in {"http200", "cache", "dump"} or not sample.get("title") or not sample.get("credit"):
        infra = mb_http.startswith("http5") or mb_http in {"http429", "transport_or_decode_error", "http503"}
        status = "MB_INFRA_FAILURE" if infra or mb_http not in {"http200", "cache", "dump"} else "MB_INCONCLUSIVE"
        cause = "mb_infra_failure" if status == "MB_INFRA_FAILURE" else classify_baseline_inconclusive({
            "identity_status": status,
            "mb_http": mb_http,
        })
        return {
            **_keys(sample),
            "identity_status": status,
            "cause": cause,
            "ams_labels": [],
            "strong": False,
        }
    matched = match_identity(
        evidence,
        sample.get("candidates") or [],
        sample.get("linked_rows") or [],
        search_complete=bool(sample.get("search_complete")),
    )
    identity = catalog_identity(dict(evidence, is_video=sample.get("is_video")),
                                list(sample.get("candidates") or []) + list(sample.get("linked_rows") or []))
    return {**_keys(sample), **matched, "recording_identity": identity}


def _keys(sample: dict) -> dict:
    return {
        "sample_id": sample["sample_id"],
        "route": sample["route"],
        "tier": sample["tier"],
        "baseline_status": sample.get("baseline_status"),
        "mb_http": sample.get("mb_http"),
        "mb_retries": sample.get("mb_retries", 0),
        "search_complete": sample.get("search_complete"),
        "ams_ms": sample.get("ams_ms", 0),
        "title": sample.get("title"),
        "credit": sample.get("credit"),
    }


def priority_coverage(rows: list[dict], status_key: str) -> list[dict]:
    out = []
    for route in PRIORITY:
        for tier in ("A", "B", "C"):
            group = [row for row in rows if row["route"] == route and row["tier"] == tier]
            strong = sum(1 for row in group if row.get(status_key) in STRONG)
            out.append({"route": route, "tier": tier, "strong": strong, "n": len(group)})
    return out


def remaining_causes(rows: list[dict]) -> dict[str, int]:
    counts = Counter()
    for row in rows:
        if row.get("identity_status") in INCONCLUSIVE:
            counts[row.get("cause") or "other"] += 1
    return dict(counts)


def reconcile(live: dict) -> dict:
    samples = live["samples"]
    improved = [improved_row(sample) for sample in samples]
    baseline_rows = []
    for sample in samples:
        row = {
            "sample_id": sample["sample_id"],
            "route": sample["route"],
            "tier": sample["tier"],
            "identity_status": sample.get("baseline_status"),
            "mb_http": sample.get("mb_http"),
            "search_complete": sample.get("search_complete"),
        }
        if row["identity_status"] in INCONCLUSIVE:
            row["cause"] = classify_baseline_inconclusive(row)
        baseline_rows.append(row)
    return {
        "snapshot": live.get("snapshot"),
        "n": len(samples),
        "baseline": summarize(baseline_rows),
        "improved": summarize(improved),
        "recording_identity": dict(Counter(row.get("recording_identity", "unavailable") for row in improved)),
        "baseline_priority": priority_coverage(baseline_rows, "identity_status"),
        "improved_priority": priority_coverage(improved, "identity_status"),
        "remaining_inconclusive_causes": remaining_causes(improved),
        "remaining_inconclusive": [
            {"sample_id": row["sample_id"], "route": row["route"], "tier": row["tier"],
             "identity_status": row["identity_status"], "cause": row.get("cause")}
            for row in improved if row.get("identity_status") in INCONCLUSIVE
        ],
        "samples": [
            {"sample_id": row["sample_id"], "route": row["route"], "tier": row["tier"],
             "baseline_status": row.get("baseline_status"), "identity_status": row["identity_status"],
             "cause": row.get("cause"), "strong": row.get("strong"),
             "recording_identity": row.get("recording_identity", "unavailable")}
            for row in improved
        ],
    }


def markdown(report: dict) -> str:
    lines = [
        "| Matcher | Tier | n | Strong | Metadata only | No proof | Inconclusive | Confirmation |",
        "|---|---|---:|---:|---:|---:|---:|---:|",
    ]
    for label, block in (("baseline", report["baseline"]), ("improved", report["improved"])):
        for tier in ("A", "B", "C", "ALL"):
            row = block["tiers"][tier]
            lines.append(
                f"| {label} | {tier} | {row['n']} | {row['strong']} | {row['metadata_only']} | "
                f"{row['no_proof']} | {row['inconclusive']} | {row['confirmation_rate']}% |"
            )
    lines.append("")
    lines.append("Remaining inconclusive causes:")
    for cause, count in sorted(report["remaining_inconclusive_causes"].items()):
        lines.append(f"- {cause}: {count}")
    return "\n".join(lines) + "\n"


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--live", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    report = reconcile(load(args.live))
    args.output.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(markdown(report), end="")


if __name__ == "__main__":
    main()
