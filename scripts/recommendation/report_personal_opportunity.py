"""Audit the post-hoc V2 discovery-only opportunity projection."""
import argparse
import json
from pathlib import Path

from report_personal_sparse_noise import CONDITIONS, MAX_BYTES

PREFIX = "ARIA_PERSONAL_OPPORTUNITY_V1,"
POOLS = tuple(range(1016, 1008, -1))


def parse(line):
    cells = line.strip().split(",")
    if len(cells) != 14 or cells[:2] != [PREFIX[:-1], "1"]:
        raise ValueError("invalid opportunity row")
    condition = cells[2]
    if condition not in CONDITIONS or tuple(map(int, cells[3:5])) != (1024, 8):
        raise ValueError("unexpected opportunity fixture")
    promotions, source_sum, before, after, hits_a, hits_b, wins, ties, losses = map(int, cells[5:])
    if not 0 <= promotions <= 8 or not 11 * promotions <= source_sum <= sum(POOLS[:promotions]):
        raise ValueError("invalid promotion source bounds")
    if min(wins, ties, losses, hits_a, hits_b) < 0 or max(hits_a, hits_b) > 8:
        raise ValueError("invalid opportunity transitions")
    if wins + ties + losses != 8 or wins + losses > promotions:
        raise ValueError("unreconciled opportunity transitions")
    for rank_sum, hits in ((before, hits_a), (after, hits_b)):
        if not hits + (8 - hits) * 11 <= rank_sum <= hits * 10 + sum(POOLS[:8 - hits]):
            raise ValueError("rank sum incompatible with top-ten hits")
    # At most one item moves from beyond ten to five. A target can win
    # by that move or lose exactly one position; all other targets tie.
    delta = before - after
    if not 6 * wins - losses <= delta <= 1011 * wins - losses:
        raise ValueError("invalid rank displacement")
    if delta + losses > source_sum - 11 * (promotions - wins) - 5 * wins:
        raise ValueError("improvement exceeds promotion source ranks")
    if not -losses <= hits_b - hits_a <= wins:
        raise ValueError("top-ten hits incompatible with transitions")
    # Every winning target was itself promoted from outside the top ten.
    if hits_b - hits_a < wins - losses:
        raise ValueError("missing gained hit")
    if condition == "ABSENT" and promotions:
        raise ValueError("no-affinity control must abstain")
    return {
        "condition": condition,
        "choices": 8,
        "promotions": promotions,
        "mean_promoted_from_rank": source_sum / promotions if promotions else None,
        "reference_mean_unseen_rank": before / 8,
        "projected_mean_unseen_rank": after / 8,
        "reference_top10_hits": hits_a,
        "projected_top10_hits": hits_b,
        "wins": wins, "ties": ties, "losses": losses,
    }


def aggregate(lines):
    rows = [parse(line[line.index(PREFIX):]) for line in lines if PREFIX in line]
    keyed = {row["condition"]: row for row in rows}
    if len(rows) != len(CONDITIONS) or set(keyed) != set(CONDITIONS):
        raise ValueError("expected exact four-condition opportunity matrix")
    return {
        "status": "POST_HOC_SYNTHETIC_DISCOVERY_DIAGNOSTIC_ONLY",
        "conditions": [keyed[condition] for condition in CONDITIONS],
        "limitations": [
            "same eight V2 choices; not independent validation",
            "zero signed adjustment does not establish genre diversity or preference",
            "conditional unseen ranking, not playback or production activation",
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
