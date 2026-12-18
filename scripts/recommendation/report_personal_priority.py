"""Discovery-only ranking diagnostic: all unseen/unrated candidates stay eligible."""
import argparse
import json
import math
from pathlib import Path

from report_discovery_replay import PROFILES, MODES, RATE_NAMES

PREFIX = "ARIA_PERSONAL_PRIORITY_V1,"
KEYS = {(12345, 402), (67890, 403)}
MAX_BYTES = 32 * 1024 * 1024


def parse(line):
    cells = line.strip().split(",")
    if len(cells) != 28 or cells[0] != PREFIX[:-1]:
        raise ValueError("invalid priority row")
    _, world, ordinal, profile, mode, *v = cells
    world, ordinal = int(world), int(ordinal)
    if (world, ordinal) not in KEYS or profile not in PROFILES or mode not in MODES:
        raise ValueError("invalid priority key")
    decisions, changed, empty, offered, n, saturated = map(int, v[:6])
    if not (0 <= decisions <= 28 and 0 <= empty <= decisions and
            0 <= changed <= decisions-empty and decisions-empty <= offered <= 48*(decisions-empty) and
            0 <= n <= decisions-empty and 0 <= saturated <= n):
        raise ValueError("invalid decision or support counts")
    pool = float(v[6]) if v[6] else None
    rates = [float(x) if x else None for x in v[7:16]]
    counts = list(map(int, v[16:]))
    if any(not 0 <= x <= n for x in counts) or sum(counts[:4]) != n or sum(counts[4:]) != n:
        raise ValueError("invalid paired transitions")
    if counts[1]+counts[2] > changed or counts[4]+counts[6] > changed:
        raise ValueError("target movements exceed reordered decisions")
    if n == 0:
        if pool is not None or any(x is not None for x in rates):
            raise ValueError("undefined unseen metrics")
    else:
        if pool is None or not math.isfinite(pool) or not 1 <= pool <= 48:
            raise ValueError("invalid unseen pool")
        if any(x is None or not math.isfinite(x) or not 0 <= x <= 1 for x in rates):
            raise ValueError("invalid unseen metric")
        if abs(rates[3]-(counts[0]+counts[2])/n) > 1e-10 or abs(rates[4]-(counts[0]+counts[1])/n) > 1e-10:
            raise ValueError("hit rates do not reconcile")
        if rates[0]+1e-10 < saturated/n or (saturated == n and abs(rates[0]-1.0)>1e-10):
            raise ValueError("invalid uniform control")
        for hit, mrr, discount in ((rates[0], rates[1], rates[2]),
                (rates[3], rates[5], rates[7]), (rates[4], rates[6], rates[8])):
            if mrr > discount+1e-10 or discount > hit+1e-10:
                raise ValueError("invalid rank metric order")
        if saturated == n and (abs(rates[3]-1.0)>1e-10 or abs(rates[4]-1.0)>1e-10):
            raise ValueError("full coverage of saturated pools requires all hits")
        if changed == 0 and any(abs(rates[a]-rates[b])>1e-12 for a,b in ((3,4),(5,6),(7,8))):
            raise ValueError("unchanged order changed rank metrics")
    return (world,ordinal,profile,mode), (decisions,changed,empty,offered,n,saturated,pool,rates,counts)


def summarize(rows):
    decisions, changed, empty, offered, n, saturated = (sum(r[i] for r in rows) for i in range(6))
    return {"cells": len(rows), "manual_choices": decisions, "reordered_choices": changed,
            "empty_views": empty, "offered_items": offered,
            "reorder_fraction": changed/decisions if decisions else None,
            "mean_offered_items": offered/decisions if decisions else None,
            "unseen_choices": n, "pools_at_most_10": saturated,
            "target_coverage": 1.0 if n else None,
            "mean_unseen_pool": sum(r[4]*r[6] for r in rows if r[4])/n if n else None,
            "metrics": {name: sum(r[4]*r[7][i] for r in rows if r[4])/n if n else None
                        for i,name in enumerate(RATE_NAMES)},
            "transitions": [sum(r[8][i] for r in rows) for i in range(7)]}


def aggregate(lines):
    rows = {}
    for line in lines:
        if PREFIX not in line:
            continue
        key, value = parse(line[line.index(PREFIX):])
        if key in rows:
            raise ValueError("duplicate priority cell")
        rows[key] = value
    expected = {(w,o,p,m) for w,o in KEYS for p in PROFILES for m in MODES}
    if rows.keys() != expected:
        raise ValueError("incomplete priority matrix")
    # In this replay all ratings come after playback, so candidate coverage is
    # determined solely by observed histories and not by rating participation.
    for w,o in KEYS:
        for p in PROFILES:
            group = [rows[w,o,p,m] for m in MODES]
            fields = (0,2,3,4,5,6)
            if any(tuple(r[i] for i in fields) != tuple(group[0][i] for i in fields) for r in group):
                raise ValueError("priority support differs across rating modes")
    return {"status": "SYNTHETIC_CALIBRATION_ONLY", "overall": summarize(list(rows.values())),
            "worlds": {str(w): summarize([v for k,v in rows.items() if k[0]==w]) for w in (12345,67890)},
            "profiles": {p: summarize([v for k,v in rows.items() if k[2]==p]) for p in PROFILES},
            "rating_modes": {m: summarize([v for k,v in rows.items() if k[3]==m]) for m in MODES},
            "notes": "Full coverage is a synthetic replay contract, not a real-world catalog claim. Same original rank; positive/zero/negative stable tiers. No new exposure or causal satisfaction estimate."}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    args = parser.parse_args()
    with args.log.open("rb") as f:
        raw = f.read(MAX_BYTES+1)
    if len(raw) > MAX_BYTES:
        raise ValueError("log too large")
    print(json.dumps(aggregate(raw.decode("utf-8").splitlines()), sort_keys=True, indent=2, allow_nan=False))


if __name__ == "__main__":
    main()
