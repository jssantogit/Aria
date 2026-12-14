#!/usr/bin/env python3
"""Read-only planning inventory for the editorial Aria taxonomy.

Consumes a capacity audit and the official genre table from its matching core
snapshot via the existing pinned exporter. Never creates or signs shards.
"""
import argparse
import hashlib
import json
import re
import sqlite3
import sys
from contextlib import closing
from pathlib import Path
from uuid import UUID

SOURCES = {
    "primary": ("CanonicalPublicDiscovery.kt", "canonicalExploreGenres"),
    "style": ("CanonicalGenreTaxonomy.kt", "canonicalExploreSubgenres"),
}
UI = Path("app/src/main/java/com/music/aria/ui")
ROW = re.compile(r'^\s*CanonicalExploreGenre\("([^"]+)",\s*"([^"]+)"(?:,\s*"([^"]+)")?\),\s*$')
# Reviewed equivalent names, NOT broader/narrower genres.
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
MELODIC_TRANCE_ID = "13e409d0-fe4a-4dd4-a957-6e06462b085f"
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
            if route == "uplifting trance" and gid != MELODIC_TRANCE_ID:
                raise ValueError("unexpected Melodic Trance MBID")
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

def read_verified_workspace(workspace, snapshot):
    """Reuse the trusted local scratch workspace; not a signed release verifier."""
    receipt = json.loads((workspace / "receipt.json").read_text(encoding="utf-8"))
    if (receipt.get("version") != 1 or receipt.get("snapshot") != snapshot
            or receipt.get("scope") != "private_scratch_workspace_not_release"
            or receipt.get("layout") != "export_only_v1"):
        raise ValueError("workspace snapshot/scope/layout mismatch")
    for name, key in (("projection.sqlite", "database_sha256"),
                      ("capacity.json", "capacity_sha256"),
                      ("control.json", "control_sha256")):
        with (workspace / name).open("rb") as f:
            if hashlib.file_digest(f, "sha256").hexdigest() != receipt.get(key):
                raise ValueError("workspace integrity mismatch: " + name)
    report = json.loads((workspace / "capacity.json").read_text(encoding="utf-8"))
    control = json.loads((workspace / "control.json").read_text(encoding="utf-8"))
    if (control.get("snapshot") != snapshot
            or control.get("scope") != "complete_fixed_corpus_recording_tag_join_to_core_snapshot"):
        raise ValueError("workspace control snapshot/scope mismatch")
    if (report.get("snapshot") != snapshot or report.get("scope") != SCOPE
            or report.get("fixed_corpus_control_verified") is not True):
        raise ValueError("workspace capacity snapshot/scope mismatch")
    names = {r["tag"]: r["official_name"] for r in report["scenarios"]}
    if len(names) != len(report["scenarios"]):
        raise ValueError("duplicate capacity genre")
    with closing(sqlite3.connect((workspace / "projection.sqlite").resolve().as_uri()
                                 + "?mode=ro&immutable=1", uri=True)) as db:
        identities = dict(db.execute("SELECT tag,gid FROM workspace_genre"))
    if (set(identities) != set(names) or len(identities) != receipt.get("genres")
            or len(set(identities.values())) != len(identities)):
        raise ValueError("workspace taxonomy accounting mismatch")
    for tag, gid in identities.items():
        if not isinstance(names[tag], str) or names[tag].lower() != tag:
            raise ValueError("workspace official name mismatch")
        if str(UUID(gid)) != gid or UUID(gid).int == 0:
            raise ValueError("invalid workspace genre identity")
    return {tag: (names[tag], gid) for tag, gid in identities.items()}, report

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path("."))
    parser.add_argument("--exporter", type=Path,
                        help="existing pinned exporter checkout, after source verification")
    parser.add_argument("--core", type=Path)
    parser.add_argument("--capacity-report", type=Path)
    parser.add_argument("--workspace", type=Path,
                        help="trusted local fast workspace with checked receipt and matching snapshot")
    parser.add_argument("--snapshot", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    rows = read_categories(args.root)
    if args.workspace is not None:
        if any(v is not None for v in (args.exporter, args.core, args.capacity_report)):
            parser.error("--workspace cannot be combined with raw snapshot inputs")
        official, report = read_verified_workspace(args.workspace, args.snapshot)
    else:
        if any(v is None for v in (args.exporter, args.core, args.capacity_report)):
            parser.error("provide --workspace or all of --exporter, --core and --capacity-report")
        sys.path.insert(0, str(args.exporter.resolve() / "scripts"))
        from catalog_recording_tag_taxonomy_capacity import taxonomy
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
