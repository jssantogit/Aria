#!/usr/bin/env python3
"""Full official MusicBrainz releases and ordered non-data tracklists.
Canonical representative selection is a display hint, never a recording merge."""
import argparse,collections,csv,codecs,json,sqlite3,tarfile,uuid
from pathlib import Path
from aria_source_index import digest,read,require,guid
from aria_index_depth import batched,clean,optint,count
from catalog_recording_tag_global_eligibility import tables,fields,ident,boolean
from aria_index_ams_global_identity_plan import gtin
SCHEMA="""
CREATE TABLE edition_group_identity(id INTEGER PRIMARY KEY,mbid BLOB NOT NULL UNIQUE,title TEXT NOT NULL,credit_id INTEGER NOT NULL);
CREATE TABLE edition_recording_identity(id INTEGER PRIMARY KEY,mbid BLOB NOT NULL UNIQUE);
CREATE TABLE edition_credit(id INTEGER PRIMARY KEY,name TEXT NOT NULL);
CREATE TABLE edition(id INTEGER PRIMARY KEY,mbid BLOB NOT NULL UNIQUE,release_group INTEGER NOT NULL,title TEXT NOT NULL,credit_id INTEGER NOT NULL,status INTEGER,barcode_raw TEXT,gtin TEXT);
CREATE INDEX edition_group ON edition(release_group,id);
CREATE TABLE edition_medium(id INTEGER PRIMARY KEY,edition INTEGER NOT NULL,position INTEGER NOT NULL);
CREATE INDEX edition_medium_release ON edition_medium(edition,position,id);
CREATE TABLE edition_track(edition INTEGER NOT NULL,disc_position INTEGER NOT NULL,track_position INTEGER NOT NULL,track_id INTEGER NOT NULL,medium_id INTEGER NOT NULL,recording INTEGER NOT NULL,printed_number TEXT NOT NULL,title TEXT NOT NULL,credit_id INTEGER NOT NULL,duration_ms INTEGER,PRIMARY KEY(edition,disc_position,track_position,track_id)) WITHOUT ROWID;
CREATE TABLE edition_track_count(edition INTEGER PRIMARY KEY,n INTEGER NOT NULL);
CREATE TABLE representative_edition(release_group INTEGER PRIMARY KEY,edition INTEGER NOT NULL,method TEXT NOT NULL);
CREATE TABLE canonical_release_hint(source_release BLOB PRIMARY KEY,canonical_release BLOB NOT NULL,group_mbid BLOB NOT NULL) WITHOUT ROWID;
"""
def parse_core(db,core):
    seen=set();official=set()
    for name,stream in tables(core,{"release","release_status","medium","track","release_group","recording","artist_credit"}):
        if name=="release_group":
            batched(db,"INSERT INTO edition_group_identity VALUES(?,?,?,?)",((ident(p[0]),guid(p[1].decode("ascii")),clean(p[2]),ident(p[3])) for p in fields(stream,name)))
        elif name=="recording":
            batched(db,"INSERT INTO edition_recording_identity VALUES(?,?)",((ident(p[0]),guid(p[1].decode("ascii"))) for p in fields(stream,name)))
        elif name=="artist_credit":
            batched(db,"INSERT INTO edition_credit VALUES(?,?)",((ident(p[0]),clean(p[1])) for p in fields(stream,name)))
        elif name=="release":
            def release():
                for p in fields(stream,name):
                    raw=clean(p[9])
                    yield ident(p[0]),guid(p[1].decode("ascii")),ident(p[4]),clean(p[2]),ident(p[3]),optint(p[5]),raw,gtin(raw)
            batched(db,"INSERT INTO edition VALUES(?,?,?,?,?,?,?,?)",release())
        elif name=="release_status":official={ident(p[0]) for p in fields(stream,name) if clean(p[1]).casefold()=="official"}
        elif name=="medium":
            batched(db,"INSERT INTO edition_medium VALUES(?,?,?)",((ident(p[0]),ident(p[1]),ident(p[2])) for p in fields(stream,name)))
        else:
            require({"release","medium","release_status"}<=seen and official,"core order/status")
            params=",".join("?" for _ in official)
            db.execute(f"DELETE FROM edition WHERE status IS NULL OR status NOT IN ({params})",tuple(official))
            db.execute("DELETE FROM edition_medium WHERE edition NOT IN (SELECT id FROM edition)")
            medium={m:(e,pos) for m,e,pos in db.execute("SELECT id,edition,position FROM edition_medium")}
            def tracks():
                for p in fields(stream,name):
                    mid=ident(p[3]);link=medium.get(mid)
                    if link and boolean(p[11])==0:
                        yield link[0],link[1],int(p[4]),ident(p[0]),mid,ident(p[2]),clean(p[5]),clean(p[6]),ident(p[7]),optint(p[8])
            batched(db,"INSERT INTO edition_track VALUES(?,?,?,?,?,?,?,?,?,?)",tracks())
        db.commit();seen.add(name);print("ARIA_EDITION_CORE",name,flush=True)
    require(seen=={"release","release_status","medium","track","release_group","recording","artist_credit"},"missing core tables")
    db.execute("INSERT INTO edition_track_count SELECT edition,COUNT(*) FROM edition_track GROUP BY edition")
def canonical_rows(stream):
    # Published canonical_release_redirect.csv has exactly three UUID columns.
    reader=csv.reader(stream)
    for i,row in enumerate(reader):
        if i==0 and row==["release_mbid","canonical_release_mbid","release_group_mbid"]:continue
        require(len(row)==3,"canonical release CSV schema")
        vals=tuple(uuid.UUID(v).bytes for v in row)
        require(all(v!=bytes(16) for v in vals),"zero UUID")
        yield vals
def load_canonical(db,archive):
    found=0
    # Caller passes decompressed tar stream. Ignore all other files, including
    # recording redirect (representative versions are not recording equality).
    with tarfile.open(fileobj=archive,mode="r|") as tar:
        for member in tar:
            if member.isfile() and Path(member.name).name=="canonical_release_redirect.csv":
                found+=1;require(found==1,"duplicate canonical release mapping")
                with tar.extractfile(member) as src:
                    # tarfile stream members are not seekable; decode forward lines.
                    batched(db,"INSERT INTO canonical_release_hint VALUES(?,?,?)",canonical_rows(codecs.iterdecode(src,"utf-8")))
    require(found==1,"canonical release mapping absent")
def select_representative(db):
    # Same group and official target edition with nondata tracks; contradictory
    # proposals, cross-snapshot absent IDs remain candidate evidence only.
    db.executescript("""
    DELETE FROM representative_edition;
    DROP TABLE IF EXISTS temp.canonical_group_candidate;
    CREATE TEMP TABLE canonical_group_candidate(release_group INTEGER NOT NULL,edition INTEGER NOT NULL,PRIMARY KEY(release_group,edition)) WITHOUT ROWID;
    INSERT OR IGNORE INTO canonical_group_candidate
    SELECT g.id,e.id FROM canonical_release_hint h
    JOIN edition_group_identity g ON g.mbid=h.group_mbid
    JOIN edition s ON s.mbid=h.source_release AND s.release_group=g.id
    JOIN edition e ON e.mbid=h.canonical_release AND e.release_group=g.id
    JOIN edition_track_count t ON t.edition=e.id;
    INSERT INTO representative_edition
    SELECT release_group,MIN(edition),'official_canonical_hint_validated' FROM canonical_group_candidate
    GROUP BY release_group HAVING COUNT(*)=1;
    INSERT INTO representative_edition
    WITH ranked AS (
        SELECT e.release_group,e.id,
        ROW_NUMBER() OVER(PARTITION BY e.release_group ORDER BY
          CASE WHEN e.title=g.title THEN 0 ELSE 1 END,
          CASE WHEN e.credit_id=g.credit_id THEN 0 ELSE 1 END,e.id) AS rank
        FROM edition e JOIN edition_track_count t ON t.edition=e.id JOIN edition_group_identity g ON g.id=e.release_group
        WHERE NOT EXISTS(SELECT 1 FROM representative_edition r WHERE r.release_group=e.release_group)
    )
    SELECT release_group,id,'deterministic_official_fallback' FROM ranked WHERE rank=1;
    """)
    q={
      "official_editions":"SELECT COUNT(*) FROM edition",
      "groups_with_official_editions":"SELECT COUNT(DISTINCT release_group) FROM edition",
      "nondata_track_occurrences":"SELECT COUNT(*) FROM edition_track",
      "distinct_recordings":"SELECT COUNT(DISTINCT recording) FROM edition_track",
      "editions_with_tracks":"SELECT COUNT(*) FROM edition_track_count",
      "groups_with_representative":"SELECT COUNT(*) FROM representative_edition",
      "canonical_hint_rows":"SELECT COUNT(*) FROM canonical_release_hint",
      "canonical_hint_missing_target_or_wrong_group":"SELECT COUNT(*) FROM canonical_release_hint h LEFT JOIN edition e ON e.mbid=h.canonical_release LEFT JOIN edition_group_identity g ON g.mbid=h.group_mbid WHERE e.id IS NULL OR g.id IS NULL OR e.release_group!=g.id",
      "canonical_group_conflicts":"SELECT COUNT(*) FROM (SELECT release_group FROM canonical_group_candidate GROUP BY release_group HAVING COUNT(*)>1)",
      "canonical_representatives":"SELECT COUNT(*) FROM representative_edition WHERE method='official_canonical_hint_validated'",
      "fallback_representatives":"SELECT COUNT(*) FROM representative_edition WHERE method='deterministic_official_fallback'",
      "representative_track_occurrences":"SELECT SUM(t.n) FROM representative_edition e JOIN edition_track_count t ON t.edition=e.edition",
      "orphan_editions":"SELECT COUNT(*) FROM edition e LEFT JOIN edition_group_identity g ON g.id=e.release_group WHERE g.id IS NULL",
      "orphan_tracks":"SELECT COUNT(*) FROM edition_track t LEFT JOIN edition_recording_identity r ON r.id=t.recording WHERE r.id IS NULL",
      "orphan_track_credits":"SELECT COUNT(*) FROM edition_track t LEFT JOIN edition_credit c ON c.id=t.credit_id WHERE c.id IS NULL",
      "base_groups_matched_uuid":"SELECT COUNT(*) FROM representative_edition e JOIN edition_group_identity g ON g.id=e.release_group JOIN mb.disc_group b ON b.mbid=g.mbid",
      "base_recordings_matched_uuid":"SELECT COUNT(*) FROM (SELECT DISTINCT recording FROM edition_track) t JOIN edition_recording_identity r ON r.id=t.recording JOIN mb.disc_recording b ON b.mbid=r.mbid"
    }
    counts={k:count(db,v) for k,v in q.items()}
    require(not any(counts[k] for k in ("orphan_editions","orphan_tracks","orphan_track_credits")),"orphan release/track metadata")
    require(counts["groups_with_representative"]==counts["canonical_representatives"]+counts["fallback_representatives"],"representative accounting")
    return counts
def main():
    p=argparse.ArgumentParser()
    for k in ("mb","mb-manifest","core","database","manifest"):p.add_argument("--"+k,type=Path,required=True)
    p.add_argument("--canonical-archive",type=Path)
    p.add_argument("--edition-snapshot",required=True);p.add_argument("--core-sha",required=True);p.add_argument("--canonical-sha");p.add_argument("--canonical-snapshot")
    a=p.parse_args();m=read(a.mb_manifest);core=digest(a.core)
    require(m["scope"]=="global_musicbrainz_unified_candidate_not_production" and digest(a.mb)==m["database_sha256"] and core==a.core_sha,"source provenance")
    require(a.edition_snapshot=="20261226-002605","edition source snapshot")
    canonical_args=(a.canonical_archive,a.canonical_sha,a.canonical_snapshot)
    require(all(canonical_args) or not any(canonical_args),"incomplete canonical receipt")
    if a.canonical_archive:require(digest(a.canonical_archive)==a.canonical_sha and a.canonical_snapshot=="20261217-080003","canonical receipt")
    require(not a.database.exists(),"output exists")
    import subprocess
    with sqlite3.connect(a.database) as db:
        db.execute("PRAGMA journal_mode=OFF");db.execute("PRAGMA synchronous=OFF");db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-524288")
        db.execute("ATTACH DATABASE ? AS mb",(a.mb.resolve().as_uri()+"?mode=ro&immutable=1",))
        db.executescript(SCHEMA);parse_core(db,a.core)
        if a.canonical_archive:
            with subprocess.Popen(["zstd","-dc","--",str(a.canonical_archive)],stdout=subprocess.PIPE) as cp:
                load_canonical(db,cp.stdout)
                require(cp.wait()==0,"canonical decompression")
        db.commit();counts=select_representative(db);db.commit()
        require(counts["nondata_track_occurrences"]>=m["counts"]["official_group_recording_pairs"] and counts["base_recordings_matched_uuid"]>0 and counts["base_groups_matched_uuid"]>0,"incomplete official tracklists or missing UUID bridge")
        require(db.execute("PRAGMA main.quick_check").fetchone()==("ok",),"edition integrity")
    doc=dict(scope="musicbrainz_official_edition_tracklists_and_representative_hints_not_recording_merge",snapshot=m["snapshot"],source_database_sha256=m["database_sha256"],core_sha256=core,edition_snapshot=a.edition_snapshot,canonical_snapshot=a.canonical_snapshot,canonical_sha256=a.canonical_sha,representative_policy="validated_canonical_hints_then_deterministic_fallback" if a.canonical_archive else "deterministic_official_fallback_only_no_canonical_hints",database_sha256=digest(a.database),counts=counts,limitations=["Each official edition retains ordered disc/track positions, same-recording repeats and printed credits","Edition source is a newer independent signed snapshot; old base relationships use exact recording/group UUID only, never snapshot-local integer IDs","Canonical hints, if supplied, must match exact official target and same group; absent/conflicting hints use deterministic fallback","No recording redirect imported and no recording/version merge; canonical hints are optional display metadata","No audio/media/provider availability"])
    a.manifest.write_text(json.dumps(doc,ensure_ascii=False,sort_keys=True)+"\n")
    print("ARIA_OFFICIAL_EDITION_COUNTS",json.dumps(counts,sort_keys=True),flush=True)
if __name__=="__main__":main()
