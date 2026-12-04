"""Offline strict aggregation of manual replay CI diagnostics.

Two marginal partitions share the same choices. Never sum across axes or
treat individual choices from a listener as independent samples.
"""
import argparse
import json
import math
from collections import defaultdict
from pathlib import Path

PROFILES = ("FOCUSED", "MULTI_CLUSTER", "DRIFT", "ECLECTIC", "PASSIVE")
MODES = ("NONE", "SPARSE", "ACTIVE")
GROUPS = {
    "FAMILIARITY": ("NO_PRIOR_OBSERVATION", "OBSERVED_WITHOUT_COMPLETION", "PRIOR_COMPLETION"),
    "RATING": ("UNRATED", "NEGATIVE", "NEUTRAL", "POSITIVE"),
}
PREFIX = "ARIA_MANUAL_STRATA_V1,"
MAX_LOG_BYTES = 32 * 1024 * 1024


def parse_line(row):
    cells = row.strip().split(",")
    if len(cells) != 22 or cells[0] != PREFIX[:-1]:
        raise ValueError("invalid strata row width")
    _, ordinal, profile, mode, axis, group, *values = cells
    if ordinal != "350" or profile not in PROFILES or mode not in MODES or group not in GROUPS.get(axis, ()):
        raise ValueError("unexpected strata key")
    n, ranked_a, ranked_b = map(int, values[:3])
    rates = [float(x) if x else None for x in values[3:9]]
    counts = list(map(int, values[9:]))
    if not 0 <= n <= 112 or not all(0 <= v <= n for v in (ranked_a, ranked_b, *counts)):
        raise ValueError("invalid counts")
    if sum(counts[:4]) != n or sum(counts[4:]) != n:
        raise ValueError("transition totals mismatch")
    if any((v is not None) if n == 0 else (v is None or not math.isfinite(v) or not 0 <= v <= 1) for v in rates):
        raise ValueError("invalid defined metric")
    if n:
        both, gained, lost, _, *_ = counts
        if abs(rates[0] - (both + lost) / n) > 1e-10 or abs(rates[1] - (both + gained) / n) > 1e-10:
            raise ValueError("hit rate mismatch")
        if both + lost > ranked_a or both + gained > ranked_b:
            raise ValueError("hit exceeds ranked choices")
    return (profile, mode, axis, group), (n, ranked_a, ranked_b, rates, counts)


def aggregate(rows):
    seen = {}
    for line in rows:
        if PREFIX not in line:
            continue
        key, value = parse_line(line[line.index(PREFIX):])
        if key in seen:
            raise ValueError("duplicate experiment row")
        seen[key] = value
    expected = {(p, m, a, g) for p in PROFILES for m in MODES for a, groups in GROUPS.items() for g in groups}
    if set(seen) != expected:
        raise ValueError("incomplete or unexpected experiment matrix")

    def summarize(values):
        n = sum(v[0] for v in values)
        counts = [sum(v[4][i] for v in values) for i in range(7)]
        rates = [sum(v[0] * v[3][i] for v in values if v[0]) / n if n else None for i in range(6)]
        # Listener/profile/mode cells are descriptive, not independent people.
        defined = [v for v in values if v[0]]
        return {"choices": n, "ranked_reference": sum(v[1] for v in values),
                "ranked_challenger": sum(v[2] for v in values),
                "pooled_hit": rates[:2], "pooled_mrr": rates[2:4], "pooled_discounted_hit": rates[4:],
                "transitions": counts, "defined_cells": len(defined),
                "macro_hit_delta": sum(v[3][1] - v[3][0] for v in defined) / len(defined) if defined else None}

    def reconcile(a, b):
        for field in ("choices", "ranked_reference", "ranked_challenger", "transitions"):
            if a[field] != b[field]:
                raise ValueError("marginal partitions disagree")
        for field in ("pooled_hit", "pooled_mrr", "pooled_discounted_hit"):
            for x, y in zip(a[field], b[field]):
                if (x is None) != (y is None) or (x is not None and abs(x - y) > 1e-10):
                    raise ValueError("marginal metrics disagree")

    for p in PROFILES:
        for m in MODES:
            reconcile(*(summarize([seen[p, m, a, g] for g in GROUPS[a]]) for a in GROUPS))
    by_group = {}
    for axis, groups in GROUPS.items():
        by_group[axis] = {g: summarize([seen[p, m, axis, g] for p in PROFILES for m in MODES]) for g in groups}
    overall = summarize([v for k, v in seen.items() if k[2] == "FAMILIARITY"])
    # For global macro cells, reconstruct each entire profile/mode rather than
    # averaging group cells; pooled values above already count each choice once.
    cells = [summarize([seen[p, m, "FAMILIARITY", g] for g in GROUPS["FAMILIARITY"]])
             for p in PROFILES for m in MODES]
    defined = [c for c in cells if c["choices"]]
    overall["defined_cells"] = len(defined)
    overall["macro_hit_delta"] = (sum(c["pooled_hit"][1] - c["pooled_hit"][0] for c in defined) / len(defined)
                                  if defined else None)
    return {"status": "SYNTHETIC_CALIBRATION_ONLY", "rows": len(seen), "overall": overall, "by_group": by_group,
            "notes": "Marginal partitions overlap; macro cells are not independent listeners."}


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
