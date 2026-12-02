#!/usr/bin/env python3
"""Project only the columns needed for aggregate eligibility; no raw data is exported."""
import argparse
import json
import sqlite3
import tarfile
from collections import defaultdict
from pathlib import Path, PurePosixPath

TAGS = ("indie pop", "alternative rock", "trap", "house", "neo soul", "jazz fusion",
        "death metal", "black metal", "baroque", "indie folk", "dark ambient", "post-punk")
WIDTHS = {"tag": 3, "recording_tag": 4, "recording": 9, "artist_credit_name": 5,
          "track": 12, "medium": 9, "release": 14, "release_status": 6,
          "release_group": 8, "release_group_primary_type": 6, "isrc": 5}
CORE = set(WIDTHS) - {"tag", "recording_tag"}
NULL = b"\\N"
SCHEMA = '''
CREATE TABLE tag(id INTEGER PRIMARY KEY, name TEXT UNIQUE);
CREATE TABLE recording_tag(recording INTEGER,tag INTEGER,count INTEGER,PRIMARY KEY(recording,tag)) WITHOUT ROWID;
CREATE TABLE recording(id INTEGER PRIMARY KEY,artist_credit INTEGER,video INTEGER);
CREATE TABLE artist_credit_name(artist_credit INTEGER PRIMARY KEY);
CREATE TABLE track(recording INTEGER,medium INTEGER,is_data_track INTEGER,PRIMARY KEY(recording,medium,is_data_track)) WITHOUT ROWID;
CREATE TABLE medium(id INTEGER PRIMARY KEY,release INTEGER);
CREATE TABLE "release"(id INTEGER PRIMARY KEY,status INTEGER,release_group INTEGER);
CREATE TABLE release_status(id INTEGER PRIMARY KEY,name TEXT);
CREATE TABLE release_group(id INTEGER PRIMARY KEY,type INTEGER);
CREATE TABLE release_group_primary_type(id INTEGER PRIMARY KEY,name TEXT);
CREATE TABLE isrc(recording INTEGER PRIMARY KEY);
'''
INSERTS = {
    "tag": "INSERT INTO tag VALUES (?,?)",
    "recording_tag": "INSERT INTO recording_tag VALUES (?,?,?)",
    "recording": "INSERT INTO recording VALUES (?,?,?)",
    "artist_credit_name": "INSERT OR IGNORE INTO artist_credit_name VALUES (?)",
    "track": "INSERT OR IGNORE INTO track VALUES (?,?,?)",
    "medium": "INSERT INTO medium VALUES (?,?)",
    "release": 'INSERT INTO "release" VALUES (?,?,?)',
    "release_status": "INSERT INTO release_status VALUES (?,?)",
    "release_group": "INSERT INTO release_group VALUES (?,?)",
    "release_group_primary_type": "INSERT INTO release_group_primary_type VALUES (?,?)",
    "isrc": "INSERT OR IGNORE INTO isrc VALUES (?)",
}

def ident(raw):
    value = int(raw)
    if value <= 0:
        raise ValueError("nonpositive identifier")
    return value

def optional_id(raw):
    return None if raw == NULL else ident(raw)

def boolean(raw):
    if raw == b"t":
        return 1
    if raw == b"f":
        return 0
    if raw == NULL:
        return None
    raise ValueError("unexpected Boolean")

def tables(path, wanted):
    seen = set()
    with tarfile.open(path, "r|bz2") as archive:
        for member in archive:
            parts = PurePosixPath(member.name).parts
            name = parts[-1] if parts else ""
            if name not in wanted or parts not in ((name,), ("mbdump", name)):
                continue
            if name in seen or not member.isfile():
                raise ValueError("duplicate or invalid archive table: " + name)
            seen.add(name)
            with archive.extractfile(member) as stream:
                yield name, stream
    if seen != set(wanted):
        raise ValueError("missing archive tables: " + ",".join(sorted(set(wanted)-seen)))

def fields(stream, name):
    for number, raw in enumerate(stream, 1):
        parts = raw.rstrip(b"\n").split(b"\t")
        if len(parts) != WIDTHS[name]:
            raise ValueError(f"schema mismatch in {name}, row {number}")
        yield parts

def projected(name, p, candidates):
    if name == "recording":
        return (ident(p[0]), ident(p[3]), boolean(p[8])) if ident(p[0]) in candidates else None
    if name == "track":
        if ident(p[2]) not in candidates:
            return None
        data = boolean(p[11])
        if data is None:
            raise ValueError("missing track data flag")
        return ident(p[2]), ident(p[3]), data
    if name == "isrc":
        return (ident(p[1]),) if ident(p[1]) in candidates else None
    if name == "artist_credit_name":
        return (ident(p[0]),)
    if name == "medium":
        return ident(p[0]), ident(p[1])
    if name == "release":
        return ident(p[0]), optional_id(p[5]), ident(p[4])
    if name == "release_group":
        return ident(p[0]), optional_id(p[4])
    if name in ("release_status", "release_group_primary_type"):
        return ident(p[0]), p[1].decode("utf-8")
    raise ValueError("unexpected table")

def load_core(db, core, candidates):
    for name, stream in tables(core, CORE):
        batch = []
        scanned = kept = 0
        for p in fields(stream, name):
            scanned += 1
            row = projected(name, p, candidates)
            if row is None:
                continue
            kept += 1
            batch.append(row)
            if len(batch) >= 20000:
                db.executemany(INSERTS[name], batch)
                batch.clear()
        db.executemany(INSERTS[name], batch)
        db.commit()
        print(f"MB_ELIGIBILITY_TABLE {name} scanned={scanned} projected={kept}", flush=True)

def load_derived(db, derived):
    wanted = {s.encode(): s for s in TAGS}
    tag_ids = set()
    with db:
        for name, stream in tables(derived, {"tag"}):
            for p in fields(stream, name):
                if p[1] in wanted:
                    tag_id = ident(p[0])
                    db.execute(INSERTS[name], (tag_id, wanted[p[1]]))
                    tag_ids.add(tag_id)
    candidates = set()
    batch = []
    with db:
        for name, stream in tables(derived, {"recording_tag"}):
            for p in fields(stream, name):
                tag_id = ident(p[1])
                if tag_id not in tag_ids:
                    continue
                recording = ident(p[0])
                candidates.add(recording)
                batch.append((recording, tag_id, int(p[2])))
                if len(batch) >= 20000:
                    db.executemany(INSERTS[name], batch)
                    batch.clear()
        db.executemany(INSERTS["recording_tag"], batch)
    return candidates

def summarize(rows):
    groups = defaultdict(list)
    for row in rows:
        groups[row["tag_name"]].append(row)
    if set(groups) != set(TAGS):
        raise ValueError("incomplete fixed corpus")
    result = []
    for tag in TAGS:
        buckets = groups[tag]
        positive = [b for b in buckets if b["net_votes"] is not None and b["net_votes"] > 0]
        eligible = [b for b in positive if b["eligibility"] == "eligible_official_nonvideo"]
        total = sum(b["recording_tag_rows"] for b in positive)
        valid = sum(b["recording_tag_rows"] for b in eligible)
        multi = sum(b["recording_tag_rows"] for b in eligible if b["net_votes"] >= 2)
        above = 0
        cutoff = tied = None
        for b in sorted(eligible, key=lambda x: x["net_votes"], reverse=True):
            if above + b["recording_tag_rows"] >= 12:
                cutoff, tied = b["net_votes"], b["recording_tag_rows"]
                break
            above += b["recording_tag_rows"]
        result.append({"tag": tag, "status": buckets[0]["status"], "positive": total,
                       "eligible_positive": valid, "eligible_two_or_more": multi,
                       "eligible_fraction": round(valid/total, 6) if total else None,
                       "cutoff_12": cutoff, "strictly_above_cutoff": above if cutoff is not None else None,
                       "tied_at_cutoff": tied,
                       "cutoff_needs_tiebreaker": above+tied > 12 if cutoff is not None else None})
    return result

def audit(derived, core, database, query):
    with sqlite3.connect(database) as db:
        db.execute("PRAGMA journal_mode=OFF")
        db.execute("PRAGMA synchronous=OFF")
        db.execute("PRAGMA temp_store=FILE")
        db.executescript(SCHEMA)
        candidates = load_derived(db, derived)
        load_core(db, core, candidates)
        db.row_factory = sqlite3.Row
        rows = [dict(r) for r in db.execute(query)]
        count = db.execute("SELECT count(*) FROM recording_tag").fetchone()[0]
        if sum(r["recording_tag_rows"] for r in rows) != count:
            raise ValueError("candidate accounting mismatch")
        return {"scope": "complete_fixed_corpus_recording_tag_join_to_core_snapshot",
                "source": "MusicBrainz signed core and supplementary database dumps",
                "source_license": "Core CC0; supplementary and derived report CC BY-NC-SA 3.0",
                "source_url": "https://musicbrainz.org/doc/MusicBrainz_Database/Download",
                "target": 12, "not_measured": ["semantic_precision", "runtime_search_recall",
                    "complete_artist_mbid_identity", "playback_availability", "popularity"],
                "scenarios": summarize(rows), "histogram": rows}

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("derived", type=Path)
    p.add_argument("core", type=Path)
    p.add_argument("--database", type=Path, required=True)
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--snapshot", required=True)
    p.add_argument("--sql", type=Path, required=True)
    a = p.parse_args()
    if a.database.exists() or a.output.exists():
        raise ValueError("scratch database and report must be new")
    report = audit(a.derived, a.core, a.database, a.sql.read_text(encoding="utf-8"))
    report["snapshot"] = a.snapshot
    with a.output.open("x", encoding="utf-8") as out:
        json.dump(report, out, indent=2, allow_nan=False)
        out.write("\n")
    for row in report["scenarios"]:
        print("MB_ELIGIBILITY " + json.dumps(row, sort_keys=True), flush=True)

if __name__ == "__main__":
    main()
