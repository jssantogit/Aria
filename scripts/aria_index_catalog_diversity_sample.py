#!/usr/bin/env python3
"""Independent artist/release-group-balanced tier A metadata pilot.

The sample is a breadth stress test, not a random population estimate.
It excludes all earlier phase-6 recordings; nothing is promoted.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import sqlite3
import tempfile
from pathlib import Path
from collections import defaultdict, Counter
from uuid import UUID

from aria_index_catalog_expansion_pilot import collect_tags
from aria_index_catalog_corroboration import BITS, SCHEMA, masks
from catalog_recording_tag_global_eligibility import tables, fields, ident, optional_id, boolean

SNAPSHOT = "20261216-002810"
ROUTES = ("djent", "thrash metal", "progressive metal", "folk")
SEED = "aria-depth-p7-distinct-artist-group-v1"
LIMIT = 12


def rank(route, gid):
    return hashlib.sha256(f"{SEED}|{route}|{gid}".encode()).digest()


def choose(route, options, limit=LIMIT):
    """Options: (recording MBID, lead artist identity, eligible group identities)."""
    selected = []
    leads, groups, recordings = set(), set(), set()
    for mbid, lead, memberships in sorted(options, key=lambda row: rank(route, row[0])):
        if lead in leads or mbid in recordings:
            continue
        available = memberships - groups
        if not available:
            continue
        group = min(available)
        selected.append(mbid)
        leads.add(lead)
        groups.add(group)
        recordings.add(mbid)
        if len(selected) == limit:
            break
    return selected, len(leads), len(groups)


def relation_join(db, core, recordings, official, group_types, negative):
    sql = {
        "release_group": "INSERT INTO rg VALUES (?,?,?)",
        "release": "INSERT INTO edition VALUES (?,?)",
        "medium": "INSERT INTO medium VALUES (?,?)",
        "track": "INSERT OR IGNORE INTO audio_link VALUES (?,?)",
    }
    for name, stream in tables(core, set(sql)):
        batch = []
        for p in fields(stream, name):
            if name == "release_group":
                if optional_id(p[4]) not in group_types:
                    continue
                gid = ident(p[0])
                item = (gid, 0, negative.get(gid, 0))
            elif name == "release":
                if optional_id(p[5]) not in official:
                    continue
                item = (ident(p[0]), ident(p[4]))
            elif name == "medium":
                item = (ident(p[0]), ident(p[1]))
            else:
                rid = ident(p[2])
                if rid not in recordings or boolean(p[11]) != 0 or int(p[4]) <= 0:
                    continue
                item = (rid, ident(p[3]))
            batch.append(item)
            if len(batch) == 20000:
                db.executemany(sql[name], batch)
                batch.clear()
        db.executemany(sql[name], batch)
        db.commit()
        print("phase7 projected", name, flush=True)
    return db.execute("""
        SELECT DISTINCT a.recording, g.id, g.negative
        FROM audio_link a JOIN medium m ON m.id = a.medium
        JOIN edition e ON e.id = m.edition JOIN rg g ON g.id = e.rg
        ORDER BY a.recording, g.id
    """)


def eligible_options(recordings, lead_by_credit, joined):
    current = None
    groups = set()
    negative = 0
    options = defaultdict(list)
    def emit(rid, group_ids, conflict):
        if rid is None:
            return
        gid, credit, positive = recordings[rid]
        lead = lead_by_credit.get(credit)
        if lead is None:
            return
        for route in ROUTES:
            bit = BITS[route]
            if positive & bit and not conflict & bit:
                options[route].append((gid, lead, group_ids.copy()))
    for rid, gid, neg in joined:
        if rid != current:
            emit(current, groups, negative)
            current, groups, negative = rid, set(), 0
        groups.add(gid)
        negative |= neg
    emit(current, groups, negative)
    return options


def audit(core, derived, prior, root, database):
    if prior.get("snapshot") != SNAPSHOT or len(prior["sample"]) != 203:
        raise ValueError("invalid earlier sample")
    excluded = {x["mbid"] for x in prior["sample"]}
    votes = collect_tags(derived, root)
    positive, negative = masks(votes["recording_tag"])
    _, group_negative = masks(votes["release_group_tag"])
    mask = sum(BITS[r] for r in ROUTES)
    recordings, credits = {}, set()
    for name, stream in tables(core, {"recording"}):
        for p in fields(stream, name):
            rid = ident(p[0])
            direct = positive.get(rid, 0) & mask & ~negative.get(rid, 0)
            if not direct or boolean(p[8]) != 0:
                continue
            gid = p[1].decode("ascii")
            if str(UUID(gid)) != gid or UUID(gid).int == 0:
                raise ValueError("invalid recording MBID")
            if gid in excluded:
                continue
            credit = ident(p[3])
            recordings[rid] = (gid, credit, direct)
            credits.add(credit)
    lead, official, group_types = {}, set(), set()
    for name, stream in tables(core, {"artist_credit_name", "release_status", "release_group_primary_type"}):
        for p in fields(stream, name):
            if name == "artist_credit_name":
                cid = ident(p[0])
                if cid in credits and int(p[1]) == 0:
                    if cid in lead:
                        raise ValueError("duplicate lead credit position")
                    lead[cid] = ident(p[2])
            elif name == "release_status" and p[1] == b"Official":
                official.add(ident(p[0]))
            elif name == "release_group_primary_type" and p[1] in (b"Album", b"EP", b"Single"):
                group_types.add(ident(p[0]))
    if len(official) != 1 or len(group_types) != 3:
        raise ValueError("release type controls")
    with sqlite3.connect(database) as db:
        db.execute("PRAGMA journal_mode=OFF")
        db.execute("PRAGMA synchronous=OFF")
        db.execute("PRAGMA temp_store=FILE")
        db.executescript(SCHEMA)
        options = eligible_options(recordings, lead,
            relation_join(db, core, recordings, official, group_types, group_negative))
    sample, summary = [], []
    for route in ROUTES:
        chosen, artists, groups = choose(route, options[route])
        for gid in chosen:
            sample.append({"route": route, "tier": "A", "mbid": gid,
                "sample_id": hashlib.sha256(f"{SEED}|review|{route}|{gid}".encode()).hexdigest()[:16]})
        info = {"route": route, "eligible": len(options[route]), "sample": len(chosen),
                "distinct_lead_artists": artists, "distinct_release_groups": groups}
        summary.append(info)
        print(f"Phase7 {route}: {len(chosen)}/{LIMIT} recordings; {artists} lead artists; "
              f"{groups} groups; {len(options[route])} eligible", flush=True)
    if not sample or len({row["sample_id"] for row in sample}) != len(sample):
        raise ValueError("invalid sample")
    return {"snapshot": SNAPSHOT, "seed": SEED, "sample": sorted(sample, key=lambda row: row["sample_id"]),
            "summary": summary, "limitation": "Artist/group-diverse stress test, not a population estimate or promotion."}


def main():
    p = argparse.ArgumentParser()
    for key in ("core", "derived", "prior", "output"):
        p.add_argument("--" + key, type=Path, required=True)
    p.add_argument("--root", type=Path, default=Path("."))
    a = p.parse_args()
    prior = json.loads(a.prior.read_text(encoding="utf-8"))
    with tempfile.TemporaryDirectory(dir=".") as scratch:
        result = audit(a.core, a.derived, prior, a.root, Path(scratch) / "study.sqlite")
    a.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
