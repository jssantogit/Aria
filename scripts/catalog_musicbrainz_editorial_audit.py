#!/usr/bin/env python3
"""Prepare the editorial coverage audit from an already verified official snapshot.

No shards, signatures or releases are produced. Use the download/GPG/SHA
verification stage of musicbrainz-index-production.yml before calling this.
"""
import argparse
import json
import subprocess
import sys
import tempfile
from datetime import datetime, timezone
from pathlib import Path

from catalog_musicbrainz_editorial_inventory import (
    join_inventory, read_categories, read_label_crosswalk,
)

EXPORTER = "9948341cc7d8a023e3c58cfc3b69f6a3515cb509"

def pinned_exporter(path):
    def git(*args):
        return subprocess.check_output(["git", "-C", str(path), *args], text=True).strip()
    if git("rev-parse", "HEAD") != EXPORTER or git("status", "--porcelain", "--untracked-files=all"):
        raise ValueError("require exact clean validated exporter checkout")

def write_new(path, result):
    with path.open("x", encoding="utf-8") as out:
        json.dump(result, out, ensure_ascii=False, indent=2, allow_nan=False)
        out.write("\n")

def audit(root, exporter, core, derived, snapshot, scratch_parent, output):
    stamp = datetime.strptime(snapshot, "%Y%m%d-%H%M%S").replace(tzinfo=timezone.utc)
    if stamp.strftime("%Y%m%d-%H%M%S") != snapshot:
        raise ValueError("noncanonical snapshot")
    if core.resolve() == derived.resolve() or not core.is_file() or not derived.is_file():
        raise ValueError("require matching core and derived archives")
    if output.exists():
        raise ValueError("output must be new")
    pinned_exporter(exporter)
    rows = read_categories(root)
    labels = read_label_crosswalk(root)
    if not set(labels) <= {r["route"] for r in rows}:
        raise ValueError("crosswalk references unknown editorial route")
    sys.path.insert(0, str(exporter.resolve() / "scripts"))
    from catalog_recording_tag_global_eligibility import audit as fixed_audit
    from catalog_recording_tag_taxonomy_capacity import audit as global_audit, taxonomy
    query = (exporter / "scripts/catalog_recording_tag_eligibility.sql").read_text(encoding="utf-8")
    # Keep a failed/interrupted run from looking like a complete report.
    # Stage on the destination filesystem and publish the directory only
    # after every aggregate and the exact identity join have succeeded.
    with tempfile.TemporaryDirectory(prefix=".mb-editorial-report-", dir=output.parent) as stage:
        staging = Path(stage) / "complete"
        staging.mkdir()
        with tempfile.TemporaryDirectory(prefix="mb-editorial-", dir=scratch_parent) as scratch:
            scratch = Path(scratch)
            control_db = scratch / "control.sqlite"
            reference = fixed_audit(derived, core, control_db, query)
            reference["snapshot"] = snapshot
            control_db.unlink()
            write_new(staging / "control.json", reference)
            capacity = global_audit(core, derived, scratch / "taxonomy.sqlite", query, snapshot, reference)
            write_new(staging / "capacity.json", capacity)
            plan = join_inventory(rows, taxonomy(core, include_ids=True), capacity, snapshot, labels)
            write_new(staging / "editorial-inventory.json", plan)
        if output.exists():
            raise ValueError("output appeared during audit")
        staging.rename(output)
    print("ARIA_EDITORIAL_AUDIT " + json.dumps({
        "snapshot": snapshot, "categories": len(rows), "matched": plan["matched"],
        "unmatched": plan["unmatched"], "shards_approved": 0,
    }, sort_keys=True), flush=True)

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path("."))
    for arg in ("exporter", "core", "derived", "scratch-parent", "output"):
        parser.add_argument("--" + arg, type=Path, required=True)
    parser.add_argument("--snapshot", required=True)
    args = parser.parse_args()
    audit(args.root, args.exporter, args.core, args.derived, args.snapshot,
          args.scratch_parent, args.output)
