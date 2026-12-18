"""Report the fixed capped mixed-taste replay, not a policy selector."""
import argparse
import json
from pathlib import Path

PREFIX = "ARIA_PERSONAL_POLARITY_V1,"
POOLS = {"LIKED_STYLE": (220, 219), "DISLIKED_STYLE": (218, 217), "UNSEEDED_STYLE": (216, 215)}
MAX_BYTES = 4 * 1024 * 1024


def feasible(sum_rank, hits, pools):
    return [(a, sum_rank - a) for a in range(1, pools[0] + 1)
            if 1 <= sum_rank - a <= pools[1]
            and int(a <= 10) + int(sum_rank - a <= 10) == hits]


def parse(line):
    cells = line.strip().split(",")
    if len(cells) != 13 or cells[:2] != [PREFIX[:-1], "1"]:
        raise ValueError("invalid polarity row")
    label = cells[2]
    if label not in POOLS or tuple(map(int, cells[3:6])) != (384, 164, 2):
        raise ValueError("unexpected capped fixture")
    before, after, hits_a, hits_b, wins, ties, losses = map(int, cells[6:])
    if any(not 0 <= n <= 2 for n in (hits_a, hits_b, wins, ties, losses)) or wins + ties + losses != 2:
        raise ValueError("invalid paired counts")
    first = feasible(before, hits_a, POOLS[label])
    second = feasible(after, hits_b, POOLS[label])
    if not any(
        (sum(y < x for x, y in zip(a, b)), sum(y == x for x, y in zip(a, b)),
         sum(y > x for x, y in zip(a, b))) == (wins, ties, losses)
        for a in first for b in second
    ):
        raise ValueError("incompatible rank sums, hits or transitions")
    return {
        "style_group": label,
        "choices": 2,
        "reference_mean_unseen_rank": before / 2,
        "reserved_mean_unseen_rank": after / 2,
        "mean_rank_improvement": (before - after) / 2,
        "reference_top10_hits": hits_a,
        "reserved_top10_hits": hits_b,
        "wins": wins, "ties": ties, "losses": losses,
    }


def aggregate(lines):
    rows = [parse(line[line.index(PREFIX):]) for line in lines if PREFIX in line]
    keyed = {row["style_group"]: row for row in rows}
    if len(rows) != len(POOLS) or set(keyed) != set(POOLS):
        raise ValueError("expected exactly three fixed polarity strata")
    return {
        "status": "SYNTHETIC_CAPPED_DONOR_CALIBRATION_ONLY",
        "catalog_recordings": 384, "rated_donors": 164, "choices": 6,
        "groups": [keyed[label] for label in POOLS],
        "limitations": [
            "two fixed positive manual choices per stratum; disliked-style targets are deliberate counterexamples",
            "unseen conditional ranks, not the normal recommendation list",
            "clean synthetic metadata, no satisfaction estimate, no winner selection",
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
