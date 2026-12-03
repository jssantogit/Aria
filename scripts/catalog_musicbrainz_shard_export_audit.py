#!/usr/bin/env python3
"""Ephemeral fixed-corpus real export audit. Never writes shard payloads or UUIDs."""
import argparse
import json
import sqlite3
from datetime import datetime, timezone
from pathlib import Path
from uuid import UUID
from catalog_recording_tag_global_eligibility import TAGS, audit
from catalog_recording_tag_taxonomy_capacity import taxonomy
from catalog_musicbrainz_shard_projection import from_projection

SCOPE = "complete_fixed_corpus_recording_tag_join_to_core_snapshot"
TARGET = 12
CAP = 1024

def prove(core, derived, database, query, snapshot, reference, *, on_encoded=None):
    if reference.get("snapshot") != snapshot or reference.get("scope") != SCOPE:
        raise ValueError("reference snapshot/scope mismatch")
    if database.exists():
        raise ValueError("scratch database must be new")
    stamp = datetime.strptime(snapshot, "%Y%m%d-%H%M%S").replace(tzinfo=timezone.utc)
    if stamp.strftime("%Y%m%d-%H%M%S") != snapshot:
        raise ValueError("noncanonical snapshot timestamp")
    names = taxonomy(core, include_ids=True)
    if not set(TAGS).issubset(names):
        raise ValueError("fixed corpus missing from official taxonomy")
    projected = audit(derived, core, database, query, include_recording_identity=True)
    if projected["histogram"] != reference.get("histogram"):
        raise ValueError("independent fixed-corpus histogram mismatch")
    if projected["scenarios"] != reference.get("scenarios"):
        raise ValueError("independent fixed-corpus scenario mismatch")
    scenarios = []
    with sqlite3.connect(database.resolve().as_uri() + "?mode=ro", uri=True) as db:
        for tag in TAGS:
            tiers = {}
            for row in reference["histogram"]:
                if (row["tag_name"] == tag and row["eligibility"] == "eligible_official_nonvideo"
                        and row["net_votes"] is not None and row["net_votes"] > 0):
                    votes, count = row["net_votes"], row["recording_tag_rows"]
                    if votes in tiers or type(votes) is not int or type(count) is not int or count <= 0:
                        raise ValueError("invalid reference tier")
                    tiers[votes] = count
            result = from_projection(db, query, UUID(names[tag][1]), tag,
                                     int(stamp.timestamp()), TARGET, tiers, CAP)
            # An optional research-only consumer receives the exact in-memory
            # bytes; the default audit never materializes payloads.
            if on_encoded is not None:
                on_encoded(UUID(names[tag][1]), tag, result)
            scenarios.append({"tag": tag, "status": result.status, "eligible": result.eligible,
                "cutoff": result.cutoff, "above": result.above, "tied": result.tied,
                "complete_rows": result.complete_rows,
                "encoded_bytes": len(result.payload) if result.payload is not None else 0})
    return {"scope": "ephemeral_fixed_corpus_compact_export_aggregate",
            "snapshot": snapshot, "target": TARGET, "cap": CAP,
            "attribution": "MusicBrainz contributors",
            "source_url": "https://musicbrainz.org/doc/MusicBrainz_Database/Download",
            "source_license": "Core CC0; supplementary CC BY-NC-SA 3.0",
            "report_license": "CC BY-NC-SA 3.0",
            "report_license_url": "https://creativecommons.org/licenses/by-nc-sa/3.0/",
            "modifications": "Exact genre/recording identity projection, eligibility and compact encoding; aggregate counts only.",
            "independent_histogram_verified": True,
            "real_payloads_retained": False if on_encoded is None else None,
            "ephemeral_payload_consumer": on_encoded is not None,
            "not_measured": ["android_decode", "live_lookup_of_dump_candidates", "semantic_precision", "playback"],
            "scenarios": scenarios}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("core", type=Path)
    parser.add_argument("derived", type=Path)
    parser.add_argument("--database", type=Path, required=True)
    parser.add_argument("--query", type=Path, required=True)
    parser.add_argument("--reference", type=Path, required=True)
    parser.add_argument("--snapshot", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if args.output.exists():
        raise ValueError("report must be new")
    report = prove(args.core, args.derived, args.database, args.query.read_text(encoding="utf-8"),
                   args.snapshot, json.loads(args.reference.read_text(encoding="utf-8")))
    with args.output.open("x", encoding="utf-8") as out:
        json.dump(report, out, indent=2, allow_nan=False)
        out.write("\n")
    for row in report["scenarios"]:
        print("MB_SHARD_EXPORT_AGGREGATE", json.dumps(row, sort_keys=True), flush=True)

if __name__ == "__main__":
    main()
