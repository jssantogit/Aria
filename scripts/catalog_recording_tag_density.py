#!/usr/bin/env python3
"""Non-commercial research: aggregate the complete official recording_tag table.
No raw editor votes, recording identifiers, catalogue ingestion or runtime integration.
"""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path, PurePosixPath
import tarfile

TAGS = ("indie pop", "alternative rock", "trap", "house", "neo soul", "jazz fusion",
        "death metal", "black metal", "baroque", "indie folk", "dark ambient", "post-punk")
SCHEMA = {"tag": 3, "recording_tag": 4}

def rows(path, table):
    found = False
    with tarfile.open(path, "r|bz2") as archive:
        for member in archive:
            if PurePosixPath(member.name).parts not in ((table,), ("mbdump", table)):
                continue
            if found or not member.isfile():
                raise ValueError("duplicate or invalid table: " + table)
            found = True
            with archive.extractfile(member) as stream:
                for number, raw in enumerate(stream, 1):
                    fields = raw.decode("utf-8").rstrip("\n").split("\t")
                    if len(fields) != SCHEMA[table]:
                        raise ValueError(f"unexpected {table} schema, row {number}")
                    yield fields
        if not found:
            raise ValueError("missing table: " + table)

def positive_id(value):
    n = int(value)
    if n <= 0:
        raise ValueError("invalid ID")
    return n

def metrics(hist, target):
    positive = sum(n for v, n in hist.items() if v > 0)
    two = sum(n for v, n in hist.items() if v >= 2)
    above = 0
    cutoff = tied = None
    for v in sorted((v for v in hist if v > 0), reverse=True):
        if above + hist[v] >= target:
            cutoff, tied = v, hist[v]
            break
        above += hist[v]
    return {"tagged_recordings": sum(hist.values()), "positive_recordings": positive,
            "nonpositive_recordings": sum(n for v, n in hist.items() if v <= 0),
            "net_vote_histogram": dict(sorted(hist.items())),
            "two_or_more_net_votes": two,
            "three_or_more_net_votes": sum(n for v, n in hist.items() if v >= 3),
            "five_or_more_net_votes": sum(n for v, n in hist.items() if v >= 5),
            "two_or_more_fraction": round(two/positive, 6) if positive else None,
            "max_positive_net_votes": max((v for v in hist if v > 0), default=None),
            "top_k_cutoff_net_votes": cutoff,
            "strictly_above_cutoff": above if cutoff is not None else None,
            "tied_at_cutoff": tied,
            "cutoff_needs_tiebreaker": above+tied > target if cutoff is not None else None}

def audit(path, tags=TAGS, target=12):
    if target < 1 or not tags or len(set(tags)) != len(tags):
        raise ValueError("invalid corpus or target")
    tag_ids = {}
    names = set()
    for ident, name, _ in rows(path, "tag"):
        if name not in tags:
            continue
        ident = positive_id(ident)
        if name in names or ident in tag_ids:
            raise ValueError("ambiguous tag")
        names.add(name)
        tag_ids[ident] = name
    hist = {name: Counter() for name in tags}
    seen = set()
    scanned = 0
    for rec, tag, vote, _ in rows(path, "recording_tag"):
        scanned += 1
        tag = positive_id(tag)
        if tag not in tag_ids:
            continue
        key = positive_id(rec), tag
        if key in seen:
            raise ValueError("duplicate recording/tag")
        seen.add(key)
        hist[tag_ids[tag]][int(vote)] += 1
    with path.open("rb") as source:
        digest = hashlib.file_digest(source, "sha256").hexdigest()
    return {"scope": "complete_recording_tag_table_only",
            "source": "MusicBrainz mbdump-derived.tar.bz2",
            "source_license": "CC BY-NC-SA 3.0 (supplementary data)",
            "source_url": "https://musicbrainz.org/doc/MusicBrainz_Database/Download",
            "source_sha256": digest, "rows_scanned": scanned, "target": target,
            "not_measured": ["semantic_precision", "official_audio", "ISRC",
                             "artist_diversity", "individual_voters", "popularity"],
            "scenarios": [{"tag": name, "status": "observed" if name in names else "tag_absent",
                           **metrics(hist[name], target)} for name in tags]}

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("archive", type=Path)
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--snapshot", required=True)
    a = p.parse_args()
    report = audit(a.archive)
    report["snapshot"] = a.snapshot
    with a.output.open("x", encoding="utf-8") as out:
        json.dump(report, out, indent=2, allow_nan=False)
        out.write("\n")
    for row in report["scenarios"]:
        print("MB_DUMP_TAG " + json.dumps(row, sort_keys=True), flush=True)

if __name__ == "__main__":
    main()
