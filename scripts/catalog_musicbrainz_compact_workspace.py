#!/usr/bin/env python3
"""Compact the private, validated projection to a reusable export-only store.

The result still contains real MusicBrainz associations and identities.
It must remain on trusted private scratch storage, not a public CI artifact.
"""
import sqlite3
import time
from contextlib import closing

SCHEMA="""
CREATE TABLE tag(id INTEGER PRIMARY KEY,name TEXT UNIQUE);
CREATE TABLE recording_identity(id INTEGER PRIMARY KEY,gid TEXT NOT NULL UNIQUE);
CREATE TABLE artist(id INTEGER PRIMARY KEY,gid TEXT NOT NULL);
CREATE TABLE artist_credit(id INTEGER PRIMARY KEY,artist_count INTEGER NOT NULL);
CREATE TABLE artist_credit_name(artist_credit INTEGER,position INTEGER,artist INTEGER,PRIMARY KEY(artist_credit,position)) WITHOUT ROWID;
CREATE TABLE fast_association(tag INTEGER NOT NULL,votes INTEGER NOT NULL,recording INTEGER NOT NULL,artist_credit INTEGER NOT NULL,PRIMARY KEY(tag,votes,recording)) WITHOUT ROWID;
CREATE TABLE recording_release_group(recording INTEGER NOT NULL,release_group INTEGER NOT NULL,primary_type TEXT NOT NULL CHECK(primary_type IN ('Album','EP','Single')),PRIMARY KEY(recording,release_group)) WITHOUT ROWID;
CREATE TABLE workspace_genre(tag TEXT PRIMARY KEY,gid TEXT NOT NULL UNIQUE) WITHOUT ROWID;
CREATE TABLE workspace_tier(tag TEXT,votes INTEGER,n INTEGER,PRIMARY KEY(tag,votes)) WITHOUT ROWID;
"""
def compact(source,destination):
    if destination.exists():
        raise ValueError("compact destination must be new")
    start=time.perf_counter()
    try:
        with closing(sqlite3.connect(destination)) as db:
            db.execute("PRAGMA journal_mode=OFF")
            db.execute("PRAGMA synchronous=OFF")
            db.execute("PRAGMA temp_store=FILE")
            db.executescript(SCHEMA)
            db.execute("ATTACH DATABASE ? AS src",(source.resolve().as_uri()+"?mode=ro&immutable=1",))
            db.execute("BEGIN")
            for table in ("workspace_genre","workspace_tier","tag","fast_association"):
                db.execute(f'INSERT INTO main."{table}" SELECT * FROM src."{table}"')
            db.execute("""INSERT INTO main.recording_identity
                SELECT i.id,i.gid FROM src.recording_identity i
                JOIN src.fast_eligible e ON e.recording=i.id""")
            db.execute("""INSERT INTO main.artist_credit
                SELECT ac.id,ac.artist_count FROM src.artist_credit ac
                JOIN (SELECT DISTINCT artist_credit FROM src.fast_eligible) e
                ON e.artist_credit=ac.id""")
            db.execute("""INSERT INTO main.artist_credit_name
                SELECT n.artist_credit,n.position,n.artist FROM src.artist_credit_name n
                JOIN main.artist_credit ac ON ac.id=n.artist_credit""")
            db.execute("""INSERT INTO main.artist
                SELECT a.id,a.gid FROM src.artist a
                JOIN (SELECT DISTINCT artist FROM main.artist_credit_name) n ON n.artist=a.id""")
            # Preserve only eligible recording/group pairs; discard raw edition
            # and track tables. Multiple pressings of a group count once.
            db.execute("""INSERT INTO main.recording_release_group
                SELECT e.recording,rg.id,rgpt.name
                FROM src.fast_eligible e
                JOIN src.track tr ON tr.recording=e.recording
                JOIN src.medium m ON m.id=tr.medium
                JOIN src."release" rel ON rel.id=m.release
                JOIN src.release_status rs ON rs.id=rel.status AND rs.name='Official'
                JOIN src.release_group rg ON rg.id=rel.release_group
                JOIN src.release_group_primary_type rgpt ON rgpt.id=rg.type
                WHERE tr.position>0 AND tr.is_data_track=0
                  AND rgpt.name IN ('Album','EP','Single')
                GROUP BY e.recording,rg.id,rgpt.name""")
            if db.execute("""SELECT 1 FROM src.fast_eligible e
                WHERE NOT EXISTS (SELECT 1 FROM main.recording_release_group g
                                  WHERE g.recording=e.recording) LIMIT 1""").fetchone():
                raise ValueError("incomplete compact release-group membership")
            for table in ("workspace_genre","workspace_tier","tag","fast_association"):
                for left,right in (("main","src"),("src","main")):
                    if db.execute(f'SELECT * FROM {left}."{table}" EXCEPT SELECT * FROM {right}."{table}" LIMIT 1').fetchone():
                        raise ValueError("compact table changed: "+table)
            if db.execute("""SELECT 1 FROM main.fast_association f
                LEFT JOIN main.tag t ON t.id=f.tag
                LEFT JOIN main.recording_identity i ON i.id=f.recording
                LEFT JOIN main.artist_credit ac ON ac.id=f.artist_credit
                WHERE t.id IS NULL OR i.id IS NULL OR ac.id IS NULL LIMIT 1""").fetchone():
                raise ValueError("incomplete compact association")
            if db.execute("""SELECT 1 FROM main.artist_credit ac
                LEFT JOIN main.artist_credit_name n ON n.artist_credit=ac.id
                LEFT JOIN main.artist a ON a.id=n.artist
                GROUP BY ac.id HAVING COUNT(a.id)!=ac.artist_count
                OR MIN(n.position)!=0 OR MAX(n.position)!=ac.artist_count-1 LIMIT 1""").fetchone():
                raise ValueError("incomplete compact artist credit")
            db.commit()
            db.execute("DETACH DATABASE src")
            if db.execute("PRAGMA quick_check").fetchall()!=[("ok",)]:
                raise ValueError("compact database integrity failure")
        print(f"MB_COMPACT_WORKSPACE original_bytes={source.stat().st_size} compact_bytes={destination.stat().st_size} seconds={time.perf_counter()-start:.3f}",flush=True)
    except BaseException:
        destination.unlink(missing_ok=True)
        raise
