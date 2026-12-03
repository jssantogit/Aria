"""Validate an independent clean synthetic opportunity replay (not user satisfaction)."""
import argparse
import json
from pathlib import Path

PREFIX = "ARIA_PERSONAL_OPPORTUNITY_CAL_V1,"
POOL_SIZES = tuple(range(1008, 1000, -1))
MAX_BYTES = 4 * 1024 * 1024


def parse(line):
    cells = line.strip().split(",")
    if len(cells) != 26 or cells[:2] != [PREFIX[:-1], "1"]:
        raise ValueError("invalid independent opportunity row")
    if cells[2:5] != ["CLEAN", "1024", "8"]:
        raise ValueError("unexpected independent fixture")
    promotions, source_sum = map(int, cells[5:7])
    promoted_styles = list(map(int, cells[7:11]))
    before, after, hits_a, hits_b, wins, ties, losses = map(int, cells[11:18])
    before_styles = list(map(int, cells[18:22]))
    after_styles = list(map(int, cells[22:26]))
    if not 0 <= promotions <= 8 or not 11 * promotions <= source_sum <= sum(POOL_SIZES[:promotions]):
        raise ValueError("invalid promoted source ranks")
    if any(not 0 <= count <= promotions for count in promoted_styles) or sum(promoted_styles) != promotions:
        raise ValueError("promoted style counts do not reconcile")
    if promoted_styles[0] or promoted_styles[1]:
        raise ValueError("clean evidence promoted a signed preference")
    if min(hits_a, hits_b, wins, ties, losses) < 0 or max(hits_a, hits_b) > 8:
        raise ValueError("invalid paired rank counts")
    if wins + ties + losses != 8 or wins + losses > promotions:
        raise ValueError("paired transitions do not reconcile")
    for rank_sum, hits in ((before, hits_a), (after, hits_b)):
        if not hits + (8 - hits) * 11 <= rank_sum <= hits * 10 + sum(POOL_SIZES[:8 - hits]):
            raise ValueError("rank sum is incompatible with top-ten hits")
    delta = before - after
    if not 6 * wins - losses <= delta <= 1003 * wins - losses:
        raise ValueError("rank displacement is impossible")
    if delta + losses > source_sum - 11 * (promotions - wins) - 5 * wins:
        raise ValueError("rank improvement exceeds promotion source ranks")
    if not wins - losses <= hits_b - hits_a <= wins:
        raise ValueError("top-ten hits conflict with paired transitions")
    if any(value < 0 or value > 80 for value in before_styles + after_styles):
        raise ValueError("invalid latent style exposure counts")
    if sum(before_styles) != 80 or sum(after_styles) != 80:
        raise ValueError("offered style slots do not reconcile")
    # Every promotion inserts one unsigned item into top ten and displaces
    # exactly one previous slot. Reconcile the latent audit counts without
    # allowing those labels to influence the projection.
    displaced_by_style = [
        promoted_styles[index] - (after_styles[index] - before_styles[index])
        for index in range(4)
    ]
    if any(not 0 <= displaced <= before_styles[index]
           for index, displaced in enumerate(displaced_by_style)):
        raise ValueError("top-ten style changes cannot arise from the promotions")
    if sum(displaced_by_style) != promotions:
        raise ValueError("top-ten displaced slots do not reconcile with promotions")
    return {
        "condition": "CLEAN",
        "catalog_recordings": 1024,
        "rated_donors": 16,
        "choices": 8,
        "promotions": promotions,
        "promoted_style_counts": {
            "liked": promoted_styles[0], "disliked": promoted_styles[1],
            "unseeded_a": promoted_styles[2], "unseeded_b": promoted_styles[3],
        },
        "mean_promoted_from_rank": source_sum / promotions if promotions else None,
        "reference_mean_unseen_rank": before / 8,
        "projected_mean_unseen_rank": after / 8,
        "reference_top10_hits": hits_a,
        "projected_top10_hits": hits_b,
        "wins": wins, "ties": ties, "losses": losses,
        "reference_top10_style_slots": before_styles,
        "projected_top10_style_slots": after_styles,
    }


def aggregate(lines):
    rows = [parse(line[line.index(PREFIX):]) for line in lines if PREFIX in line]
    if len(rows) != 1:
        raise ValueError("expected exactly one independent clean opportunity row")
    return {
        "status": "INDEPENDENT_SYNTHETIC_OPPORTUNITY_DIAGNOSTIC_ONLY",
        "result": rows[0],
        "limitations": [
            "independent deterministic synthetic catalog and seed, not real listener data",
            "manual completed choices are positive observations, not exhaustive relevance",
            "existing production controlled exploration runs before this post-hoc projection",
            "no satisfaction estimate, holdout or production activation",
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
    print(json.dumps(aggregate(raw.decode("utf-8").splitlines()),
                     indent=2, sort_keys=True, allow_nan=False))


if __name__ == "__main__":
    main()
