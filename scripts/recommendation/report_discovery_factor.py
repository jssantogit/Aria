"""Report matched discovery factors against training-support and uniform controls.

Conditional metrics concern identical supported candidate sets. All-target
metrics count unsupported choices as misses; neither is a causal success estimate.
"""
import argparse
import json
import math
from pathlib import Path

from report_discovery_replay import PROFILES, MODES, RATE_NAMES

PREFIX = "ARIA_DISCOVERY_FACTOR_V1,"
WORLDS = {12345: (380, 381), 67890: (382, 383)}
MAX_LOG_BYTES = 32 * 1024 * 1024


def parse_line(row):
    cells = row.strip().split(",")
    if len(cells) != 28 or cells[0] != PREFIX[:-1]:
        raise ValueError("invalid factor row width")
    _, world, ordinal, profile, mode, *values = cells
    world, ordinal = int(world), int(ordinal)
    if ordinal not in WORLDS.get(world, ()) or profile not in PROFILES or mode not in MODES:
        raise ValueError("unexpected factor key")
    total, supported, empty, missing = map(int, values[:4])
    mean_unseen, mean_matched = [float(x) if x else None for x in values[4:6]]
    saturated = int(values[6])
    rates = [float(x) if x else None for x in values[7:16]]
    counts = list(map(int, values[16:]))
    if not 0 <= total <= 112 or any(not 0 <= n <= total for n in (supported, empty, missing)):
        raise ValueError("invalid target counts")
    if total != supported + empty + missing:
        raise ValueError("target support does not reconcile")
    if not 0 <= saturated <= supported or any(not 0 <= n <= supported for n in counts):
        raise ValueError("invalid matched counts")
    if sum(counts[:4]) != supported or sum(counts[4:]) != supported:
        raise ValueError("transition totals mismatch")
    for n, pool in ((total, mean_unseen), (supported, mean_matched)):
        if (n == 0 and pool is not None) or (n > 0 and (pool is None or not math.isfinite(pool) or not 1 <= pool <= 48)):
            raise ValueError("invalid pool metric")
    if supported == 0:
        if any(x is not None for x in rates):
            raise ValueError("undefined matched metrics")
    else:
        if any(x is None or not math.isfinite(x) or not 0 <= x <= 1 for x in rates):
            raise ValueError("invalid matched rate")
        if abs(rates[3] - (counts[0] + counts[2]) / supported) > 1e-10 or abs(rates[4] - (counts[0] + counts[1]) / supported) > 1e-10:
            raise ValueError("hit rate mismatch")
        if rates[0] + 1e-10 < saturated / supported or (saturated == supported and abs(rates[0] - 1.0) > 1e-10):
            raise ValueError("invalid saturation control")
        for hit, mrr, discounted in ((rates[0], rates[1], rates[2]), (rates[3], rates[5], rates[7]),
                                     (rates[4], rates[6], rates[8])):
            if mrr > discounted + 1e-10 or discounted > hit + 1e-10:
                raise ValueError("invalid rank metric ordering")
    return (world, ordinal, profile, mode), (total, supported, empty, missing, mean_unseen, mean_matched, saturated, rates, counts)


def aggregate(lines):
    seen = {}
    for line in lines:
        if PREFIX not in line:
            continue
        key, value = parse_line(line[line.index(PREFIX):])
        if key in seen:
            raise ValueError("duplicate factor cell")
        seen[key] = value
    expected = {(w, o, p, m) for w, ordinals in WORLDS.items() for o in ordinals for p in PROFILES for m in MODES}
    if seen.keys() != expected:
        raise ValueError("incomplete factor matrix")
    # Histories and selected targets do not depend on rating mode. Support can.
    for w, ordinals in WORLDS.items():
        for o in ordinals:
            for p in PROFILES:
                base = seen[w, o, p, MODES[0]]
                if any(seen[w, o, p, m][0] != base[0] or seen[w, o, p, m][4] != base[4] for m in MODES):
                    raise ValueError("target pool differs across rating modes")

    def summarize(rows):
        total, supported, empty, missing = [sum(r[i] for r in rows) for i in range(4)]
        sums = [sum(r[1] * r[7][i] for r in rows if r[1]) for i in range(len(RATE_NAMES))]
        return {"unseen_targets": total, "matched_targets": supported, "empty_supported_pool": empty,
                "unsupported_target": missing, "support_coverage": supported / total if total else None,
                "mean_unseen_pool": sum(r[0] * r[4] for r in rows if r[0]) / total if total else None,
                "mean_matched_pool": sum(r[1] * r[5] for r in rows if r[1]) / supported if supported else None,
                "matched_pools_at_most_10": sum(r[6] for r in rows),
                "defined_cells": sum(r[1] > 0 for r in rows),
                "conditional": {name: sums[i] / supported if supported else None for i, name in enumerate(RATE_NAMES)},
                "all_targets": {name: sums[i] / total if total else None for i, name in enumerate(RATE_NAMES)},
                "matched_transitions": [sum(r[8][i] for r in rows) for i in range(7)]}

    return {"status": "SYNTHETIC_CALIBRATION_ONLY", "rows": len(seen),
            "overall": summarize(list(seen.values())),
            "worlds": {str(w): summarize([v for k, v in seen.items() if k[0] == w]) for w in WORLDS},
            "rating_modes": {m: summarize([v for k, v in seen.items() if k[3] == m]) for m in MODES},
            "profiles": {p: summarize([v for k, v in seen.items() if k[2] == p]) for p in PROFILES},
            "notes": "Reference is training-listener support count, not public popularity. Uniform control uses matched pools. Unsupported targets count as misses in all_targets; repeated modes share histories."}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    args = parser.parse_args()
    with args.log.open("rb") as stream:
        raw = stream.read(MAX_LOG_BYTES + 1)
    if len(raw) > MAX_LOG_BYTES:
        raise ValueError("log too large")
    print(json.dumps(aggregate(raw.decode("utf-8").splitlines()), sort_keys=True, indent=2, allow_nan=False))


if __name__ == "__main__":
    main()
