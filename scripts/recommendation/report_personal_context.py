"""Strict aggregate diagnostics for manual context and the qualified discovery lane."""
import argparse
import json
import math
from pathlib import Path

from report_discovery_replay import PROFILES, MODES, RATE_NAMES
from report_personal_sessions import validate_arm, summarize as summarize_session

CONTEXT = "ARIA_PERSONAL_CONTEXT_V1,"
LANE = "ARIA_PERSONAL_LANE_V1,"
CONTEXT_KEYS = {(12345, 398): 0, (67890, 399): 0, (12345, 400): 2, (67890, 401): 2}
LANE_KEYS = {(12345, 396), (67890, 397)}
MAX_BYTES = 32 * 1024 * 1024


def parse_context(line):
    c = line.strip().split(",")
    if len(c) != 30 or c[0] != CONTEXT[:-1]:
        raise ValueError("invalid context width")
    (_, w, o, p, m, steps, offset, support, score_changed, order_changed,
     ref_ndcg, next_ndcg, ndcg_delta, ref_precision, next_precision, precision_delta, *values) = c
    w, o, offset, support, score_changed, order_changed = map(
        int, (w, o, offset, support, score_changed, order_changed))
    if (CONTEXT_KEYS.get((w, o)) != offset or steps != "8" or not 0 <= support <= 8 or
            not 0 <= score_changed <= support or not 0 <= order_changed <= score_changed):
        raise ValueError("invalid context cell")
    if p not in PROFILES or m not in MODES:
        raise ValueError("unexpected profile or mode")
    def number(value):
        return float(value) if value else None
    ref_ndcg, next_ndcg, ndcg_delta = map(number, (ref_ndcg, next_ndcg, ndcg_delta))
    ref_precision, next_precision, precision_delta = map(
        number, (ref_precision, next_precision, precision_delta))
    if ((ref_ndcg is None) != (next_ndcg is None) or
            (ref_ndcg is None) != (ndcg_delta is None)):
        raise ValueError("undefined NDCG does not reconcile")
    if ref_precision is None or next_precision is None or precision_delta is None:
        raise ValueError("undefined precision")
    for value in (ref_ndcg, next_ndcg, ref_precision, next_precision):
        if value is not None and (not math.isfinite(value) or not 0 <= value <= 1):
            raise ValueError("invalid ranking metric")
    if ndcg_delta is not None and (not math.isfinite(ndcg_delta) or
            abs(ndcg_delta - (next_ndcg - ref_ndcg)) > 1e-10):
        raise ValueError("NDCG delta does not reconcile")
    if (not math.isfinite(precision_delta) or not -1 <= precision_delta <= 1 or
            abs(precision_delta - (next_precision - ref_precision)) > 1e-10):
        raise ValueError("precision delta does not reconcile")
    a, b = validate_arm(values[::2]), validate_arm(values[1::2])
    if order_changed == 0 and (a != b or
            (ndcg_delta is not None and abs(ndcg_delta) > 1e-12) or
            abs(precision_delta) > 1e-12):
        raise ValueError("unchanged ranking changed exposure or ranking results")
    return (w, o, p, m), (
        a, b, support, score_changed, order_changed, ref_ndcg, next_ndcg, ndcg_delta,
        ref_precision, next_precision, precision_delta,
    )


def parse_lane(line):
    c = line.strip().split(",")
    if len(c) != 28 or c[0] != LANE[:-1]:
        raise ValueError("invalid lane width")
    _, w, o, p, m, *v = c
    w, o = int(w), int(o)
    if (w, o) not in LANE_KEYS or p not in PROFILES or m not in MODES:
        raise ValueError("invalid lane key")
    decisions, empty, offered, n, qualified, saturated = map(int, v[:6])
    if not (0 <= decisions <= 28 and 0 <= empty <= decisions and
            decisions-empty <= offered <= 48*(decisions-empty) and
            0 <= qualified <= min(n, decisions-empty) and 0 <= n <= decisions and 0 <= saturated <= n):
        raise ValueError("invalid lane support")
    pool = float(v[6]) if v[6] else None
    rates = [float(x) if x else None for x in v[7:16]]
    counts = list(map(int, v[16:]))
    if any(not 0 <= x <= n for x in counts) or sum(counts[:4]) != n or sum(counts[4:]) != n:
        raise ValueError("invalid lane transitions")
    # Retained targets cannot move down in a passive ordered subset.
    if counts[0]+counts[1] > qualified or counts[2] > n-qualified or counts[6] > n-qualified:
        raise ValueError("lane is not a passive ordered projection")
    if n == 0:
        if pool is not None or any(x is not None for x in rates):
            raise ValueError("undefined lane metrics")
    else:
        if pool is None or not math.isfinite(pool) or not 1 <= pool <= 48:
            raise ValueError("invalid candidate pool")
        if any(x is None or not math.isfinite(x) or not 0 <= x <= 1 for x in rates):
            raise ValueError("invalid lane rate")
        if abs(rates[3]-(counts[0]+counts[2])/n) > 1e-10 or abs(rates[4]-(counts[0]+counts[1])/n) > 1e-10:
            raise ValueError("lane hits do not reconcile")
        if rates[0]+1e-10 < saturated/n or (saturated == n and abs(rates[0]-1) > 1e-10):
            raise ValueError("invalid uniform control")
        for hit, mrr, discount in ((rates[0], rates[1], rates[2]),
                (rates[3], rates[5], rates[7]), (rates[4], rates[6], rates[8])):
            if mrr > discount+1e-10 or discount > hit+1e-10:
                raise ValueError("invalid rank metric order")
    return (w, o, p, m), (decisions, empty, offered, n, qualified, saturated, pool, rates, counts)


def lane_summary(rows):
    decisions, empty, offered, n, qualified, saturated = (sum(r[i] for r in rows) for i in range(6))
    return {"cells": len(rows), "manual_choices": decisions, "empty_lanes": empty, "offered_items": offered,
            "nonempty_fraction": (decisions-empty)/decisions if decisions else None,
            "mean_offered_items": offered/decisions if decisions else None,
            "unseen_choices": n, "qualified_targets": qualified,
            "target_coverage": qualified/n if n else None, "pools_at_most_10": saturated,
            "mean_unseen_pool": sum(r[3]*r[6] for r in rows if r[3])/n if n else None,
            "all_unseen_metrics": {name: sum(r[3]*r[7][i] for r in rows if r[3])/n if n else None
                                   for i, name in enumerate(RATE_NAMES)},
            "paired_transitions": [sum(r[8][i] for r in rows) for i in range(7)]}


def context_summary(rows):
    # Support, score changes, full-order changes and ranking quality are distinct measures.
    result = summarize_session([(r[0], r[1], r[2]) for r in rows])
    result["context_supported_decisions"] = result.pop("recovery_promotions")
    result["context_supported_pairs"] = result.pop("recovery_active_pairs")
    result["context_score_changed_decisions"] = sum(r[3] for r in rows)
    result["context_order_changed_decisions"] = sum(r[4] for r in rows)
    ndcg = [r for r in rows if r[7] is not None]
    result["ndcg_defined_pairs"] = len(ndcg)
    result["ndcg_reference"] = sum(r[5] for r in ndcg) / len(ndcg) if ndcg else None
    result["ndcg_context"] = sum(r[6] for r in ndcg) / len(ndcg) if ndcg else None
    result["ndcg_delta"] = sum(r[7] for r in ndcg) / len(ndcg) if ndcg else None
    result["ndcg_wins"] = sum(r[7] > 1e-12 for r in ndcg)
    result["ndcg_ties"] = sum(abs(r[7]) <= 1e-12 for r in ndcg)
    result["ndcg_losses"] = sum(r[7] < -1e-12 for r in ndcg)
    result["precision_reference"] = sum(r[8] for r in rows) / len(rows) if rows else None
    result["precision_context"] = sum(r[9] for r in rows) / len(rows) if rows else None
    result["precision_delta"] = sum(r[10] for r in rows) / len(rows) if rows else None
    result["precision_wins"] = sum(r[10] > 1e-12 for r in rows)
    result["precision_ties"] = sum(abs(r[10]) <= 1e-12 for r in rows)
    result["precision_losses"] = sum(r[10] < -1e-12 for r in rows)
    return result


def aggregate(lines):
    context, lane = {}, {}
    for line in lines:
        for prefix, parser, table in ((CONTEXT, parse_context, context), (LANE, parse_lane, lane)):
            if prefix in line:
                k, value = parser(line[line.index(prefix):])
                if k in table:
                    raise ValueError("duplicate cell")
                table[k] = value
                break
    for table, keys in ((context, CONTEXT_KEYS), (lane, LANE_KEYS)):
        expected = {(w,o,p,m) for w,o in keys for p in PROFILES for m in MODES}
        if table.keys() != expected:
            raise ValueError("incomplete context or lane matrix")
    # Replay target count and unfiltered pool size cannot depend on rating mode.
    for w,o in LANE_KEYS:
        for p in PROFILES:
            rows = [lane[w,o,p,m] for m in MODES]
            if any((r[0],r[3],r[5],r[6]) != (rows[0][0],rows[0][3],rows[0][5],rows[0][6]) for r in rows):
                raise ValueError("lane target pool differs across rating modes")
    return {"status": "SYNTHETIC_CALIBRATION_ONLY",
            "context_rows": len(context), "lane_rows": len(lane),
            "context": context_summary(list(context.values())),
            "context_by_start_offset_days": {str(d): context_summary([v for k,v in context.items() if CONTEXT_KEYS[k[:2]] == d]) for d in (0,2)},
            "context_drift_by_start_offset_days": {str(d): context_summary([v for k,v in context.items() if CONTEXT_KEYS[k[:2]] == d and k[2] == "DRIFT"]) for d in (0,2)},
            "context_profiles": {p: context_summary([v for k,v in context.items() if k[2] == p]) for p in PROFILES},
            "lane": lane_summary(list(lane.values())),
            "lane_worlds": {str(w): lane_summary([v for k,v in lane.items() if k[0] == w]) for w in (12345,67890)},
            "lane_profiles": {p: lane_summary([v for k,v in lane.items() if k[2] == p]) for p in PROFILES},
            "lane_modes": {m: lane_summary([v for k,v in lane.items() if k[3] == m]) for m in MODES},
            "notes": "Offsets use independent calibration histories, not within-listener longitudinal causal estimates. Support, score changes and full-order changes are separate; none alone proves better choices. NDCG@10/precision@10 are synthetic offline ranking measures, not satisfaction. Discovery metrics include excluded targets as misses; no satisfaction estimate."}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("log", type=Path)
    args = p.parse_args()
    with args.log.open("rb") as f:
        raw = f.read(MAX_BYTES+1)
    if len(raw) > MAX_BYTES:
        raise ValueError("log too large")
    print(json.dumps(aggregate(raw.decode("utf-8").splitlines()), sort_keys=True, indent=2, allow_nan=False))


if __name__ == "__main__":
    main()
