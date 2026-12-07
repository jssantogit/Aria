#!/usr/bin/env python3
"""Build a fresh fixed-corpus candidate bundle against an independent full-snapshot reference."""
import argparse
import json
import sys
from datetime import datetime, timezone
from pathlib import Path
from catalog_musicbrainz_roundtrip_bundle import write_bundle, validate_real_results, validate_approved_aggregate

def refresh(exporter, core, derived, snapshot, scratch, output):
    sys.path.insert(0, str(exporter.resolve() / "scripts"))
    from catalog_recording_tag_global_eligibility import TAGS, audit
    from catalog_musicbrainz_shard_export_audit import prove
    stamp = datetime.strptime(snapshot, "%Y%m%d-%H%M%S").replace(tzinfo=timezone.utc)
    if stamp.strftime("%Y%m%d-%H%M%S") != snapshot:
        raise ValueError("noncanonical snapshot")
    generation = int(stamp.timestamp())
    age = int(datetime.now(timezone.utc).timestamp()) - generation
    if not 0 <= age <= 14 * 86400:
        raise ValueError("new publication requires a fresh snapshot")
    scratch.mkdir(mode=0o700)
    query = (exporter / "scripts/catalog_recording_tag_eligibility.sql").read_text(encoding="utf-8")
    reference_db = scratch / "reference.sqlite"
    reference = audit(derived, core, reference_db, query)
    reference["snapshot"] = snapshot
    reference_db.unlink()
    reference_path = scratch / "reference.json"
    reference_path.write_text(json.dumps(reference, indent=2, allow_nan=False), encoding="utf-8")
    results = []
    report = prove(core, derived, scratch / "projection.sqlite", query, snapshot, reference,
                   on_encoded=lambda genre, tag, result: results.append((genre, tag, 12, result)))
    validate_real_results(results, TAGS)
    aggregate = scratch / "export.json"
    aggregate.write_text(json.dumps(report, indent=2, allow_nan=False), encoding="utf-8")
    count = write_bundle(output, generation, results, generation=generation)
    if count != 12 or validate_approved_aggregate(output / "expected.properties", aggregate) != 12:
        raise ValueError("fresh bundle does not match the verified reference")
    print("MB_REFRESH_REFERENCE_MATCH entries=" + str(count) +
          " rows=" + str(sum(row["complete_rows"] for row in report["scenarios"])), flush=True)

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("exporter", "core", "derived", "scratch", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--snapshot", required=True)
    a = parser.parse_args()
    refresh(a.exporter, a.core, a.derived, a.snapshot, a.scratch, a.output)
