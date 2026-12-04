"""Audit offered-slot concentration alongside the V2 full-rank replay."""
import argparse
import json
from pathlib import Path

from report_personal_sparse_depth import aggregate as aggregate_depth
from report_personal_sparse_noise import CONDITIONS, MAX_BYTES

PREFIX = "ARIA_PERSONAL_SPARSE_EXPOSURE_V2,"


def parse(line):
    cells = line.strip().split(",")
    if len(cells) != 20 or cells[0] != PREFIX[:-1] or cells[1] != "2":
        raise ValueError("invalid sparse exposure row")
    condition = cells[2]
    if condition not in CONDITIONS or tuple(map(int, cells[3:6])) != (1024, 8, 10):
        raise ValueError("unexpected exposure denominator")

    def arm(values):
        styles = values[:4]
        recordings, artists, unknown = values[4:]
        if min(styles) < 0 or sum(styles) != 80:
            raise ValueError("invalid offered-slot style counts")
        # V2 has one unique canonical artist per recording. Repeated offers
        # count as slots but cannot increase the number of distinct identities.
        if not 10 <= recordings <= 80 or artists != recordings or not 0 <= unknown <= 80:
            raise ValueError("invalid distinct identity or unknown coverage counts")
        if condition == "CLEAN" and unknown != 0:
            raise ValueError("complete metadata has unknown slots")
        if condition == "ABSENT" and unknown != 80:
            raise ValueError("absent metadata has known slots")
        return {
            "positive_seed_style_slots": styles[0],
            "negative_seed_style_slots": styles[1],
            "unseeded_style_2_slots": styles[2],
            "unseeded_style_3_slots": styles[3],
            "distinct_recordings": recordings,
            "distinct_artists": artists,
            "repeat_slots": 80 - recordings,
            "unknown_metadata_slots": unknown,
        }

    reference = arm(list(map(int, cells[6:13])))
    personal = arm(list(map(int, cells[13:20])))
    if condition == "ABSENT" and reference != personal:
        raise ValueError("absent metadata violates exposure parity")
    return {"condition": condition, "baseline": reference, "personal": personal}


def aggregate(lines):
    lines = list(lines)
    depth = aggregate_depth(lines)
    rows = [parse(line[line.index(PREFIX):]) for line in lines if PREFIX in line]
    by_condition = {row["condition"]: row for row in rows}
    if len(rows) != len(CONDITIONS) or set(by_condition) != set(CONDITIONS):
        raise ValueError("expected one exposure row per condition")

    def without_coverage(arm):
        return {key: value for key, value in arm.items() if key != "unknown_metadata_slots"}

    for condition in CONDITIONS:
        row = by_condition[condition]
        if without_coverage(row["baseline"]) != without_coverage(by_condition["CLEAN"]["baseline"]):
            raise ValueError("baseline offerings changed across metadata conditions")
        top10 = next(item for item in depth["top10_report"]["conditions"] if item["condition"] == condition)
        for arm in ("baseline", "personal"):
            offered = row[arm]
            hits = top10[arm]
            if (hits["seeded_style_hits"] > offered["positive_seed_style_slots"]
                    or hits["unseeded_style_hits"] > offered["unseeded_style_2_slots"] + offered["unseeded_style_3_slots"]):
                raise ValueError("target hits exceed offered style slots")
            usable = top10["usable_metadata"]
            # A recording can appear at most once per decision.
            if (offered["unknown_metadata_slots"] > min(80, (1024 - usable) * 8)
                    or 80 - offered["unknown_metadata_slots"] > min(80, usable * 8)):
                raise ValueError("offered coverage exceeds available metadata")
    return {
        "status": "SYNTHETIC_SINGLE_LISTENER_OFFERED_EXPOSURE_ONLY",
        "catalog_recordings": 1024,
        "decisions_per_condition": 8,
        "offered_slots_per_arm": 80,
        "exposure": [by_condition[condition] for condition in CONDITIONS],
        "rank_depth_report": depth,
        "limitations": [
            "latent styles are evaluation-only, not available to the ranking policy",
            "offered slots are not consumed tracks or listening satisfaction",
            "same eight decisions reused across four metadata conditions",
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
