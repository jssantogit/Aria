#!/usr/bin/env python3
"""Ephemeral proof bundle. No publishing, production keys or durable cache."""
import argparse
import hashlib
import json
import sys
from datetime import datetime, timezone
from pathlib import Path
from catalog_musicbrainz_compact_manifest import Entry, encode
from catalog_musicbrainz_compact_shard import build, synthetic_fixture, synthetic_id

def write_bundle(directory, snapshot, results):
    """All input has already passed its independent eligibility controls."""
    if directory.exists():
        raise ValueError("bundle directory must be new")
    accepted = sorted(((genre, tag, target, result) for genre, tag, target, result in results
                       if result.payload is not None and result.complete_rows > 0),
                      key=lambda item: (item[0].bytes, item[2]))
    if not accepted:
        raise ValueError("no usable proof shards")
    entries = [Entry(genre, tag, target, len(result.payload),
                    hashlib.sha256(result.payload).digest())
               for genre, tag, target, result in accepted]
    manifest = encode(1, snapshot, entries)
    directory.mkdir(mode=0o700)
    (directory / "manifest.bin").write_bytes(manifest)
    lines = ["entries=" + str(len(entries)), "snapshot=" + str(snapshot)]
    for index, (genre, tag, result_target, result) in enumerate(accepted):
        (directory / f"shard-{index}.bin").write_bytes(result.payload)
        prefix = f"entry.{index}."
        for name, value in (("eligible", result.eligible), ("rows", result.complete_rows),
                            ("cutoff", result.cutoff or 0), ("above", result.above),
                            ("tied", result.tied), ("bytes", len(result.payload))):
            lines.append(prefix + name + "=" + str(value))
        lines.append(prefix + "target=" + str(result_target))
    (directory / "expected.properties").write_text("\n".join(lines)+"\n", encoding="ascii")
    return len(entries)

def synthetic(directory):
    genre, tag, snapshot, candidates, result = synthetic_fixture()
    sparse_genre, sparse_tag = synthetic_id(901), "synthetic sparse"
    sparse = build(sparse_genre, sparse_tag, snapshot, 12, candidates[:2])
    expanded = build(genre, tag, snapshot, 24, candidates)
    return write_bundle(directory, snapshot, [
        (sparse_genre, sparse_tag, 12, sparse),
        (genre, tag, 12, result),
        (genre, tag, 24, expanded),
    ])

def validate_real_results(results, expected_tags):
    tags = [tag for _, tag, _, _ in results]
    genres = [genre for genre, _, _, _ in results]
    if (len(results) != 12 or set(tags) != set(expected_tags) or len(set(tags)) != 12
            or len(set(genres)) != 12
            or any(result.status != "fits" for _,_,_,result in results)):
        raise ValueError("real fixed-corpus proof did not fill all 12 unique canonical tag tiers")
    return len(results)

def real(args):
    # The bulk export branch is checked out at a pinned commit by the caller.
    # No dynamic repository access or raw data publication occurs in this script.
    sys.path.insert(0, str(args.exporter.resolve() / "scripts"))
    from catalog_musicbrainz_shard_export_audit import prove
    from catalog_recording_tag_global_eligibility import TAGS
    results = []
    report = prove(args.core, args.derived, args.database,
                   args.query.read_text(encoding="utf-8"), args.snapshot,
                   json.loads(args.reference.read_text(encoding="utf-8")),
                   on_encoded=lambda genre, tag, result: results.append((genre, tag, 12, result)))
    # This fixed corpus is an explicit positive-control gate, not a claim about
    # all genres. If the expected coverage is not achieved, fail without output.
    validate_real_results(results, TAGS)
    timestamp = int(datetime.strptime(args.snapshot,"%Y%m%d-%H%M%S").replace(tzinfo=timezone.utc).timestamp())
    count = write_bundle(args.output,timestamp,results)
    if count != 12:
        raise ValueError("unexpected real bundle scope")
    # The scratch bundle and database must be deleted by the caller. Only
    # non-identifying counts may be reported by the dedicated CI.
    print("MB_ROUNDTRIP_PRODUCER entries=" + str(count)
          + " rows=" + str(sum(r["complete_rows"] for r in report["scenarios"])), flush=True)

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_subparsers(dest="mode",required=True)
    sample = modes.add_parser("synthetic")
    sample.add_argument("--output",required=True,type=Path)
    live = modes.add_parser("real")
    for flag in ("exporter","core","derived","database","query","reference","output"):
        live.add_argument("--"+flag,required=True,type=Path)
    live.add_argument("--snapshot",required=True)
    args = parser.parse_args()
    if args.mode == "synthetic":
        synthetic(args.output)
    else:
        real(args)

if __name__ == "__main__":
    main()
