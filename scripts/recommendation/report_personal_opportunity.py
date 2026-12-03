"""Audit the post-hoc V2 discovery-only opportunity projection."""
import argparse
import json
from pathlib import Path

from report_personal_sparse_noise import CONDITIONS, MAX_BYTES

PREFIX = "ARIA_PERSONAL_OPPORTUNITY_V1,"
POOLS = tuple(range(1016, 1008, -1))


def parse(line):
    cells = line.strip().split(",")
    if len(cells) != 18 or cells[:2] != [PREFIX[:-1], "1"]:
        raise ValueError("invalid opportunity row")
    condition = cells[2]
    if condition not in CONDITIONS or tuple(map(int, cells[3:5])) != (1024, 8):
        raise ValueError("unexpected opportunity fixture")
    promotions, source_sum = map(int, cells[5:7])
    style_counts = list(map(int, cells[7:11]))
    before, after, hits_a, hits_b, wins, ties, losses = map(int, cells[11:])
    if not 0 <= promotions <= 8 or not 11 * promotions <= source_sum <= sum(POOLS[:promotions]):
        raise ValueError("invalid promotion source bounds")
    if len(style_counts) != 4 or any(not 0 <= n <= promotions for n in style_counts) or sum(style_counts) != promotions:
        raise ValueError("promoted latent style counts do not reconcile")
    if condition == "CLEAN" and (style_counts[0] or style_counts[1]):
        raise ValueError("complete metadata promoted a signed style as unsigned")
    if min(wins, ties, losses, hits_a, hits_b) < 0 or max(hits_a, hits_b) > 8:
        raise ValueError("invalid opportunity transitions")
    if wins + ties + losses != 8 or wins > promotions or losses > promotions:
        raise ValueError("unreconciled opportunity transitions")
    for rank_sum, hits in ((before, hits_a), (after, hits_b)):
        if not hits + (8 - hits) * 11 <= rank_sum <= hits * 10 + sum(POOLS[:8 - hits]):
            raise ValueError("rank sum incompatible with top-ten hits")
    # A single insertion at rank five can improve one chosen target, displace
    # another by exactly one position, or leave it unchanged.
    delta = before - after
    if not 6 * wins - losses <= delta <= 1011 * wins - losses:
        raise ValueError("invalid rank displacement")
    if delta + losses > source_sum - 11 * (promotions - wins) - 5 * wins:
        raise ValueError("improvement exceeds promotion source ranks")
    # A displaced target can move from rank 5..9 without leaving the top ten;
    # only a displacement from rank 10 causes a hit loss.
    if not wins - losses <= hits_b - hits_a <= wins:
        raise ValueError("top-ten hit changes do not match paired rank transitions")
    if condition == "ABSENT" and promotions:
        raise ValueError("no-affinity control must abstain")
    return {
        "condition": condition,
        "choices": 8,
        "promotions": promotions,
        "promoted_style_counts": {
            "liked": style_counts[0], "disliked": style_counts[1],
            "unseeded_a": style_counts[2], "unseeded_b": style_counts[3],
        },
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
