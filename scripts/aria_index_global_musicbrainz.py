#!/usr/bin/env python3
"""Materialize every recording, artist, release group and official group
membership in the signed MusicBrainz snapshot, retaining source provenance."""
import argparse,json,sqlite3,shutil
from pathlib import Path
from aria_source_index import digest,read,require,guid
from aria_index_depth import batched,clean,optint,count,rows
from aria_index_discography import SCHEMA,group_links
from aria_index_artist_genre import SCHEMA as INFERENCE_SCHEMA
from aria_index_catalog_matching import normalized_isrc
from catalog_recording_tag_global_eligibility import tables,fields,ident,boolean

def populate(db,core):
    # Reuse the prior normalized schema without temporary staging tables.
    schema=SCHEMA.split("CREATE TEMP TABLE raw_artist")[0]
    schema=schema.replace("CREATE INDEX disc_credit_artist_seed ON disc_credit_artist(artist,credit);","")
    schema=schema.replace("CREATE INDEX disc_group_recording_inverse ON disc_group_recording(recording,release_group);","")
    db.executescript(schema)
    db.execute("ALTER TABLE disc_recording ADD COLUMN is_video INTEGER NOT NULL DEFAULT 0")
    official=set()
    wanted={"artist","artist_credit","artist_credit_name","recording","release_group","release_group_primary_type","release_status","isrc"}
    for name,stream in tables(core,wanted):
        if name=="artist":
            batched(db,"INSERT INTO disc_artist VALUES(?,?,?)",((ident(p[0]),guid(p[1].decode("ascii")),clean(p[2])) for p in fields(stream,name)))
        elif name=="artist_credit":
            batched(db,"INSERT INTO disc_credit VALUES(?,?,?)",((ident(p[0]),clean(p[1]),int(p[2])) for p in fields(stream,name)))
        elif name=="artist_credit_name":
            batched(db,"INSERT INTO disc_credit_artist VALUES(?,?,?,?,?)",((ident(p[0]),int(p[1]),ident(p[2]),clean(p[3]),clean(p[4])) for p in fields(stream,name)))
        elif name=="recording":
            batched(db,"INSERT INTO disc_recording VALUES(?,?,?,?,?,?,?)",((ident(p[0]),guid(p[1].decode("ascii")),clean(p[2]),ident(p[3]),optint(p[4]),1,boolean(p[8])) for p in fields(stream,name)))
        elif name=="release_group":
            batched(db,"INSERT INTO disc_group(id,mbid,title,credit_id,primary_type) VALUES(?,?,?,?,?)",((ident(p[0]),guid(p[1].decode("ascii")),clean(p[2]),ident(p[3]),optint(p[4])) for p in fields(stream,name)))
        elif name=="release_group_primary_type":
            batched(db,"INSERT INTO disc_group_type VALUES(?,?)",((ident(p[0]),clean(p[1])) for p in fields(stream,name)))
        elif name=="release_status":
            official={ident(p[0]) for p in fields(stream,name) if clean(p[1]).casefold()=="official"}
        elif name=="isrc":
            batched(db,"INSERT OR IGNORE INTO disc_isrc VALUES(?,?)",((ident(p[1]),code) for p in fields(stream,name) if (code:=normalized_isrc(clean(p[2])))))
        db.commit();print("ARIA_GLOBAL_MB_CORE",name,flush=True)
    require(official,"official release status")
    db.executescript("""
    CREATE INDEX disc_credit_artist_seed ON disc_credit_artist(artist,credit);
    CREATE INDEX disc_recording_credit ON disc_recording(credit_id);
    CREATE INDEX disc_group_credit ON disc_group(credit_id);
    INSERT INTO disc_seed SELECT a.id,a.mbid,CASE WHEN f.id IS NULL THEN 'global_catalog' ELSE 'expanded_catalog' END
      FROM disc_artist a JOIN (SELECT DISTINCT artist FROM disc_credit_artist) c ON a.id=c.artist LEFT JOIN full_artist f ON f.id=a.id AND f.mbid=a.mbid;
    """)
    group_links(db,core,official)
    db.execute("CREATE INDEX disc_group_recording_inverse ON disc_group_recording(recording,release_group)")
def explicit_tags(db,derived):
    genre_ids={r[0] for r in db.execute("SELECT id FROM full_genre")}
    db.executescript("""
    CREATE TABLE global_direct_genre(entity TEXT NOT NULL CHECK(entity IN('artist','recording','release_group')),entity_id INTEGER NOT NULL,genre INTEGER NOT NULL,votes INTEGER NOT NULL,PRIMARY KEY(entity,entity_id,genre)) WITHOUT ROWID;
    """)
    for name,stream in tables(derived,{"release_group_meta","artist_tag","recording_tag","release_group_tag"}):
        if name=="release_group_meta":
            batched(db,"UPDATE disc_group SET first_year=?,first_month=?,first_day=? WHERE id=?",((optint(p[2]),optint(p[3]),optint(p[4]),ident(p[0])) for p in rows(stream,name)))
        else:
            kind=name.removesuffix("_tag")
            def tags():
                for raw in stream:
                    p=raw.rstrip(b"\n").split(b"\t");require(len(p)==4,"direct genre schema")
                    g=ident(p[1]);v=int(p[2])
                    if g in genre_ids and v!=0:yield(kind,ident(p[0]),g,v)
            batched(db,"INSERT INTO global_direct_genre VALUES(?,?,?,?)",tags())
        print("ARIA_GLOBAL_MB_DERIVED",name,flush=True)
    db.execute("CREATE INDEX global_direct_genre_route ON global_direct_genre(entity,genre,votes DESC,entity_id)")
def build(a):
    m=read(a.manifest);i=read(a.inference_manifest)
    require(m["scope"]=="expanded_unified_offline_candidate_not_production" and digest(a.database)==m["database_sha256"] and digest(a.core)==m["inputs"]["mbdump.tar.bz2"] and digest(a.derived)==m["inputs"]["mbdump-derived.tar.bz2"],"input provenance")
    require(i["scope"]=="artist_genre_inference_from_recording_evidence_not_recording_grants" and i["source_database_sha256"]==m["database_sha256"] and digest(a.inference)==i["database_sha256"],"inference input")
    require(not a.output.exists(),"output exists")
    shutil.copyfile(a.database,a.output)
    with sqlite3.connect(a.output) as db:
        db.execute("PRAGMA journal_mode=OFF");db.execute("PRAGMA synchronous=OFF");db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-131072")
        populate(db,a.core);explicit_tags(db,a.derived)
        db.execute("ATTACH DATABASE ? AS inf",(a.inference.resolve().as_uri()+"?mode=ro&immutable=1",));db.executescript(INFERENCE_SCHEMA)
        db.execute("INSERT INTO inferred_artist_genre SELECT * FROM inf.inferred_artist_genre")
        q={
           "all_recordings":"SELECT COUNT(*) FROM disc_recording",
           "non_video_recordings":"SELECT COUNT(*) FROM disc_recording WHERE is_video=0",
           "video_recordings":"SELECT COUNT(*) FROM disc_recording WHERE is_video=1",
           "all_artists":"SELECT COUNT(*) FROM disc_artist",
           "credited_artist_ids":"SELECT COUNT(*) FROM disc_seed",
           "all_release_groups":"SELECT COUNT(*) FROM disc_group",
           "official_group_recording_pairs":"SELECT COUNT(*) FROM disc_group_recording",
           "recordings_with_isrc":"SELECT COUNT(DISTINCT recording) FROM disc_isrc",
           "direct_recording_genre_positive":"SELECT COUNT(DISTINCT entity_id) FROM global_direct_genre WHERE entity='recording' AND votes>0",
           "direct_artist_genre_positive":"SELECT COUNT(DISTINCT entity_id) FROM global_direct_genre WHERE entity='artist' AND votes>0",
           "direct_group_genre_positive":"SELECT COUNT(DISTINCT entity_id) FROM global_direct_genre WHERE entity='release_group' AND votes>0",
           "direct_genre_pairs":"SELECT COUNT(*) FROM global_direct_genre",
           "base_confirmed_recording_genre_pairs":"SELECT COUNT(*) FROM full_recording_genre",
           "inferred_artist_genre_pairs":"SELECT COUNT(*) FROM inferred_artist_genre",
           "base_recordings_retained":"SELECT COUNT(*) FROM full_recording f JOIN disc_recording r ON r.id=f.id AND r.mbid=f.mbid",
           "base_groups_retained":"SELECT COUNT(*) FROM full_group f JOIN disc_group g ON g.id=f.id AND g.mbid=f.mbid"
        }
        stats={k:count(db,v) for k,v in q.items()}
        require(stats["all_recordings"]>40000000 and stats["all_release_groups"]>4000000 and stats["all_artists"]>3000000 and stats["non_video_recordings"]+stats["video_recordings"]==stats["all_recordings"],"incomplete global snapshot")
        require(stats["base_recordings_retained"]==m["counts"]["full_recordings"] and stats["base_groups_retained"]==m["counts"]["release_groups"] and stats["base_confirmed_recording_genre_pairs"]==m["counts"]["recording_genre_pairs"],"base data changed")
        require(stats["inferred_artist_genre_pairs"]==i["counts"]["predominant_pairs"]+i["counts"]["secondary_pairs"],"artist inference missing")
        require(count(db,"SELECT COUNT(*) FROM disc_recording r LEFT JOIN disc_credit c ON r.credit_id=c.id WHERE c.id IS NULL")==0,"missing recording credit")
        require(count(db,"SELECT COUNT(*) FROM disc_group g LEFT JOIN disc_credit c ON g.credit_id=c.id WHERE c.id IS NULL")==0,"missing group credit")
        require(count(db,"SELECT COUNT(*) FROM disc_credit_artist c LEFT JOIN disc_artist a ON c.artist=a.id WHERE a.id IS NULL")==0,"missing credit artist")
        manifest={"schema":1,"scope":"global_musicbrainz_unified_candidate_not_production","snapshot":m["snapshot"],"expanded_sha256":m["database_sha256"],"inputs":m["inputs"],"counts":stats,"base_counts":m["counts"],"inference":i,"attribution":m["attribution"],"limitations":["Entire signed MusicBrainz core recording/artist/release-group scope; no claim all are music or playable","Recordings and video entities counted separately; release group recording pairs are official non-data tracks across editions, not one edition sequence","Direct positive/negative MB tag votes preserved typed independently of joint evidence and artist inference, no artist-to-track automatic genre assignment","No provider availability or playback grant"]}
        db.execute("INSERT INTO meta VALUES(?,?)",("global_musicbrainz_manifest",json.dumps(manifest,sort_keys=True)))
        db.commit();require(db.execute("PRAGMA main.quick_check").fetchone()==("ok",),"database integrity")
    manifest["database_sha256"]=digest(a.output);a.summary.write_text(json.dumps(manifest,sort_keys=True)+"\n")
    print("ARIA_GLOBAL_MB_COUNTS",json.dumps(stats,sort_keys=True),flush=True)
def main():
    p=argparse.ArgumentParser()
    for k in ("database","manifest","core","derived","inference","inference-manifest","output","summary"):p.add_argument("--"+k,type=Path,required=True)
    build(p.parse_args())
if __name__=="__main__":main()
