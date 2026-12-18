"""Validate an independent clean synthetic opportunity replay (not user satisfaction)."""
import argparse
import json
from pathlib import Path

PREFIX = "ARIA_PERSONAL_OPPORTUNITY_CAL_V2,"
POOL_SIZES = tuple(range(1008, 1000, -1))
MAX_BYTES = 4 * 1024 * 1024


def _rank_sum_bounds(hits):
    misses = 8 - hits
    return hits + misses * 11, hits * 10 + sum(POOL_SIZES[:misses])


def parse(line):
    cells = line.strip().split(",")
    if len(cells) != 32 or cells[:2] != [PREFIX[:-1], "1"]:
        raise ValueError("invalid independent opportunity row")
    if cells[2:5] != ["CLEAN", "1024", "8"]:
        raise ValueError("unexpected independent fixture")

    promotions, source_sum = map(int, cells[5:7])
    promoted_styles = list(map(int, cells[7:11]))
    baseline_sum, personal_sum, projected_sum = map(int, cells[11:14])
    baseline_hits, personal_hits, projected_hits = map(int, cells[14:17])
    wins, ties, losses = map(int, cells[17:20])
    baseline_styles = list(map(int, cells[20:24]))
    personal_styles = list(map(int, cells[24:28]))
    projected_styles = list(map(int, cells[28:32]))

    if not 0 <= promotions <= 8:
        raise ValueError("invalid promotion count")
    if (promotions == 0 and source_sum != 0) or (
        promotions > 0 and not 11 * promotions <= source_sum <= sum(POOL_SIZES[:promotions])
    ):
        raise ValueError("invalid promoted source ranks")
    if any(not 0 <= count <= promotions for count in promoted_styles) or sum(promoted_styles) != promotions:
        raise ValueError("promoted style counts do not reconcile")
    if promoted_styles[0] or promoted_styles[1]:
        raise ValueError("clean evidence promoted a signed preference")

    if any(not 0 <= hits <= 8 for hits in (baseline_hits, personal_hits, projected_hits)):
        raise ValueError("invalid top-ten hit count")
    if min(wins, ties, losses) < 0 or wins + ties + losses != 8 or wins + losses > promotions:
        raise ValueError("paired transitions do not reconcile")
    for rank_sum, hits in (
        (baseline_sum, baseline_hits),
        (personal_sum, personal_hits),
        (projected_sum, projected_hits),
    ):
        lower, upper = _rank_sum_bounds(hits)
        if not lower <= rank_sum <= upper:
            raise ValueError("rank sum is incompatible with top-ten hits")

    # Projection is paired against the personalized ordering, not the native
    # reference. One promotion can improve one target by 6..1003 places;
    # displacement can worsen one target by exactly one place.
    delta = personal_sum - projected_sum
    if not 6 * wins - losses <= delta <= 1003 * wins - losses:
        raise ValueError("projection rank displacement is impossible")
    if not wins - losses <= projected_hits - personal_hits <= wins:
        raise ValueError("top-ten hits conflict with paired transitions")

    for slots in (baseline_styles, personal_styles, projected_styles):
        if any(value < 0 or value > 80 for value in slots) or sum(slots) != 80:
            raise ValueError("offered style slots do not reconcile")

    # Latent style labels are post-hoc audit only; they never enter ranking.
    displaced_by_style = [
        promoted_styles[index] - (projected_styles[index] - personal_styles[index])
        for index in range(4)
    ]
    if any(not 0 <= displaced <= personal_styles[index]
           for index, displaced in enumerate(displaced_by_style)):
        raise ValueError("top-ten style changes cannot arise from promotions")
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
        "native_reference_mean_unseen_rank": baseline_sum / 8,
        "personalized_mean_unseen_rank": personal_sum / 8,
        "projected_mean_unseen_rank": projected_sum / 8,
        "native_reference_top10_hits": baseline_hits,
        "personalized_top10_hits": personal_hits,
        "projected_top10_hits": projected_hits,
        "projection_wins": wins, "projection_ties": ties, "projection_losses": losses,
        "native_reference_top10_style_slots": baseline_styles,
        "personalized_top10_style_slots": personal_styles,
        "projected_top10_style_slots": projected_styles,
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
            "native reference, personalized ordering and post-hoc projection are paired on the same eight choices",
            "projection is compared only with personalization; it does not replace the native reference",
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
