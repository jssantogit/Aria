#!/usr/bin/env python3
"""Open MusicBrainz metadata plan for bounded Apple identity verification.
No Apple catalog calls: preserve canonical IDs, official editions and GTIN conflicts."""
import argparse,json,re,sqlite3
from pathlib import Path
from aria_source_index import digest,read,require,guid
from aria_index_depth import batched,clean,optint,count
from catalog_recording_tag_global_eligibility import tables,fields,ident,boolean

SCHEMA="""
CREATE TABLE ams_source_edition(id INTEGER PRIMARY KEY,mbid BLOB NOT NULL UNIQUE,release_group INTEGER NOT NULL,title TEXT NOT NULL,credit_id INTEGER NOT NULL,status INTEGER,barcode_raw TEXT NOT NULL,gtin TEXT NOT NULL);
CREATE INDEX ams_source_edition_gtin ON ams_source_edition(gtin,release_group,id);
CREATE TABLE ams_source_edition_track(edition_id INTEGER NOT NULL,medium_id INTEGER NOT NULL,disc_position INTEGER NOT NULL,track_position INTEGER NOT NULL,track_id INTEGER NOT NULL,recording INTEGER NOT NULL,printed_number TEXT NOT NULL,title TEXT NOT NULL,credit_id INTEGER NOT NULL,duration_ms INTEGER,PRIMARY KEY(edition_id,disc_position,track_position,track_id)) WITHOUT ROWID;
CREATE TABLE ams_source_unique_isrc(isrc TEXT PRIMARY KEY,recording INTEGER NOT NULL) WITHOUT ROWID;
CREATE INDEX ams_source_unique_isrc_recording ON ams_source_unique_isrc(recording,isrc);
CREATE TABLE ams_source_unique_isrc_preferred(recording INTEGER PRIMARY KEY,isrc TEXT NOT NULL);
CREATE TABLE ams_source_gtin_status(gtin TEXT PRIMARY KEY,editions INTEGER NOT NULL,release_groups INTEGER NOT NULL) WITHOUT ROWID;
"""
def gtin(value):
    if not isinstance(value,str) or not re.fullmatch(r"[0-9 -]{8,40}",value):return None
    s=value.replace(" ","").replace("-","")
    if len(s) not in (8,12,13,14) or set(s)=={"0"}:return None
    total=sum(int(c)*(3 if i%2==0 else 1) for i,c in enumerate(reversed(s[:-1])))
    return s.zfill(14) if (10-total%10)%10==int(s[-1]) else None
def core_editions(db,path):
    db.execute("CREATE TABLE scratch_medium(id INTEGER PRIMARY KEY,edition INTEGER NOT NULL,position INTEGER NOT NULL)")
    seen=set();status_ids=set()
    for name,stream in tables(path,{"medium","release","release_status","track"}):
        if name=="medium":
            batched(db,"INSERT INTO scratch_medium VALUES(?,?,?)",((ident(p[0]),ident(p[1]),ident(p[2])) for p in fields(stream,name)))
        elif name=="release":
            def editions():
                for p in fields(stream,name):
                    raw=clean(p[9]);code=gtin(raw)
                    if code is not None:
                        yield ident(p[0]),guid(p[1].decode("ascii")),ident(p[4]),clean(p[2]),ident(p[3]),optint(p[5]),raw,code
            batched(db,"INSERT INTO ams_source_edition VALUES(?,?,?,?,?,?,?,?)",editions())
        elif name=="release_status":
            status_ids={ident(p[0]) for p in fields(stream,name) if clean(p[1]).casefold()=="official"}
        else:
            require({"release","medium","release_status"}<=seen and status_ids,"unexpected core archive order")
            params=",".join("?" for _ in status_ids)
            db.execute(f"DELETE FROM ams_source_edition WHERE status IS NULL OR status NOT IN ({params})",tuple(status_ids))
            db.execute("DELETE FROM scratch_medium WHERE edition NOT IN (SELECT id FROM ams_source_edition)")
            medium={m:(e,pos) for m,e,pos in db.execute("SELECT id,edition,position FROM scratch_medium")}
            def tracks():
                for p in fields(stream,name):
                    mid=ident(p[3]);link=medium.get(mid)
                    if link and boolean(p[11])==0:
                        yield link[0],mid,link[1],int(p[4]),ident(p[0]),ident(p[2]),clean(p[5]),clean(p[6]),ident(p[7]),optint(p[8])
            batched(db,"INSERT INTO ams_source_edition_track VALUES(?,?,?,?,?,?,?,?,?,?)",tracks())
        db.commit();seen.add(name);print("ARIA_AMS_SOURCE_PLAN_CORE",name,flush=True)
    require({"release","medium","release_status","track"}<=seen,"missing core tables")
    db.execute("DROP TABLE scratch_medium")
    db.execute("INSERT INTO ams_source_gtin_status SELECT gtin,COUNT(*),COUNT(DISTINCT release_group) FROM ams_source_edition GROUP BY gtin")
def isrc_plan(db):
    db.execute("INSERT INTO ams_source_unique_isrc SELECT isrc,MIN(recording) FROM mb.disc_isrc GROUP BY isrc HAVING COUNT(*)=1")
    db.execute("INSERT INTO ams_source_unique_isrc_preferred SELECT recording,MIN(isrc) FROM ams_source_unique_isrc GROUP BY recording")
def main():
    p=argparse.ArgumentParser()
    for key in ("mb","mb-manifest","core","database","manifest"):p.add_argument("--"+key,type=Path,required=True)
    a=p.parse_args();m=read(a.mb_manifest);core=digest(a.core)
    require(m["scope"]=="global_musicbrainz_unified_candidate_not_production" and digest(a.mb)==m["database_sha256"] and core==m["inputs"]["mbdump.tar.bz2"],"source provenance")
    require(not a.database.exists(),"output exists")
    with sqlite3.connect(a.database) as db:
        db.execute("PRAGMA journal_mode=OFF");db.execute("PRAGMA synchronous=OFF");db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-262144")
        db.execute("ATTACH DATABASE ? AS mb",(a.mb.resolve().as_uri()+"?mode=ro&immutable=1",))
        db.executescript(SCHEMA);isrc_plan(db);db.commit();print("ARIA_AMS_SOURCE_PLAN_ISRC",flush=True)
        core_editions(db,a.core);db.commit()
        q={
          "musicbrainz_isrc_rows":"SELECT COUNT(*) FROM mb.disc_isrc",
          "unique_isrc_codes":"SELECT COUNT(*) FROM ams_source_unique_isrc",
          "unique_isrc_recordings":"SELECT COUNT(*) FROM ams_source_unique_isrc_preferred",
          "unique_isrc_nonvideo_recordings":"SELECT COUNT(*) FROM ams_source_unique_isrc_preferred p JOIN mb.disc_recording r ON r.id=p.recording WHERE r.is_video=0",
          "unique_isrc_multiple_artist_credit_recordings":"SELECT COUNT(*) FROM ams_source_unique_isrc_preferred p JOIN mb.disc_recording r ON r.id=p.recording JOIN mb.disc_credit c ON c.id=r.credit_id WHERE c.expected_artists>1",
          "official_editions_valid_gtin":"SELECT COUNT(*) FROM ams_source_edition",
          "distinct_gtins":"SELECT COUNT(*) FROM ams_source_gtin_status",
          "distinct_release_groups_with_gtin":"SELECT COUNT(DISTINCT release_group) FROM ams_source_edition",
          "gtins_multiple_groups":"SELECT COUNT(*) FROM ams_source_gtin_status WHERE release_groups>1",
          "gtins_one_group":"SELECT COUNT(*) FROM ams_source_gtin_status WHERE release_groups=1",
          "gtins_multiple_editions":"SELECT COUNT(*) FROM ams_source_gtin_status WHERE editions>1",
          "edition_nondata_track_occurrences":"SELECT COUNT(*) FROM ams_source_edition_track",
          "distinct_recordings_in_gtin_editions":"SELECT COUNT(DISTINCT recording) FROM ams_source_edition_track",
          "gtin_editions_with_tracks":"SELECT COUNT(DISTINCT edition_id) FROM ams_source_edition_track",
          "recordings_without_isrc_in_gtin_editions":"SELECT COUNT(*) FROM (SELECT DISTINCT t.recording FROM ams_source_edition_track t LEFT JOIN ams_source_unique_isrc_preferred p ON p.recording=t.recording WHERE p.recording IS NULL)"
        }
        stats={k:count(db,v) for k,v in q.items()}
        # Last metric is lack of a globally unique code, not necessarily no ISRC.
        stats["recordings_without_globally_unique_isrc_in_gtin_editions"]=stats.pop("recordings_without_isrc_in_gtin_editions")
        require(stats["unique_isrc_recordings"]<=m["counts"]["recordings_with_isrc"] and stats["official_editions_valid_gtin"]>0 and stats["edition_nondata_track_occurrences"]>0,"source plan accounting")
        require(count(db,"SELECT COUNT(*) FROM ams_source_edition e LEFT JOIN mb.disc_group g ON e.release_group=g.id WHERE g.id IS NULL")==0,"unknown release group")
        require(count(db,"SELECT COUNT(*) FROM ams_source_edition_track t LEFT JOIN mb.disc_recording r ON r.id=t.recording WHERE r.id IS NULL")==0,"unknown recording")
        require(db.execute("PRAGMA main.quick_check").fetchone()==("ok",),"plan integrity")
    doc={"scope":"global_musicbrainz_edition_and_unique_isrc_plan_not_provider_verified","snapshot":m["snapshot"],"source_database_sha256":m["database_sha256"],"core_sha256":core,"database_sha256":digest(a.database),"counts":stats,"limitations":["Official release editions only, valid GS1 check digit; GTIN conflicts and editions with identical codes remain separate","Non-data edition positions and recording IDs; no title-only equivalence","Globally unique ISRC across this full snapshot only, no provider/playback claim","No Apple network or media calls"]}
    a.manifest.write_text(json.dumps(doc,sort_keys=True)+"\n");print("ARIA_AMS_SOURCE_PLAN_COUNTS",json.dumps(stats,sort_keys=True),flush=True)
if __name__=="__main__":main()
