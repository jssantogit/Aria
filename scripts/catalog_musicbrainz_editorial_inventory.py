#!/usr/bin/env python3
"""Read-only planning inventory for the editorial Aria taxonomy.

Consumes a capacity audit and the official genre table from its matching core
snapshot via the existing pinned exporter. Never creates or signs shards.
"""
import argparse
import json
import re
import sys
from pathlib import Path
from uuid import UUID

SOURCES = {
    "primary": ("CanonicalPublicDiscovery.kt", "canonicalExploreGenres"),
    "style": ("CanonicalGenreTaxonomy.kt", "canonicalExploreSubgenres"),
}
UI = Path("app/src/main/java/com/music/aria/ui")
ROW = re.compile(r'^\s*CanonicalExploreGenre\("([^"]+)",\s*"([^"]+)"(?:,\s*"([^"]+)")?\),\s*$')
# Reviewed spelling/abbreviation differences, NOT broader/narrower genres.
# The matching snapshot still must contain the exact official destination.
def read_label_crosswalk(root):
    source = (root / UI / "CanonicalGenreTaxonomy.kt").read_text(encoding="utf-8")
    marker = "internal val canonicalMusicBrainzGenreLabels = mapOf("
    if source.count(marker) != 1:
        raise ValueError("missing or ambiguous MusicBrainz label table")
    block = source.split(marker, 1)[1].split("\n)", 1)[0]
    result = {}
    for line in block.splitlines():
        if not line.strip():
            continue
        match = re.fullmatch(r'\s*"([^"]+)" to "([^"]+)",\s*', line)
        if match is None:
            raise ValueError("unrecognized MusicBrainz label row: " + line)
        route, label = match.groups()
        if route in result or route == label:
            raise ValueError("duplicate or redundant label row")
        result[route] = label
    return result

CONTROL = {"indie pop", "alternative rock", "trap", "house", "neo soul",
           "jazz fusion", "death metal", "black metal", "baroque",
           "indie folk", "dark ambient", "post-punk"}
POWER_METAL_ID = "f0b0aa5f-ed81-456b-85ab-492002a29eeb"
SCOPE = "official_taxonomy_snapshot_eligible_capacity_aggregate"

def read_categories(root):
    rows = []
    for kind, (file, var) in SOURCES.items():
        source = (root / UI / file).read_text(encoding="utf-8")
        starts = re.findall(r"(?m)^internal val " + var + r"[^\n]*= listOf\(\s*$", source)
        if len(starts) != 1:
            raise ValueError("missing or ambiguous Kotlin list: " + var)
        block = source.split(starts[0], 1)[1].split("\n)", 1)[0]
        for line in block.splitlines():
            if not line.strip() or line.lstrip().startswith("//"):
                continue
            match = ROW.fullmatch(line)
            if match is None:
                raise ValueError("unrecognized taxonomy row: " + line)
            route, title, parent = match.groups()
            rows.append({"route": route, "title": title, "parent": parent,
                         "primary_shortcut": kind == "primary"})
    validate_categories(rows)
    return rows

def validate_categories(rows):
    by_route = {r["route"]: r for r in rows}
    if len(by_route) != len(rows):
        raise ValueError("duplicate editorial route")
    if "hard metal" in by_route or by_route.get("power metal", {}).get("parent") != "metal":
        raise ValueError("Power Metal editorial correction is missing")
    if not CONTROL <= by_route.keys():
        raise ValueError("original control corpus missing")
    for row in rows:
        seen = {row["route"]}
        parent = row["parent"]
        while parent is not None:
            if parent in seen or parent not in by_route:
                raise ValueError("cycle or missing parent: " + row["route"])
            seen.add(parent)
            parent = by_route[parent]["parent"]

def join_inventory(rows, official, report, snapshot, labels):
    if report.get("scope") != SCOPE or report.get("snapshot") != snapshot:
        raise ValueError("capacity report snapshot/scope mismatch")
    if report.get("fixed_corpus_control_verified") is not True:
        raise ValueError("capacity report lacks independent control validation")
    scenarios = report["scenarios"]
    counts = {r["tag"]: r for r in scenarios}
    if len(counts) != len(scenarios) or set(counts) != set(official):
        raise ValueError("capacity report does not cover this official vocabulary")
    capacity = {}
    for r in report["capacity"]:
        if r["target"] == 12 and r["cap"] == 1024:
            if r["tag"] in capacity:
                raise ValueError("duplicate capacity row")
            capacity[r["tag"]] = r
    if set(capacity) != set(official):
        raise ValueError("missing target=12/cap=1024 capacity rows")
    output = []
    for row in rows:
        route = row["route"]
        label = labels.get(route, route)
        item = dict(row, mb_query_candidate=label, mbid=None, official_name=None,
                    evidence_status="unmatched_in_snapshot", capacity=None,
                    publication_status="review_required")
        if label in official:
            name, gid = official[label]
            if str(UUID(gid)) != gid or UUID(gid).int == 0:
                raise ValueError("invalid official MBID")
            if route == "power metal" and gid != POWER_METAL_ID:
                raise ValueError("unexpected Power Metal MBID")
            stats = counts[label]
            if stats["official_name"] != name:
                raise ValueError("official name mismatch")
            item.update(mbid=gid, official_name=name,
                        evidence_status="reviewed_label" if route != label else "exact_official",
                        positive=stats["positive"],
                        eligible_positive=stats["eligible_positive"],
                        eligible_two_or_more=stats["eligible_two_or_more"],
                        capacity=capacity[label])
        output.append(item)
    mapped = [r["mbid"] for r in output if r["mbid"]]
    if len(mapped) != len(set(mapped)):
        raise ValueError("duplicate MBID mapping requires editorial review")
    return {"scope": "aria_editorial_index_planning_only", "snapshot": snapshot,
            "primary_shortcuts": sum(r["primary_shortcut"] for r in rows),
            "editorial_categories": len(rows), "matched": len(mapped),
            "unmatched": len(rows)-len(mapped), "shards_approved": 0,
            "attribution": "MusicBrainz contributors",
            "source_url": report.get("source_url"),
            "report_license": "CC BY-NC-SA 3.0",
            "report_license_url": "https://creativecommons.org/licenses/by-nc-sa/3.0/",
            "limitations": ["no automatic alias inference", "no live AMS coverage",
                            "no live MB validation or playback proof",
                            "no exact genre-level distinct artist or album counts",
                            "capacity is not genre precision or actual encoded package size",
                            "unmatched is not proof that a musical style does not exist"],
            "categories": output}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path("."))
    parser.add_argument("--exporter", type=Path, required=True,
                        help="existing pinned exporter checkout, after source verification")
    parser.add_argument("--core", type=Path, required=True)
    parser.add_argument("--capacity-report", type=Path, required=True)
    parser.add_argument("--snapshot", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    sys.path.insert(0, str(args.exporter.resolve() / "scripts"))
    from catalog_recording_tag_taxonomy_capacity import taxonomy
    rows = read_categories(args.root)
    report = json.loads(args.capacity_report.read_text(encoding="utf-8"))
    official = taxonomy(args.core, include_ids=True)
    labels = read_label_crosswalk(args.root)
    if not set(labels) <= {r['route'] for r in rows}:
        raise ValueError('crosswalk references unknown editorial route')
    plan = join_inventory(rows, official, report, args.snapshot, labels)
    with args.output.open("x", encoding="utf-8") as file:
        json.dump(plan, file, indent=2, ensure_ascii=False, allow_nan=False)
        file.write("\n")
    print(json.dumps({k: v for k, v in plan.items() if k != "categories"}, ensure_ascii=False))

if __name__ == "__main__":
    main()
