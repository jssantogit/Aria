#!/usr/bin/env python3
"""Read-only V2 catalog study: exact positive tag membership, NOT playability."""
import argparse
import json
from collections import Counter, defaultdict
from pathlib import Path

from catalog_musicbrainz_editorial_inventory import read_categories, read_label_crosswalk
from catalog_recording_tag_global_eligibility import fields, ident, tables
from catalog_recording_tag_taxonomy_capacity import copy_name

TABLES = {"artist_tag", "release_group_tag", "recording_tag"}
PRIORITY = {"r&b", "classical", "ambient", "folk", "country", "funk", "disco",
            "progressive metal", "thrash metal", "heavy metal", "djent", "v-pop"}


def tally(stream, table, ids):
    positive, strong = Counter(), Counter()
    for lineno, raw in enumerate(stream, 1):
        p = raw.rstrip(b"\n").split(b"\t")
        if len(p) != 4:
            raise ValueError(f"{table}: unexpected schema at row {lineno}")
        tag = ident(p[1])
        if tag not in ids:
            continue
        ident(p[0])
        votes = int(p[2])
        if votes > 0:
            positive[tag] += 1
        if votes >= 2:
            strong[tag] += 1
    return positive, strong


def audit(derived, root, snapshot):
    categories = read_categories(root)
    crosswalk = read_label_crosswalk(root)
    target = {crosswalk.get(r["route"], r["route"]) for r in categories}
    ids = {}
    by_name = {}
    for _, stream in tables(derived, {"tag"}):
        for p in fields(stream, "tag"):
            name = copy_name(p[1]) if b"\\" in p[1] else p[1].decode("utf-8")
            if name not in target:
                continue
            tag = ident(p[0])
            if name in by_name or tag in ids:
                raise ValueError("duplicate tag mapping")
            ids[tag] = name
            by_name[name] = tag
    counts = {}
    for table, stream in tables(derived, TABLES):
        counts[table] = tally(stream, table, ids)
    rows = []
    for row in categories:
        label = crosswalk.get(row["route"], row["route"])
        tag = by_name.get(label)
        rows.append(dict(row, exact_tag=label, tag_present=tag is not None,
                         **{table: {"positive": counts[table][0][tag],
                                    "strong": counts[table][1][tag]}
                            for table in sorted(TABLES)}))
    summary = {}
    for name, subset in (("all", rows), ("root", [r for r in rows if not r["parent"]]),
                         ("subgenre", [r for r in rows if r["parent"]])):
        summary[name] = {"routes": len(subset),
                         "tag_present": sum(r["tag_present"] for r in subset),
                         **{t: {f"at_least_{n}": sum(r[t]["positive"] >= n for r in subset)
                                for n in (1, 12, 50, 100)} for t in sorted(TABLES)}}
    return {"snapshot": snapshot, "attribution": "MusicBrainz contributors",
            "scope": "exact positive tag associations in derived snapshot; static editorial routes only",
            "limitations": ["No official release eligibility, matching to AMS, ranking, or cross-entity propagation.",
                            "Positive counts are associations per route, not distinct catalog totals.",
                            "Dynamic-only genres and release-level tags are outside this first audit."],
            "summary": summary, "rows": rows}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--root", type=Path, default=Path("."))
    p.add_argument("--derived", type=Path, required=True)
    p.add_argument("--snapshot", required=True)
    p.add_argument("--output", type=Path, required=True)
    args = p.parse_args()
    result = audit(args.derived, args.root, args.snapshot)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result["summary"], indent=2))
    print("| Route | Artists | Release groups | Recordings |")
    print("| --- | ---: | ---: | ---: |")
    for r in result["rows"]:
        if r["route"] in PRIORITY:
            print(f'| {r["route"]} | {r["artist_tag"]["positive"]} | '
                  f'{r["release_group_tag"]["positive"]} | {r["recording_tag"]["positive"]} |')


if __name__ == "__main__":
    main()
