"""Aggregate fixed V2 sparse-library metadata conditions without selecting a winner."""
import argparse
import json
import math
from itertools import combinations_with_replacement
from pathlib import Path

PREFIX = "ARIA_PERSONAL_SPARSE_NOISE_V2,"
CONDITIONS = ("CLEAN", "SPARSE", "NOISY", "ABSENT")
MAX_BYTES = 4 * 1024 * 1024


def parse(line):
    cells = line.strip().split(",")
    if len(cells) != 29 or cells[0] != PREFIX[:-1] or cells[1] != "2":
        raise ValueError("invalid sparse V2 row")
    condition = cells[2]
    if condition not in CONDITIONS or tuple(map(int, cells[3:7])) != (1024, 16, 8, 8):
        raise ValueError("unexpected fixture")
    usable, reads, donor_only = map(int, cells[7:10])
    if not 0 <= usable <= 1024 or not 0 <= donor_only <= 8:
        raise ValueError("invalid evidence or abstention count")
    if reads != donor_only * 8 + (8 - donor_only) * 1024:
        raise ValueError("incomplete metadata reads")
    rates = tuple(map(float, cells[10:16]))
    if any(not math.isfinite(v) or not 0 <= v <= 1 for v in rates):
        raise ValueError("invalid rank metrics")
    familiar, ref_f, next_f, unseeded, ref_u, next_u = map(int, cells[16:22])
    if familiar != 4 or unseeded != 4 or any(not 0 <= v <= 4 for v in (ref_f, next_f, ref_u, next_u)):
        raise ValueError("invalid target strata")
    both, gain, loss, miss, wins, ties, losses = map(int, cells[22:29])
    if any(not 0 <= v <= 8 for v in (both, gain, loss, miss, wins, ties, losses)):
        raise ValueError("invalid transitions")
    if both + gain + loss + miss != 8 or wins + ties + losses != 8:
        raise ValueError("incomplete transitions")
    if wins < gain or losses < loss or ties < miss:
        raise ValueError("inconsistent rank transitions")
    ref_hit, next_hit, ref_mrr, next_mrr, ref_discount, next_discount = rates
    if ref_f + ref_u != both + loss or next_f + next_u != both + gain:
        raise ValueError("strata do not reconcile")
    for hits, hit, mrr, discount in (
        (both + loss, ref_hit, ref_mrr, ref_discount),
        (both + gain, next_hit, next_mrr, next_discount),
    ):
        if abs(hit - hits / 8) > 1e-10 or mrr > discount + 1e-10 or discount > hit + 1e-10:
            raise ValueError("rank metrics do not reconcile")
        if not any(
            abs(sum(1 / rank for rank in ranks) / 8 - mrr) <= 1e-10
            and abs(sum(1 / math.log2(rank + 1) for rank in ranks) / 8 - discount) <= 1e-10
            for ranks in combinations_with_replacement(range(1, 11), hits)
        ):
            raise ValueError("impossible joint rank metrics")
    if condition == "CLEAN" and (usable != 1024 or donor_only != 0):
        raise ValueError("clean control lacks metadata coverage")
    if condition == "ABSENT" and (
        usable != 0 or donor_only != 8 or gain or loss or wins or losses
        or ref_f != next_f or ref_u != next_u
        or (ref_hit, ref_mrr, ref_discount) != (next_hit, next_mrr, next_discount)
    ):
        raise ValueError("absent control violates baseline parity")
    return {
        "condition": condition,
        "usable_metadata": usable,
        "metadata_ids_read": reads,
        "donor_only_decisions": donor_only,
        "baseline": {"hit_at_10": ref_hit, "mrr_at_10": ref_mrr, "discounted_hit_at_10": ref_discount,
                     "seeded_style_hits": ref_f, "unseeded_style_hits": ref_u},
        "personal": {"hit_at_10": next_hit, "mrr_at_10": next_mrr, "discounted_hit_at_10": next_discount,
                     "seeded_style_hits": next_f, "unseeded_style_hits": next_u},
        "transitions": {"both_hit": both, "gained_hit": gain, "lost_hit": loss, "both_miss": miss,
                        "rank_wins": wins, "rank_ties": ties, "rank_losses": losses},
    }


def aggregate(lines):
    rows = [parse(line[line.index(PREFIX):]) for line in lines if PREFIX in line]
    by_condition = {row["condition"]: row for row in rows}
    if len(rows) != len(CONDITIONS) or set(by_condition) != set(CONDITIONS):
        raise ValueError("expected exactly one row per metadata condition")
    if any(row["baseline"] != by_condition["CLEAN"]["baseline"] for row in rows):
        raise ValueError("baseline changed across fixed-history conditions")
    return {
        "status": "SYNTHETIC_SINGLE_LISTENER_METADATA_ROBUSTNESS_ONLY",
        "fixture_version": 2,
        "catalog_recordings": 1024,
        "history_events": 16,
        "target_choices_per_condition": 8,
        "seeded_style_choices": 4,
        "unseeded_style_choices": 4,
        "conditions": [by_condition[name] for name in CONDITIONS],
        "limitations": [
            "same eight synthetic choices reused across all four conditions",
            "metadata corruption is deterministic and independent of target selection",
            "no satisfaction estimate, winner selection, holdout or production activation",
        ],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    args = parser.parse_args()
    with args.log.open("rb") as stream:
        raw = stream.read(MAX_BYTES + 1)
    if len(raw) > MAX_BYTES:
        raise ValueError("log too large")
    print(json.dumps(aggregate(raw.decode("utf-8").splitlines()), indent=2, sort_keys=True, allow_nan=False))


if __name__ == "__main__":
    main()
