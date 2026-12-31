#!/usr/bin/env python3
"""Offline audit of frozen phase-6 metadata. Never changes the promotion record."""
from __future__ import annotations

import argparse
import json
from collections import Counter, defaultdict
from pathlib import Path

from aria_index_catalog_matching import STRONG, normalized_isrc
from aria_index_catalog_reconciliation import improved_row
from aria_index_v2_promotion import load_promotion

SNAPSHOT = "20261216-002810"


def unique_rows(rows):
    indexed = {row["sample_id"]: row for row in rows}
    if len(rows) != len(indexed):
        raise ValueError("duplicate sample_id")
    return indexed


def audit(live, semantic, reconciliation, promotion):
    if any(doc.get("snapshot") != SNAPSHOT for doc in (live, semantic, reconciliation)):
        raise ValueError("snapshot mismatch")
    if semantic.get("complete") is not True:
        raise ValueError("semantic review incomplete")
    observations = unique_rows(live["samples"])
    reviewed = unique_rows(semantic["samples"])
    recorded = unique_rows(reconciliation["samples"])
    if len(observations) != 203 or set(observations) != set(reviewed) or set(observations) != set(recorded):
        raise ValueError("incomplete sample join")
    slices = defaultdict(Counter)
    strong_artists = defaultdict(set)
    paired = {}
    for sid, row in observations.items():
        review = reviewed[sid]
        historical = recorded[sid]
        if any((x["route"], x["tier"]) != (row["route"], row["tier"]) for x in (review, historical)):
            raise ValueError("sample scope mismatch")
        result = improved_row(row)
        if result["identity_status"] != historical["identity_status"]:
            raise ValueError("reconciliation replay disagreement")
        key = (row["route"], row["tier"])
        stats = slices[key]
        stats["n"] += 1
        stats[review["verdict"].lower()] += 1
        complete = row.get("search_complete") is True and row.get("mb_http") in {"http200", "cache", "dump"}
        stats["complete"] += int(complete)
        strong = result["identity_status"] in STRONG
        yes = review["verdict"] == "YES"
        stats["strong"] += int(strong)
        stats["strong_yes"] += int(strong and yes and complete)
        direct = row["route"] in [str(label).casefold() for label in review.get("recording_genres", [])]
        stats["strong_yes_direct_recording_genre"] += int(strong and yes and complete and direct)
        selected = [
            candidate for candidate in row.get("candidates", []) + row.get("linked_rows", [])
            if str(candidate.get("id")) == result.get("ams_id")
        ]
        br = any(str(candidate.get("storefront")).lower() == "br" for candidate in selected)
        stats["strong_yes_br"] += int(strong and yes and complete and br)
        if strong and yes and complete:
            strong_artists[key].add(str(row.get("credit", "")).strip().casefold())
        paired[sid] = (row, review, result, direct, complete, selected)

    if sum(stats["strong"] for stats in slices.values()) != 84:
        raise ValueError("historical strong confirmation count changed")
    approved_artists = Counter()
    approved_br = 0
    approved = promotion["promoted"]
    for entry in approved:
        row, review, result, direct, complete, selected = paired[entry["sample_id"]]
        if not (complete and direct and review["verdict"] == "YES"
                and entry["route"] == row["route"] and entry["tier"] == row["tier"]
                and entry["mbid"] == row["mbid"]
                and entry["title"] == row["title"] and entry["credit"] == row["credit"]
                and entry["identity_status"] == result["identity_status"]
                and entry["ams_id"] == result["ams_id"]
                and normalized_isrc(entry["ams_isrc"]) == result["ams_isrc"]
                and selected):
            raise ValueError("approved entry does not reproduce source evidence")
        if entry["proof"] == "isrc":
            if result["ams_isrc"] not in {normalized_isrc(code) for code in row.get("isrcs", [])}:
                raise ValueError("ISRC proof not present in MB evidence")
        elif entry["proof"] == "apple_link":
            if entry["ams_id"] not in {str(code) for code in row.get("linked_song_ids", [])}:
                raise ValueError("explicit link not present in MB evidence")
        else:
            raise ValueError("unknown proof")
        approved_artists[entry["credit"]] += 1
        approved_br += int(any(str(c.get("storefront")).lower() == "br" for c in selected))

    if len(approved) != slices[("v-pop", "A")]["n"]:
        raise ValueError("approved sample coverage mismatch")
    return {
        "snapshot": SNAPSHOT,
        "sample_count": len(observations),
        "approved_count": len(approved),
        "approved_br_evidence": approved_br,
        "approved_distinct_credits": len(approved_artists),
        "approved_largest_credit_count": max(approved_artists.values()),
        "slices": [
            {"route": route, "tier": tier, **{name: stats[name] for name in (
                "n", "yes", "no", "unknown", "complete", "strong", "strong_yes",
                "strong_yes_direct_recording_genre", "strong_yes_br")},
             "distinct_strong_yes_credits": len(strong_artists[(route, tier)])}
            for (route, tier), stats in sorted(slices.items())
        ],
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--live", type=Path, required=True)
    parser.add_argument("--semantic", type=Path, required=True)
    parser.add_argument("--reconciliation", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    def load(path):
        return json.loads(path.read_text(encoding="utf-8"))
    result = audit(load(args.live), load(args.semantic), load(args.reconciliation), load_promotion())
    args.output.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(f"Approved V-pop: {result['approved_count']}; BR evidence: {result['approved_br_evidence']}; "
          f"distinct credits: {result['approved_distinct_credits']}; largest: {result['approved_largest_credit_count']}")
    print("| Route | Tier | n | Strong+YES | Direct recording genre | BR | Unique credits |")
    print("|---|---|---:|---:|---:|---:|---:|")
    for row in result["slices"]:
        print(f"| {row['route']} | {row['tier']} | {row['n']} | {row['strong_yes']} | "
              f"{row['strong_yes_direct_recording_genre']} | {row['strong_yes_br']} | {row['distinct_strong_yes_credits']} |")


if __name__ == "__main__":
    main()
