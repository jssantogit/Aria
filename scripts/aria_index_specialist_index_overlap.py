#!/usr/bin/env python3
"""Read-only overlap against a verified published compact recording index.

A shard is a bounded recording sample, not the complete MusicBrainz or AMS
catalog. Presence is exact credit evidence; absence is only absence from
this generation. No genre inference, release promotion or media retrieval.
"""
import argparse
import hashlib
import json
import struct
import tempfile
import time
from collections import Counter, defaultdict
from pathlib import Path
from uuid import UUID

from catalog_musicbrainz_compact_shard import MAX_BYTES, MAX_ROWS, MAX_CREDIT_ARTISTS
from stage_musicbrainz_index_assets import decode_manifest, read_bounded, stage


def require(condition, message):
    if not condition:
        raise ValueError(message)


def shard_rows(data, entry, snapshot):
    require(len(data) == entry.size and len(data) <= MAX_BYTES and
            hashlib.sha256(data).digest() == entry.digest, "shard digest mismatch")
    offset = 0

    def take(fmt):
        nonlocal offset
        result = struct.unpack_from(fmt, data, offset)
        offset += struct.calcsize(fmt)
        return result

    def mbid():
        value = UUID(bytes=take(">16s")[0])
        require(value.int != 0, "nil identity")
        return value

    magic, version, stamp = take(">8sHq")
    genre = mbid()
    length, = take(">H")
    require(1 <= length <= 256, "invalid tag length")
    tag = take(f">{length}s")[0].decode("utf-8")
    target, eligible, cutoff, above, tied, count = take(">HiiHHH")
    require((magic, version, stamp, genre, tag, target) ==
            (b"ARIAMBTG", 1, snapshot, entry.genre, entry.tag, entry.target), "shard scope mismatch")
    require(count <= MAX_ROWS and eligible >= count, "invalid row counts")
    if count < target:
        require((eligible, cutoff, above, tied) == (count, 0, 0, 0), "invalid sparse counts")
    else:
        require(cutoff > 0 and above < target and tied > 0 and above + tied == count,
                "invalid cutoff")
    rows, seen, previous = [], set(), None
    for _ in range(count):
        recording = mbid()
        votes, credit_count = take(">iH")
        require(votes > 0 and 1 <= credit_count <= MAX_CREDIT_ARTISTS, "invalid votes or credit")
        credits = tuple(mbid() for _ in range(credit_count))
        order = (-votes, recording.bytes)
        require(recording not in seen and (previous is None or previous < order), "invalid row order")
        require(count < target or votes >= cutoff, "row below cutoff")
        rows.append((recording, credits, votes))
        seen.add(recording)
        previous = order
    require(offset == len(data), "trailing bytes")
    if count >= target:
        require(sum(v > cutoff for _, _, v in rows) == above and
                sum(v == cutoff for _, _, v in rows) == tied, "cutoff count mismatch")
    return rows


def seeds_from_discovery(seeds, report):
    selected = seeds["artist_seeds"]
    observed = report["artists"]
    by_id = {UUID(row["mbid"]): row for row in selected}
    results = {UUID(row["mbid"]): row for row in observed}
    require(0 < len(by_id) <= 6 and len(by_id) == len(selected) == len(observed) == len(results)
            and set(by_id) == set(results), "discography evidence join mismatch")
    for identity, seed in by_id.items():
        outcome = results[identity]
        require(identity.int and seed.get("artwork_declared") is True and
                outcome["sources"] == seed["sources"] and outcome["status"] == "complete",
                "unverified specialist evidence")
    return by_id


def analyze(bundle, seeds, now):
    manifest = read_bounded(bundle / "manifest.bin", 4_000_000)
    entries = decode_manifest(manifest, now, allow_aged=True)
    _, _, generation, snapshot, _ = struct.unpack_from(">8sHqqH", manifest)
    all_recordings, all_artists = set(), set()
    tags = set()
    by_artist = defaultdict(lambda: {"recordings": set(), "lead": set(), "tags": defaultdict(set)})
    indexed_credits = {}
    membership_by_tag = defaultdict(set)
    for i, entry in enumerate(entries):
        tags.add(entry.tag)
        rows = shard_rows(read_bounded(bundle / f"shard-{i}.bin", entry.size), entry, snapshot)
        for rec, credits, _ in rows:
            # A single frozen MB recording must carry the same ordered credit across shards.
            require(indexed_credits.setdefault(rec, credits) == credits, "inconsistent recording credit")
            all_recordings.add(rec)
            all_artists.update(credits)
            membership_by_tag[entry.tag].add(rec)
            for artist in set(credits) & seeds.keys():
                x = by_artist[artist]
                x["recordings"].add(rec)
                x["tags"][entry.tag].add(rec)
                if artist == credits[0]:
                    x["lead"].add(rec)
    rows, grouped = [], defaultdict(Counter)
    for identity, seed in seeds.items():
        hits = by_artist[identity]
        status = ("present_lead_credit" if hits["lead"] else
                  "present_other_credit" if hits["recordings"] else "not_in_published_shards")
        rows.append({"mbid": str(identity), "sources": seed["sources"], "status": status,
                     "recordings": len(hits["recordings"]), "lead_recordings": len(hits["lead"]),
                     "exact_tags": {tag: len(ids) for tag, ids in sorted(hits["tags"].items())}})
        for source in set(seed["sources"]):
            grouped[source][status] += 1
    return {"scope": "authenticated_published_recording_shards_not_entire_app",
            "generation": generation, "snapshot": snapshot, "snapshot_age_days": round((now-snapshot)/86400,2),
            "manifest_sha256": hashlib.sha256(manifest).hexdigest(),
            "shards": len(entries), "exact_genres": len(tags), "distinct_recordings": len(all_recordings),
            "distinct_credited_artists": len(all_artists), "specialist_artists": len(seeds),
            "outcomes": dict(Counter(row["status"] for row in rows)),
            "by_source": {k: dict(v) for k, v in sorted(grouped.items())},
            "rows": rows}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for name in ("bundle", "trusted-key", "seeds", "report", "output"):
        p.add_argument("--" + name, required=True, type=Path)
    args = p.parse_args()
    seeds = seeds_from_discovery(json.loads(args.seeds.read_text()), json.loads(args.report.read_text()))
    now = int(time.time())
    with tempfile.TemporaryDirectory() as tmp:
        dst = Path(tmp)/"verified"
        stage(args.bundle, args.trusted_key, dst, now=now, allow_aged=True)
        report = analyze(dst/"musicbrainz-index", seeds, now)
    args.output.write_text(json.dumps(report, indent=2) + "\n")
    public = {k:v for k,v in report.items() if k != "rows"}
    print("SPECIALIST_INDEX_OVERLAP", json.dumps(public, sort_keys=True))
    # Aggregate tag evidence for each anonymous sample slot; no full index material.
    for n, row in enumerate(report["rows"],1):
        print("SPECIALIST_INDEX_ARTIST", n, json.dumps({k:v for k,v in row.items() if k != "mbid"}, sort_keys=True))


if __name__ == "__main__":
    main()
