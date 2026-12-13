#!/usr/bin/env python3
"""Project only the columns needed for aggregate eligibility; no raw data is exported."""
import argparse
import json
import os
import subprocess
import tempfile
import time
from contextlib import contextmanager
import sqlite3
import tarfile
from collections import defaultdict
from pathlib import Path, PurePosixPath
from uuid import UUID

TAGS = ("indie pop", "alternative rock", "trap", "house", "neo soul", "jazz fusion",
        "death metal", "black metal", "baroque", "indie folk", "dark ambient", "post-punk")
WIDTHS = {"tag": 3, "recording_tag": 4, "recording": 9, "artist": 19, "artist_credit": 7, "artist_credit_name": 5,
          "track": 12, "medium": 9, "release": 14, "release_status": 6,
          "release_group": 8, "release_group_primary_type": 6, "isrc": 5}
CORE = set(WIDTHS) - {"tag", "recording_tag"}
NULL = b"\\N"
SCHEMA = '''
CREATE TABLE tag(id INTEGER PRIMARY KEY, name TEXT UNIQUE);
CREATE TABLE recording_tag(recording INTEGER,tag INTEGER,count INTEGER,PRIMARY KEY(recording,tag)) WITHOUT ROWID;
CREATE TABLE recording(id INTEGER PRIMARY KEY,artist_credit INTEGER,video INTEGER);
CREATE TABLE artist(id INTEGER PRIMARY KEY,gid TEXT NOT NULL);
CREATE TABLE artist_credit(id INTEGER PRIMARY KEY,artist_count INTEGER NOT NULL);
CREATE TABLE artist_credit_name(artist_credit INTEGER,position INTEGER,artist INTEGER,PRIMARY KEY(artist_credit,position)) WITHOUT ROWID;
CREATE TABLE track(recording INTEGER,medium INTEGER,position INTEGER,is_data_track INTEGER,PRIMARY KEY(recording,medium,position,is_data_track)) WITHOUT ROWID;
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
    "artist": "INSERT OR IGNORE INTO artist VALUES (?,?)",
    "artist_credit": "INSERT INTO artist_credit VALUES (?,?)",
    "artist_credit_name": "INSERT OR IGNORE INTO artist_credit_name VALUES (?,?,?)",
    "track": "INSERT OR IGNORE INTO track VALUES (?,?,?,?)",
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

@contextmanager
def open_archive(path):
    """Optional bounded native bzip2 decompressor; Python remains default."""
    decoder=os.environ.get("ARIA_MB_BZIP2_DECODER","python")
    if decoder not in ("python","bzip2","lbzip2"):
        raise ValueError("unsupported bzip2 decoder")
    started=time.perf_counter()
    if decoder=="python":
        with tarfile.open(path,"r|bz2") as archive:
            yield archive
    else:
        workers=int(os.environ.get("ARIA_MB_BZIP2_THREADS","2"))
        if not 1<=workers<=4:
            raise ValueError("invalid decompression worker count")
        args=[decoder,"-d","-c"]
        if decoder=="lbzip2":
            args+=["-n",str(workers)]
        with Path(path).open("rb") as compressed, tempfile.TemporaryFile() as errors:
            proc=subprocess.Popen(args,stdin=compressed,stdout=subprocess.PIPE,stderr=errors)
            try:
                with tarfile.open(fileobj=proc.stdout,mode="r|") as archive:
                    yield archive
                # tar end markers can precede compressed EOF. Drain so the
                # decoder validates every compressed block and exit status.
                while proc.stdout.read(1024*1024):
                    pass
                if proc.wait()!=0:
                    raise ValueError("native bzip2 decompression failed")
            except tarfile.TarError as exc:
                raise ValueError("invalid native tar stream") from exc
            finally:
                if proc.poll() is None:
                    proc.terminate()
                    try:
                        proc.wait(timeout=5)
                    except subprocess.TimeoutExpired:
                        proc.kill()
                        proc.wait()
                proc.stdout.close()
    print(f"MB_ARCHIVE_STREAM decoder={decoder} seconds={time.perf_counter()-started:.3f}",flush=True)

def tables(path, wanted):
    seen = set()
    with open_archive(path) as archive:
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

def projected(name, p, candidates, credit_candidates):
    if name == "artist":
        return ident(p[0]), str(UUID(p[1].decode("ascii")))
    if name == "artist_credit":
        credit = ident(p[0])
        if credit not in credit_candidates:
            return None
        count = int(p[2])
        if count < 0:
            raise ValueError("negative artist credit count")
        return credit, count
    if name == "artist_credit_name":
        credit = ident(p[0])
        if credit not in credit_candidates:
            return None
        position = int(p[1])
        if position < 0:
            raise ValueError("negative artist credit position")
        return credit, position, ident(p[2])
    if name == "track":
        if ident(p[2]) not in candidates:
            return None
        position = int(p[4])
        if position < 0:
            raise ValueError("negative track position")
        data = boolean(p[11])
        if data is None:
            raise ValueError("missing track data flag")
        return ident(p[2]), ident(p[3]), position, data
    if name == "isrc":
        return (ident(p[1]),) if ident(p[1]) in candidates else None
    if name == "medium":
        return ident(p[0]), ident(p[1])
    if name == "release":
        return ident(p[0]), optional_id(p[5]), ident(p[4])
    if name == "release_group":
        return ident(p[0]), optional_id(p[4])
    if name in ("release_status", "release_group_primary_type"):
        return ident(p[0]), p[1].decode("utf-8")
    raise ValueError("unexpected table")

def load_core(db, core, candidates, include_recording_identity=False):
    # Opt-in, ephemeral projection for the compact shard experiment only.
    # The existing aggregate audit continues to omit recording UUIDs.
    if include_recording_identity:
        db.execute("CREATE TABLE recording_identity(id INTEGER PRIMARY KEY,gid TEXT NOT NULL UNIQUE)")
    credit_candidates = set()
    scanned = kept = 0
    for name, stream in tables(core, {"recording"}):
        for p in fields(stream, name):
            scanned += 1
            recording = ident(p[0])
            if recording not in candidates:
                continue
            credit = ident(p[3])
            db.execute(INSERTS["recording"], (recording, credit, boolean(p[8])))
            if include_recording_identity:
                gid = p[1].decode("ascii")
                try:
                    parsed = UUID(gid)
                except ValueError:
                    raise ValueError("invalid recording identity in core projection") from None
                if parsed.int == 0 or str(parsed) != gid:
                    raise ValueError("noncanonical recording identity in core projection")
                db.execute("INSERT INTO recording_identity VALUES (?,?)", (recording, gid))
            credit_candidates.add(credit)
            kept += 1
        db.commit()
    print(f"MB_ELIGIBILITY_TABLE recording scanned={scanned} projected={kept}", flush=True)

    wanted = CORE - {"recording"}
    for name, stream in tables(core, wanted):
        batch = []
        scanned = kept = 0
        for p in fields(stream, name):
            scanned += 1
            row = projected(name, p, candidates, credit_candidates)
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

def audit(derived, core, database, query, include_recording_identity=False):
    with sqlite3.connect(database) as db:
        db.execute("PRAGMA journal_mode=OFF")
        db.execute("PRAGMA synchronous=OFF")
        db.execute("PRAGMA temp_store=FILE")
        db.executescript(SCHEMA)
        candidates = load_derived(db, derived)
        load_core(db, core, candidates, include_recording_identity=include_recording_identity)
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
                    "live_api_identity_recall", "semantic_precision", "playback_availability", "popularity"],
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
