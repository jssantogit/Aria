#!/usr/bin/env python3
"""Phase 3: corroboration of recording candidates; never infer genre truth."""
import argparse
import json
import sqlite3
import tempfile
from collections import Counter, defaultdict
from pathlib import Path
from time import perf_counter

from aria_index_catalog_expansion_pilot import ROUTES, ARTIST_CAP, collect_tags, select_artists
from catalog_recording_tag_global_eligibility import tables, fields, ident, optional_id, boolean

BITS = {route: 1 << i for i, route in enumerate(ROUTES)}
PHASE2_BASELINE = dict(zip(ROUTES, (
    (12079, 11466), (16205, 27601), (137, 3131), (11, 2974),
    (49894, 85651), (145453, 85394), (74187, 27862),
    (69998, 155603), (89354, 75887), (25323, 48238), (22247, 46820),
)))
SCHEMA = """
CREATE TABLE rg(id INTEGER PRIMARY KEY, positive INTEGER NOT NULL, negative INTEGER NOT NULL);
CREATE TABLE edition(id INTEGER PRIMARY KEY, rg INTEGER NOT NULL);
CREATE TABLE medium(id INTEGER PRIMARY KEY, edition INTEGER NOT NULL);
CREATE TABLE audio_link(recording INTEGER NOT NULL, medium INTEGER NOT NULL,
 PRIMARY KEY(recording, medium)) WITHOUT ROWID;
"""
JOIN = """
SELECT a.recording, g.positive, g.negative
FROM audio_link AS a
JOIN medium AS m ON m.id = a.medium
JOIN edition AS e ON e.id = m.edition
JOIN rg AS g ON g.id = e.rg
ORDER BY a.recording
"""

def masks(votes):
    positive, negative = defaultdict(int), defaultdict(int)
    for route, entries in votes.items():
        for entity, value in entries.items():
            if value > 0:
                positive[entity] |= BITS[route]
            elif value < 0:
                negative[entity] |= BITS[route]
    return positive, negative

def recording_buckets(positive, negative, credit):
    return positive, credit & ~(positive | negative), credit & negative

def group_bucket(bit, positive, negative):
    if positive & bit and negative & bit:
        return "mixed_group_votes"
    if negative & bit:
        return "negative_group_vote"
    if positive & bit:
        return "positive_group_vote"
    return "no_group_vote"

def joined_evidence(rows):
    current = None
    pos = neg = 0
    for recording, p, n in rows:
        if recording != current:
            if current is not None:
                yield current, pos, neg
            current, pos, neg = recording, 0, 0
        pos |= p
        neg |= n
    if current is not None:
        yield current, pos, neg

def append_counts(summary, candidate, state, positive=0, negative=0):
    for mode, mask in zip(("direct", "credit_only", "credit_conflicting"), candidate):
        for route, bit in BITS.items():
            if mask & bit:
                key = group_bucket(bit, positive, negative) if state == "official_audio" else state
                summary[route][mode][key] += 1

def report_counts(candidates, evidence_rows):
    totals = defaultdict(lambda: defaultdict(Counter))
    for candidate in candidates.values():
        append_counts(totals, candidate, "pre_eligibility")
    for recording, pos, neg in joined_evidence(evidence_rows):
        append_counts(totals, candidates[recording], "official_audio", pos, neg)
    for route, modes in totals.items():
        for mode, counts in modes.items():
            eligible = sum(v for k, v in counts.items() if k != "pre_eligibility")
            if eligible > counts["pre_eligibility"]:
                raise ValueError("recording deduplication mismatch")
            counts["no_eligible_official_audio"] = counts["pre_eligibility"] - eligible
    return totals

def load_relations(db, core, candidates, official, allowed_types, group_pos, group_neg):
    inserts = {
        "release_group": "INSERT INTO rg VALUES (?,?,?)",
        "release": "INSERT INTO edition VALUES (?,?)",
        "medium": "INSERT INTO medium VALUES (?,?)",
        "track": "INSERT OR IGNORE INTO audio_link VALUES (?,?)",
    }
    for name, stream in tables(core, set(inserts)):
        batch = []
        kept = 0
        for p in fields(stream, name):
            if name == "release_group":
                if optional_id(p[4]) not in allowed_types:
                    continue
                group = ident(p[0])
                item = (group, group_pos.get(group, 0), group_neg.get(group, 0))
            elif name == "release":
                if optional_id(p[5]) not in official:
                    continue
                item = (ident(p[0]), ident(p[4]))
            elif name == "medium":
                item = (ident(p[0]), ident(p[1]))
            else:
                recording = ident(p[2])
                if recording not in candidates or boolean(p[11]) != 0:
                    continue
                item = (recording, ident(p[3]))
            batch.append(item)
            kept += 1
            if len(batch) == 20000:
                db.executemany(inserts[name], batch)
                batch.clear()
        db.executemany(inserts[name], batch)
        db.commit()
        print(f"PHASE3_TABLE {name} projected={kept}", flush=True)

def audit(core, derived, root, snapshot, database):
    start = perf_counter()
    votes = collect_tags(derived, root)
    artists = {route: select_artists(votes["artist_tag"][route], ARTIST_CAP) for route in ROUTES}
    artist_mask = defaultdict(int)
    for route, ids in artists.items():
        for artist in ids:
            artist_mask[artist] |= BITS[route]
    credit_mask = defaultdict(int)
    seen = set()
    official, allowed_types = set(), set()
    for name, stream in tables(core, {"artist", "artist_credit_name", "release_status", "release_group_primary_type"}):
        for p in fields(stream, name):
            if name == "artist":
                artist = ident(p[0])
                if artist in artist_mask:
                    seen.add(artist)
            elif name == "artist_credit_name":
                bit = artist_mask.get(ident(p[2]), 0)
                if bit:
                    credit_mask[ident(p[0])] |= bit
            elif name == "release_status" and p[1] == b"Official":
                official.add(ident(p[0]))
            elif name == "release_group_primary_type" and p[1] in (b"Album", b"EP", b"Single"):
                allowed_types.add(ident(p[0]))
    if seen != set(artist_mask) or len(official) != 1 or len(allowed_types) != 3:
        raise ValueError("snapshot identity or release type control failed")
    rec_pos, rec_neg = masks(votes["recording_tag"])
    group_pos, group_neg = masks(votes["release_group_tag"])
    candidates = {}
    for name, stream in tables(core, {"recording"}):
        for p in fields(stream, name):
            if boolean(p[8]) != 0:
                continue
            recording, credit = ident(p[0]), ident(p[3])
            candidate = recording_buckets(rec_pos.get(recording, 0),
                                          rec_neg.get(recording, 0), credit_mask.get(credit, 0))
            if any(candidate):
                candidates[recording] = candidate
    print(f"PHASE3_CANDIDATES unique_recordings={len(candidates)}", flush=True)
    with sqlite3.connect(database) as db:
        db.execute("PRAGMA journal_mode=OFF")
        db.execute("PRAGMA synchronous=OFF")
        db.execute("PRAGMA temp_store=FILE")
        db.executescript(SCHEMA)
        load_relations(db, core, candidates, official, allowed_types, group_pos, group_neg)
        totals = report_counts(candidates, db.execute(JOIN))
    rows = []
    for route in ROUTES:
        modes = {mode: dict(totals[route][mode]) for mode in ("direct", "credit_only", "credit_conflicting")}
        counts = (modes["direct"].get("pre_eligibility", 0), modes["credit_only"].get("pre_eligibility", 0))
        if snapshot == "20261216-002810" and counts != PHASE2_BASELINE[route]:
            raise ValueError(f"phase 2 denominator mismatch for {route}: {counts}")
        rows.append({"route": route, "selected_artists": len(artists[route]), "recordings": modes})
    return {"snapshot": snapshot, "artist_cap": ARTIST_CAP, "rows": rows,
            "elapsed_seconds": round(perf_counter()-start, 2),
            "attribution": "MusicBrainz contributors",
            "limitations": ["Group tags are corroboration, not independent semantic ground truth.",
                            "Official audio = nonvideo recording on non-data track of official Album/EP/Single edition.",
                            "Positive and negative votes on different eligible groups are kept as mixed.",
                            "No AMS availability, human precision or runtime lookup latency measured.",
                            "Counts are per genre; shared identities across genres must not be summed as unique."]}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("core", "derived", "output"):
        parser.add_argument("--"+name, required=True, type=Path)
    parser.add_argument("--root", type=Path, default=Path("."))
    parser.add_argument("--snapshot", required=True)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(dir=".") as scratch:
        result = audit(args.core, args.derived, args.root, args.snapshot, Path(scratch)/"study.sqlite")
    args.output.write_text(json.dumps(result, indent=2)+"\n", encoding="utf-8")
    print("| Genre | Direct eligible / total | Credit-only candidates | Official audio | Positive group only | Mixed/negative group | No group vote |")
    print("|---|---:|---:|---:|---:|---:|---:|")
    for row in result["rows"]:
        direct = row["recordings"]["direct"]
        c = row["recordings"]["credit_only"]
        total = c.get("pre_eligibility", 0)
        dt = direct.get("pre_eligibility", 0)
        print(f'| {row["route"]} | {dt-direct.get("no_eligible_official_audio",0)}/{dt} | {total} | '
              f'{total-c.get("no_eligible_official_audio",0)} | {c.get("positive_group_vote",0)} | '
              f'{c.get("mixed_group_votes",0)+c.get("negative_group_vote",0)} | {c.get("no_group_vote",0)} |')

if __name__ == "__main__":
    main()
