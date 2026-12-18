"""Strict, identity-free aggregation of synthetic discovery replay rows."""
import argparse
import json
import math
from pathlib import Path

from report_manual_replay import PROFILES, MODES, PREFIX as STRATA_PREFIX, parse_line as parse_stratum

PREFIX = "ARIA_DISCOVERY_REPLAY_V1,"
WORLDS = {12345: (350, 370, 371), 67890: (372, 373)}
RATE_NAMES = ("uniform_hit", "uniform_mrr", "uniform_discounted_hit", "reference_hit", "challenger_hit",
              "reference_mrr", "challenger_mrr", "reference_discounted_hit", "challenger_discounted_hit")
MAX_LOG_BYTES = 32 * 1024 * 1024


def parse_line(row):
    cells = row.strip().split(",")
    if len(cells) != 24 or cells[0] != PREFIX[:-1]:
        raise ValueError("invalid discovery row width")
    _, world, ordinal, profile, mode, *values = cells
    world, ordinal = int(world), int(ordinal)
    if ordinal not in WORLDS.get(world, ()) or profile not in PROFILES or mode not in MODES:
        raise ValueError("unexpected discovery key")
    n, saturated = map(int, values[:2])
    pool = float(values[2]) if values[2] else None
    rates = [float(x) if x else None for x in values[3:12]]
    counts = list(map(int, values[12:]))
    if not 0 <= n <= 112 or not 0 <= saturated <= n or not all(0 <= v <= n for v in counts):
        raise ValueError("invalid discovery counts")
    if sum(counts[:4]) != n or sum(counts[4:]) != n:
        raise ValueError("transition totals mismatch")
    if n == 0:
        if pool is not None or any(x is not None for x in rates):
            raise ValueError("undefined discovery metrics")
    else:
        if pool is None or not math.isfinite(pool) or not 1 <= pool <= 48:
            raise ValueError("invalid candidate pool")
        if any(x is None or not math.isfinite(x) or not 0 <= x <= 1 for x in rates):
            raise ValueError("invalid discovery rate")
        if abs(rates[3] - (counts[0] + counts[2]) / n) > 1e-10 or abs(rates[4] - (counts[0] + counts[1]) / n) > 1e-10:
            raise ValueError("hit rate mismatch")
        if rates[0] + 1e-10 < saturated / n or (saturated == n and abs(rates[0] - 1.0) > 1e-10):
            raise ValueError("invalid saturated pool control")
        for hit, mrr, discounted in ((rates[0], rates[1], rates[2]), (rates[3], rates[5], rates[7]),
                                     (rates[4], rates[6], rates[8])):
            if mrr > discounted + 1e-10 or discounted > hit + 1e-10:
                raise ValueError("invalid rank metric ordering")
    return (world, ordinal, profile, mode), (n, saturated, pool, rates, counts)


def aggregate(lines):
    seen, strata = {}, {}
    for line in lines:
        if PREFIX in line:
            key, value = parse_line(line[line.index(PREFIX):])
            if key in seen:
                raise ValueError("duplicate discovery cell")
            seen[key] = value
        if STRATA_PREFIX in line:
            key, value = parse_stratum(line[line.index(STRATA_PREFIX):])
            if key[2:] == ("FAMILIARITY", "NO_PRIOR_OBSERVATION"):
                if key[:2] in strata:
                    raise ValueError("duplicate unseen stratum")
                strata[key[:2]] = value[0]
    expected = {(w, o, p, m) for w, ordinals in WORLDS.items() for o in ordinals for p in PROFILES for m in MODES}
    if seen.keys() != expected or strata.keys() != {(p, m) for p in PROFILES for m in MODES}:
        raise ValueError("incomplete discovery or cross-check matrix")
    if any(seen[12345, 350, p, m][0] != strata[p, m] for p, m in strata):
        raise ValueError("discovery target support differs from global replay")

    def summarize(rows):
        n = sum(r[0] for r in rows)
        return {"choices": n, "defined_cells": sum(r[0] > 0 for r in rows),
                "pools_at_most_10": sum(r[1] for r in rows),
                "mean_pool_size": sum(r[0] * r[2] for r in rows if r[0]) / n if n else None,
                "pooled": {name: sum(r[0] * r[3][i] for r in rows if r[0]) / n if n else None
                           for i, name in enumerate(RATE_NAMES)},
                "transitions": [sum(r[4][i] for r in rows) for i in range(7)]}

    fresh = {key: value for key, value in seen.items() if key[1] != 350}
    return {"status": "SYNTHETIC_CALIBRATION_ONLY", "rows": len(seen),
            "original_diagnostic": summarize([v for k, v in seen.items() if k[1] == 350]),
            "new_calibration": summarize(list(fresh.values())),
            "worlds": {str(w): summarize([v for k, v in fresh.items() if k[0] == w]) for w in WORLDS},
            "rating_modes": {m: summarize([v for k, v in fresh.items() if k[3] == m]) for m in MODES},
            "notes": "Conditional rankings within never-observed pools; not overall ranking or causal discovery outcomes. Repeated rating modes share histories."}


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
