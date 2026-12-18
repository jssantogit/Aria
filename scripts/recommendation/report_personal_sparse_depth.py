"""Full-rank diagnostic for V2; reconciles against the same top-ten replay."""
import argparse
import json
from pathlib import Path

from report_personal_sparse_noise import aggregate as aggregate_top10, CONDITIONS, MAX_BYTES

PREFIX = "ARIA_PERSONAL_SPARSE_DEPTH_V2,"
STRATA = ("SEEDED_STYLE", "UNSEEDED_STYLE")


def parse(line):
    cells = line.strip().split(",")
    if len(cells) != 15 or cells[0] != PREFIX[:-1] or cells[1] != "2":
        raise ValueError("invalid sparse depth row")
    condition, stratum = cells[2:4]
    if condition not in CONDITIONS or stratum not in STRATA:
        raise ValueError("unexpected depth condition or stratum")
    if tuple(map(int, cells[4:6])) != (1024, 4):
        raise ValueError("unexpected depth denominator")
    ref_sum, next_sum, ref10, next10, ref100, next100, wins, ties, losses = map(int, cells[6:])
    for rank_sum, top10, top100 in ((ref_sum, ref10, ref100), (next_sum, next10, next100)):
        if not 0 <= top10 <= top100 <= 4:
            raise ValueError("invalid rank strata counts")
        middle, outside = top100 - top10, 4 - top100
        lower = top10 + middle * 11 + outside * 101
        upper = top10 * 10 + middle * 100 + outside * 1024
        if not lower <= rank_sum <= upper:
            raise ValueError("rank sum incompatible with top-k counts")
    if min(wins, ties, losses) < 0 or wins + ties + losses != 4:
        raise ValueError("invalid full-rank transitions")
    delta = ref_sum - next_sum
    if not wins - losses * 1023 <= delta <= wins * 1023 - losses:
        raise ValueError("rank sum movement incompatible with transitions")
    if condition == "ABSENT" and (wins or losses or ref_sum != next_sum
                                  or ref10 != next10 or ref100 != next100):
        raise ValueError("absent metadata must preserve full rank")
    return {
        "condition": condition,
        "stratum": stratum,
        "choices": 4,
        "baseline": {"rank_sum": ref_sum, "mean_rank": ref_sum / 4, "top10": ref10, "top100": ref100},
        "personal": {"rank_sum": next_sum, "mean_rank": next_sum / 4, "top10": next10, "top100": next100},
        "mean_rank_improvement": delta / 4,
        "transitions": {"wins": wins, "ties": ties, "losses": losses},
    }


def aggregate(lines):
    lines = list(lines)
    top10 = aggregate_top10(lines)
    rows = [parse(line[line.index(PREFIX):]) for line in lines if PREFIX in line]
    keyed = {(row["condition"], row["stratum"]): row for row in rows}
    expected = {(condition, stratum) for condition in CONDITIONS for stratum in STRATA}
    if len(rows) != len(expected) or set(keyed) != expected:
        raise ValueError("expected exact depth matrix")
    for condition in CONDITIONS:
        pair = [keyed[condition, stratum] for stratum in STRATA]
        summary = next(row for row in top10["conditions"] if row["condition"] == condition)
        for row, suffix in zip(pair, ("seeded_style_hits", "unseeded_style_hits")):
            if row["baseline"] != keyed["CLEAN", row["stratum"]]["baseline"]:
                raise ValueError("depth baseline changed across metadata conditions")
            for arm in ("baseline", "personal"):
                if row[arm]["top10"] != summary[arm][suffix]:
                    raise ValueError("depth and top-ten strata disagree")
        counts = {key: sum(row["transitions"][key] for row in pair)
                  for key in ("wins", "ties", "losses")}
        truncated = summary["transitions"]
        if (counts["wins"] < truncated["rank_wins"] or counts["losses"] < truncated["rank_losses"]
                or counts["ties"] > truncated["rank_ties"]):
            raise ValueError("full and truncated transitions disagree")
    return {
        "status": "SYNTHETIC_SINGLE_LISTENER_RANK_DEPTH_ONLY",
        "catalog_recordings": 1024,
        "underlying_choices": 8,
        "depth": [keyed[condition, stratum] for condition in CONDITIONS for stratum in STRATA],
        "top10_report": top10,
        "limitations": [
            "same eight choices, not independent samples across conditions",
            "mean rank and top-100 describe ordering, not satisfaction",
            "no winner selection or production activation",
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
