#!/usr/bin/env python3
"""All direct recording and release-group credits for fixed artist seeds.
Include recordings on official editions of directly credited groups, separately
from direct credits. Never propagate genre or recursively expand guest artists."""
import argparse, json, sqlite3, shutil
from pathlib import Path
from aria_index_depth import batched, clean, optint, count
from aria_source_index import digest, require, guid, read
from catalog_recording_tag_global_eligibility import tables, fields, ident, boolean
from aria_index_catalog_matching import normalized_isrc

SCHEMA="""
CREATE TABLE disc_seed(id INTEGER PRIMARY KEY,mbid BLOB NOT NULL UNIQUE,seed_origin TEXT NOT NULL);
CREATE TABLE disc_artist(id INTEGER PRIMARY KEY,mbid BLOB NOT NULL UNIQUE,name TEXT NOT NULL);
CREATE TABLE disc_credit(id INTEGER PRIMARY KEY,name TEXT NOT NULL,expected_artists INTEGER NOT NULL);
CREATE TABLE disc_credit_artist(credit INTEGER NOT NULL,position INTEGER NOT NULL,artist INTEGER NOT NULL,printed_name TEXT NOT NULL,join_phrase TEXT NOT NULL,PRIMARY KEY(credit,position)) WITHOUT ROWID;
CREATE INDEX disc_credit_artist_seed ON disc_credit_artist(artist,credit);
CREATE TABLE disc_recording(id INTEGER PRIMARY KEY,mbid BLOB NOT NULL UNIQUE,title TEXT NOT NULL,credit_id INTEGER NOT NULL,duration_ms INTEGER,direct_credit INTEGER NOT NULL CHECK(direct_credit IN(0,1)));
CREATE TABLE disc_group(id INTEGER PRIMARY KEY,mbid BLOB NOT NULL UNIQUE,title TEXT NOT NULL,credit_id INTEGER NOT NULL,primary_type INTEGER,first_year INTEGER,first_month INTEGER,first_day INTEGER);
CREATE TABLE disc_group_type(id INTEGER PRIMARY KEY,name TEXT NOT NULL);
CREATE TABLE disc_group_recording(release_group INTEGER NOT NULL,recording INTEGER NOT NULL,PRIMARY KEY(release_group,recording)) WITHOUT ROWID;
CREATE INDEX disc_group_recording_inverse ON disc_group_recording(recording,release_group);
CREATE TABLE disc_isrc(recording INTEGER NOT NULL,isrc TEXT NOT NULL,PRIMARY KEY(recording,isrc)) WITHOUT ROWID;
CREATE VIEW disc_artist_recordings AS SELECT DISTINCT a.artist,r.id AS recording FROM disc_recording r JOIN disc_credit_artist a ON a.credit=r.credit_id JOIN disc_seed s ON s.id=a.artist WHERE r.direct_credit=1;
CREATE VIEW disc_artist_groups AS SELECT DISTINCT a.artist,g.id AS release_group FROM disc_group g JOIN disc_credit_artist a ON a.credit=g.credit_id JOIN disc_seed s ON s.id=a.artist;
CREATE TEMP TABLE raw_artist(id INTEGER PRIMARY KEY,mbid BLOB NOT NULL,name TEXT NOT NULL);
CREATE TEMP TABLE raw_credit(id INTEGER PRIMARY KEY,name TEXT NOT NULL,expected_artists INTEGER NOT NULL);
CREATE TEMP TABLE raw_credit_artist(credit INTEGER NOT NULL,position INTEGER NOT NULL,artist INTEGER NOT NULL,printed_name TEXT NOT NULL,join_phrase TEXT NOT NULL,PRIMARY KEY(credit,position)) WITHOUT ROWID;
CREATE TEMP TABLE seed_credit(id INTEGER PRIMARY KEY);
"""
def add_credits(db):
    db.execute("INSERT INTO seed_credit SELECT DISTINCT a.credit FROM raw_credit_artist a JOIN disc_seed s ON a.artist=s.id")
    return {x[0] for x in db.execute("SELECT id FROM seed_credit")}
def recording(p,direct):
    return ident(p[0]),guid(p[1].decode("ascii")),clean(p[2]),ident(p[3]),optint(p[4]),direct
def first_pass(db,core):
    seed_mbids={r[0] for r in db.execute("SELECT DISTINCT mbid FROM verified_provider WHERE kind='artist'")}
    base_ids={r[0]:r[1] for r in db.execute("SELECT id,mbid FROM full_artist")}
    seen=set(); credits=None; official=set()
    for name,stream in tables(core,{"artist","artist_credit","artist_credit_name","recording","release_group","release_group_primary_type","release_status"}):
        if name=="artist":
            batched(db,"INSERT INTO raw_artist VALUES(?,?,?)",((ident(p[0]),guid(p[1].decode("ascii")),clean(p[2])) for p in fields(stream,name)))
            db.execute("INSERT INTO disc_seed SELECT a.id,a.mbid,'expanded_catalog' FROM raw_artist a JOIN full_artist f ON f.id=a.id AND f.mbid=a.mbid")
            require(count(db,"SELECT COUNT(*) FROM disc_seed")==len(base_ids),"seed artist identity mismatch")
            # Verified specialists absent from the genre expansion are additional fixed seeds.
            batched(db,"INSERT OR IGNORE INTO disc_seed VALUES(?,?,?)",((i,m,"verified_specialist") for i,m in db.execute("SELECT id,mbid FROM raw_artist") if m in seed_mbids))
        elif name=="artist_credit":
            batched(db,"INSERT INTO raw_credit VALUES(?,?,?)",((ident(p[0]),clean(p[1]),int(p[2])) for p in fields(stream,name)))
        elif name=="artist_credit_name":
            batched(db,"INSERT INTO raw_credit_artist VALUES(?,?,?,?,?)",((ident(p[0]),int(p[1]),ident(p[2]),clean(p[3]),clean(p[4])) for p in fields(stream,name)))
        elif name in ("recording","release_group"):
            require({"artist","artist_credit_name"}<=seen,"snapshot table order changed; cannot silently skip credits")
            if credits is None:credits=add_credits(db)
            if name=="recording":
                batched(db,"INSERT INTO disc_recording VALUES(?,?,?,?,?,?)",(recording(p,1) for p in fields(stream,name) if ident(p[3]) in credits))
            else:
                batched(db,"INSERT INTO disc_group(id,mbid,title,credit_id,primary_type) VALUES(?,?,?,?,?)",((ident(p[0]),guid(p[1].decode("ascii")),clean(p[2]),ident(p[3]),optint(p[4])) for p in fields(stream,name) if ident(p[3]) in credits))
        elif name=="release_group_primary_type":
            batched(db,"INSERT INTO disc_group_type VALUES(?,?)",((ident(p[0]),clean(p[1])) for p in fields(stream,name)))
        elif name=="release_status":
            official={ident(p[0]) for p in fields(stream,name) if clean(p[1]).casefold()=="official"}
        seen.add(name);print("ARIA_DISCOGRAPHY_PASS1",name,flush=True)
    require(official and credits,"missing official status or seed credits")
    return official
def group_links(db,core,official):
    groups={r[0] for r in db.execute("SELECT id FROM disc_group")}
    mediums={}; releases={};seen=set()
    for name,stream in tables(core,{"medium","release","track"}):
        if name=="medium":
            mediums={ident(p[0]):ident(p[1]) for p in fields(stream,name)}
        elif name=="release":
            releases={ident(p[0]):ident(p[4]) for p in fields(stream,name) if optint(p[5]) in official and ident(p[4]) in groups}
        else:
            require({"medium","release"}<=seen,"snapshot track order changed")
            mediums={m:releases[r] for m,r in mediums.items() if r in releases}
            releases.clear()
            def links():
                for p in fields(stream,name):
                    g=mediums.get(ident(p[3]))
                    if g is not None and boolean(p[11])==0:yield(g,ident(p[2]))
            batched(db,"INSERT OR IGNORE INTO disc_group_recording VALUES(?,?)",links())
        seen.add(name);print("ARIA_DISCOGRAPHY_PASS2",name,flush=True)
def enrich_tracks(db,core,derived):
    direct={r[0] for r in db.execute("SELECT id FROM disc_recording")}
    extras={r[0] for r in db.execute("SELECT DISTINCT recording FROM disc_group_recording")} - direct
    all_tracks=direct|extras
    for name,stream in tables(core,{"recording","isrc"}):
        if name=="recording":
            batched(db,"INSERT INTO disc_recording VALUES(?,?,?,?,?,?)",(recording(p,0) for p in fields(stream,name) if ident(p[0]) in extras))
        else:
            def isrcs():
                for p in fields(stream,name):
                    i=ident(p[1])
                    if i in all_tracks and (code:=normalized_isrc(clean(p[2]))):yield i,code
            batched(db,"INSERT OR IGNORE INTO disc_isrc VALUES(?,?)",isrcs())
        print("ARIA_DISCOGRAPHY_PASS3",name,flush=True)
    require(count(db,"SELECT COUNT(*) FROM disc_recording")==len(all_tracks),"missing official group recording metadata")
    db.executescript("""
    INSERT INTO disc_credit SELECT c.* FROM raw_credit c JOIN (SELECT credit_id FROM disc_recording UNION SELECT credit_id FROM disc_group) used ON used.credit_id=c.id;
    INSERT INTO disc_credit_artist SELECT a.* FROM raw_credit_artist a JOIN disc_credit c ON c.id=a.credit;
    INSERT INTO disc_artist SELECT a.* FROM raw_artist a JOIN (SELECT DISTINCT artist AS id FROM disc_credit_artist UNION SELECT id FROM disc_seed) used ON used.id=a.id;
    CREATE INDEX disc_recording_credit ON disc_recording(credit_id);
    CREATE INDEX disc_group_credit ON disc_group(credit_id);
    """)
    require(not db.execute("SELECT 1 FROM disc_credit c LEFT JOIN disc_credit_artist a ON a.credit=c.id GROUP BY c.id HAVING COUNT(a.artist)!=c.expected_artists OR MIN(a.position)!=0 OR MAX(a.position)!=c.expected_artists-1 LIMIT 1").fetchone(),"incomplete discography credit")
    require(count(db,"SELECT COUNT(*) FROM disc_credit_artist a LEFT JOIN disc_artist u ON a.artist=u.id WHERE u.id IS NULL")==0,"unresolved credit artist")
    require(count(db,"SELECT COUNT(*) FROM disc_recording r LEFT JOIN disc_credit c ON r.credit_id=c.id WHERE c.id IS NULL")==0,"unresolved recording credit")
    require(count(db,"SELECT COUNT(*) FROM disc_group g LEFT JOIN disc_credit c ON g.credit_id=c.id WHERE c.id IS NULL")==0,"unresolved group credit")
    group_ids={r[0] for r in db.execute("SELECT id FROM disc_group")}
    from aria_index_depth import rows
    for _,stream in tables(derived,{"release_group_meta"}):
        batched(db,"UPDATE disc_group SET first_year=?,first_month=?,first_day=? WHERE id=?",((optint(p[2]),optint(p[3]),optint(p[4]),ident(p[0])) for p in rows(stream,"release_group_meta") if ident(p[0]) in group_ids))
def build(a):
    m=read(a.manifest)
    require(m["scope"]=="expanded_unified_offline_candidate_not_production" and m["snapshot"]=="20261216-002810" and digest(a.database)==m["database_sha256"],"expanded input")
    require(digest(a.core)==m["inputs"]["mbdump.tar.bz2"] and digest(a.derived)==m["inputs"]["mbdump-derived.tar.bz2"],"snapshot mismatch")
    require(not a.output.exists(),"output exists")
    shutil.copyfile(a.database,a.output)
    with sqlite3.connect(a.output) as db:
        db.execute("PRAGMA journal_mode=OFF");db.execute("PRAGMA synchronous=OFF");db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-65536")
        db.executescript(SCHEMA)
        official=first_pass(db,a.core)
        group_links(db,a.core,official)
        enrich_tracks(db,a.core,a.derived)
        queries={
          "fixed_seed_artists":"SELECT COUNT(*) FROM disc_seed",
          "specialist_extra_seeds":"SELECT COUNT(*) FROM disc_seed WHERE seed_origin='verified_specialist'",
          "seed_artists_with_recordings":"SELECT COUNT(DISTINCT artist) FROM disc_artist_recordings",
          "seed_artists_with_groups":"SELECT COUNT(DISTINCT artist) FROM disc_artist_groups",
          "direct_credit_recordings":"SELECT COUNT(*) FROM disc_recording WHERE direct_credit=1",
          "official_group_extra_recordings":"SELECT COUNT(*) FROM disc_recording WHERE direct_credit=0",
          "direct_credit_release_groups":"SELECT COUNT(*) FROM disc_group",
          "official_group_recording_pairs":"SELECT COUNT(*) FROM disc_group_recording",
          "directly_credited_recording_artist_pairs":"SELECT COUNT(*) FROM disc_artist_recordings",
          "distinct_recordings_combined":"SELECT COUNT(*) FROM (SELECT mbid FROM full_recording UNION SELECT mbid FROM disc_recording)",
          "distinct_release_groups_combined":"SELECT COUNT(*) FROM (SELECT mbid FROM full_group UNION SELECT mbid FROM disc_group)",
          "recordings_with_isrc":"SELECT COUNT(DISTINCT recording) FROM disc_isrc",
          "recording_genre_pairs_unchanged":"SELECT COUNT(*) FROM full_recording_genre"
        }
        stats={k:count(db,q) for k,q in queries.items()}
        require(stats["fixed_seed_artists"]>=m["counts"]["full_artists"] and stats["distinct_recordings_combined"]>m["counts"]["full_recordings"],"expansion incomplete")
        require(stats["recording_genre_pairs_unchanged"]==m["counts"]["recording_genre_pairs"],"genre evidence changed")
        require(count(db,"SELECT COUNT(*) FROM disc_group_recording l LEFT JOIN disc_recording r ON r.id=l.recording WHERE r.id IS NULL")==0,"missing group recording")
        manifest={"schema":1,"scope":"expanded_unified_discographies_offline_candidate_not_production","snapshot":m["snapshot"],"expanded_sha256":m["database_sha256"],"inputs":m["inputs"],"base_counts":m["counts"],"counts":stats,"attribution":m["attribution"],"limitations":["Complete direct credits within identical official MusicBrainz snapshot for fixed seeds; group tracks include non-data tracks on official editions; no recursive guest expansion","Release groups are not individual editions; exact credit, not inferred membership or genre","No provider availability, media, playback or production publication"]}
        db.execute("INSERT INTO meta VALUES(?,?)",("discography_manifest",json.dumps(manifest,sort_keys=True)))
        db.commit()
        require(db.execute("PRAGMA main.quick_check").fetchone()==("ok",),"database integrity")
    manifest["database_sha256"]=digest(a.output)
    a.summary.write_text(json.dumps(manifest,sort_keys=True)+"\n")
    print("ARIA_DISCOGRAPHY_EXPANDED",json.dumps(stats,sort_keys=True),flush=True)
def main():
    p=argparse.ArgumentParser()
    for k in ("database","manifest","core","derived","output","summary"):p.add_argument("--"+k,type=Path,required=True)
    build(p.parse_args())
if __name__=="__main__":main()
