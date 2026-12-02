"""Strict parser for the versioned 4096-track sparse personal-library stress fixture."""
import argparse
import json
import math
from itertools import combinations_with_replacement
from pathlib import Path

PREFIX = "ARIA_PERSONAL_SPARSE_LIBRARY_V1,"
EXPECTED = (1, 4096, 12, 8, 4, 8, 140, 3956, 48, 400, 16384)
MAX_BYTES = 4 * 1024 * 1024


def parse(line):
    cells = line.strip().split(",")
    if len(cells) != 26 or cells[0] != PREFIX[:-1]:
        raise ValueError("invalid sparse-library row")
    fixed = tuple(map(int, cells[1:12]))
    if fixed != EXPECTED:
        raise ValueError("unexpected fixture or incomplete candidate reads")
    observed_fraction = float(cells[12])
    if not math.isfinite(observed_fraction) or abs(observed_fraction - 12 / 4096) > 1e-12:
        raise ValueError("invalid sparse-history fraction")
    rates = [float(value) for value in cells[13:19]]
    if any(not math.isfinite(value) or not 0 <= value <= 1 for value in rates):
        raise ValueError("invalid ranking metric")
    counts = list(map(int, cells[19:26]))
    if any(value < 0 or value > 4 for value in counts):
        raise ValueError("invalid paired transition count")
    both, gained, lost, miss, wins, ties, losses = counts
    if both + gained + lost + miss != 4 or wins + ties + losses != 4:
        raise ValueError("paired transitions do not reconcile")
    baseline_hit, personal_hit, baseline_mrr, personal_mrr, baseline_discount, personal_discount = rates
    if abs(baseline_hit - (both + lost) / 4) > 1e-10:
        raise ValueError("baseline hit rate does not reconcile")
    if abs(personal_hit - (both + gained) / 4) > 1e-10:
        raise ValueError("personal hit rate does not reconcile")
    for hit, mrr, discount in (
        (baseline_hit, baseline_mrr, baseline_discount),
        (personal_hit, personal_mrr, personal_discount),
    ):
        if mrr > discount + 1e-10 or discount > hit + 1e-10:
            raise ValueError("rank metric ordering is invalid")
        # Four choices, top ten: both metrics must arise from the SAME
        # multiset of integral hit ranks, with misses contributing zero.
        hits = round(hit * 4)
        feasible = any(
            abs(sum(1 / rank for rank in ranks) / 4 - mrr) <= 1e-10
            and abs(sum(1 / math.log2(rank + 1) for rank in ranks) / 4 - discount) <= 1e-10
            for ranks in combinations_with_replacement(range(1, 11), hits)
        )
        if not feasible:
            raise ValueError("rank metrics cannot arise from the reported hits")
    # Match the exact positive-control contract asserted in the Android test.
    if (both, gained, lost, miss, wins, ties, losses) != (0, 4, 0, 0, 4, 0, 0):
        raise ValueError("positive-control paired transitions violate the fixture contract")
    return {
        "fixture_version": fixed[0],
        "catalog_recordings": fixed[1],
        "history_events": fixed[2],
        "seed_events": fixed[3],
        "target_choices": fixed[4],
        "explicit_ratings": fixed[5],
        "metadata_complete": fixed[6],
        "metadata_unknown": fixed[7],
        "metadata_batches": fixed[8],
        "maximum_batch_size": fixed[9],
        "metadata_ids_read": fixed[10],
        "observed_fraction": observed_fraction,
        "baseline": {"hit_at_10": baseline_hit, "mrr_at_10": baseline_mrr,
                     "discounted_hit_at_10": baseline_discount},
        "personal": {"hit_at_10": personal_hit, "mrr_at_10": personal_mrr,
                     "discounted_hit_at_10": personal_discount},
        "transitions": {"both_hit": both, "gained_hit": gained, "lost_hit": lost,
                        "both_miss": miss, "rank_wins": wins, "rank_ties": ties,
                        "rank_losses": losses},
    }


def aggregate(lines):
    rows = [line[line.index(PREFIX):] for line in lines if PREFIX in line]
    if len(rows) != 1:
        raise ValueError("expected exactly one sparse-library benchmark row")
    return {
        "status": "SYNTHETIC_SINGLE_LISTENER_STRESS_ONLY",
        "result": parse(rows[0]),
        "limitations": [
            "one synthetic listener and one versioned local catalog",
            "positive-control choices are not a real satisfaction estimate",
            "no population scaling, holdout data, or production activation",
        ],
    }


CONTROL_PREFIX = "ARIA_PERSONAL_SPARSE_CONTROL_V1,"


def parse_control(line):
    cells = line.strip().split(",")
    if len(cells) != 18 or cells[0] != CONTROL_PREFIX[:-1]:
        raise ValueError("invalid sparse control row")
    condition = cells[1]
    expected = {"ABSENT": (4096, 4, 0), "CROWDED": (4096, 4, 128)}
    if condition not in expected or tuple(map(int, cells[2:5])) != expected[condition]:
        raise ValueError("unexpected sparse control fixture")
    rates = list(map(float, cells[5:11]))
    if any(not math.isfinite(value) or not 0 <= value <= 1 for value in rates):
        raise ValueError("invalid sparse control metric")
    counts = list(map(int, cells[11:18]))
    if any(value < 0 or value > 4 for value in counts):
        raise ValueError("invalid sparse control transition")
    both, gained, lost, miss, wins, ties, losses = counts
    if both + gained + lost + miss != 4 or wins + ties + losses != 4:
        raise ValueError("control transitions do not reconcile")
    if gained > wins or lost > losses or miss > ties:
        raise ValueError("hit and rank transitions contradict")
    bh, ph, bm, pm, bd, pd = rates
    if abs(bh - (both + lost) / 4) > 1e-10 or abs(ph - (both + gained) / 4) > 1e-10:
        raise ValueError("control hit rates do not reconcile")
    for hit, mrr, discount in ((bh, bm, bd), (ph, pm, pd)):
        if not (hit / 10 - 1e-10 <= mrr <= discount + 1e-10 <= hit + 2e-10):
            raise ValueError("invalid control rank metric ordering")
        if not any(
            abs(sum(1 / rank for rank in ranks) / 4 - mrr) <= 1e-10
            and abs(sum(1 / math.log2(rank + 1) for rank in ranks) / 4 - discount) <= 1e-10
            for ranks in combinations_with_replacement(range(1, 11), round(hit * 4))
        ):
            raise ValueError("control rank metrics cannot arise from reported hits")
    if ties == 4 and any(abs(a - b) > 1e-10 for a, b in ((bh, ph), (bm, pm), (bd, pd))):
        raise ValueError("all rank ties must yield equal metrics")
    if condition == "ABSENT" and (wins != 0 or ties != 4 or losses != 0):
        raise ValueError("missing metadata must preserve baseline ranking")
    return {
        "condition": condition,
        "catalog_recordings": 4096,
        "target_choices": 4,
        "semantic_competitors": expected[condition][2],
        "baseline": {"hit_at_10": bh, "mrr_at_10": bm, "discounted_hit_at_10": bd},
        "personal": {"hit_at_10": ph, "mrr_at_10": pm, "discounted_hit_at_10": pd},
        "transitions": dict(zip(
            ("both_hit", "gained_hit", "lost_hit", "both_miss", "rank_wins", "rank_ties", "rank_losses"),
            counts,
        )),
    }


def aggregate_controls(lines):
    # V1 positive control remains an independent required result.
    lines = list(lines)
    result = aggregate(lines)
    controls = {}
    for line in lines:
        if CONTROL_PREFIX not in line:
            continue
        row = parse_control(line[line.index(CONTROL_PREFIX):])
        condition = row["condition"]
        if condition in controls:
            raise ValueError("duplicate sparse control")
        controls[condition] = row
    if set(controls) != {"ABSENT", "CROWDED"}:
        raise ValueError("missing sparse control condition")
    result["controls"] = controls
    result["limitations"].append(
        "same four choices across conditions; competitors are not negative labels"
    )
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    parser.add_argument("--controls", action="store_true", help="require both V1 stress controls")
    args = parser.parse_args()
    with args.log.open("rb") as stream:
        raw = stream.read(MAX_BYTES + 1)
    if len(raw) > MAX_BYTES:
        raise ValueError("log too large")
    report = aggregate_controls if args.controls else aggregate
    print(json.dumps(report(raw.decode("utf-8").splitlines()),
                     sort_keys=True, indent=2, allow_nan=False))


if __name__ == "__main__":
    main()
