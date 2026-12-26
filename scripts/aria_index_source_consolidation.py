#!/usr/bin/env python3
"""Combine authenticated MB and Discogs source tables without inflating repeats.
Exact artist links and weaker name nominations are separate. Title/duration
overlap is conservative metadata evidence, not an audio/ISRC equivalence grant."""
import argparse,json,sqlite3,re
from pathlib import Path
from aria_source_index import read,digest,require
from aria_discogs_census import folded
from aria_discogs_native_index import SCHEMA as DISCOGS_SCHEMA
from aria_index_depth import batched,count
from aria_index_discogs_artist_bridge import PROOF_SCHEMA
MATCH_SCHEMA="""
CREATE TABLE dc_artist_identity(artist_id INTEGER PRIMARY KEY,mb_artist INTEGER NOT NULL,evidence TEXT NOT NULL CHECK(evidence IN('exact_source_artist_link','unique_name_nomination')));
CREATE TABLE dc_candidate_overlap(
 artist_id INTEGER NOT NULL,title_key TEXT NOT NULL,mb_artist INTEGER NOT NULL,artist_evidence TEXT NOT NULL,
 mb_title_matches INTEGER NOT NULL,duration_matches INTEGER NOT NULL,unique_mb_recording INTEGER,
 status TEXT NOT NULL,PRIMARY KEY(artist_id,title_key)
) WITHOUT ROWID;
CREATE INDEX dc_candidate_overlap_status ON dc_candidate_overlap(status);
"""
def name_key(name):
    return folded(re.sub(r"\s+\(\d+\)$","",name or ""))
def status(artist_evidence,mb_matches,duration_matches):
    if artist_evidence=="exact_source_artist_link":
        if mb_matches==0:return "linked_artist_new_title_candidate"
        if mb_matches==1 and duration_matches==1:return "likely_metadata_overlap"
        return "possible_title_overlap"
    if mb_matches:return "name_nomination_possible_overlap"
    return "name_nomination_no_title"
def identity_links(db):
    db.executescript(MATCH_SCHEMA+"""
    INSERT INTO dc_artist_identity
      SELECT b.id,a.id,'exact_source_artist_link' FROM dc_artist_bridge b JOIN disc_artist a ON a.mbid=b.mbid
      WHERE EXISTS(SELECT 1 FROM dc_candidate c WHERE c.artist_id=b.id);
    CREATE TEMP TABLE mb_name_key(name_key TEXT NOT NULL,id INTEGER NOT NULL,PRIMARY KEY(name_key,id)) WITHOUT ROWID;
    CREATE TEMP TABLE dc_name_key(name_key TEXT NOT NULL,id INTEGER NOT NULL,PRIMARY KEY(name_key,id)) WITHOUT ROWID;
    """)
    batched(db,"INSERT INTO mb_name_key VALUES(?,?)",((k,id) for id,n in db.execute("SELECT id,name FROM disc_artist") if (k:=name_key(n))))
    batched(db,"INSERT INTO dc_name_key VALUES(?,?)",((k,id) for id,n in db.execute("SELECT id,name FROM dc_artist WHERE name IS NOT NULL") if (k:=name_key(n))))
    db.executescript("""
    INSERT OR IGNORE INTO dc_artist_identity
      WITH mb_unique AS (SELECT name_key,MIN(id) id FROM mb_name_key GROUP BY name_key HAVING COUNT(*)=1),
           dc_unique AS (SELECT name_key,MIN(id) id FROM dc_name_key GROUP BY name_key HAVING COUNT(*)=1)
      SELECT d.id,m.id,'unique_name_nomination' FROM dc_unique d JOIN mb_unique m ON m.name_key=d.name_key
      WHERE EXISTS(SELECT 1 FROM dc_candidate c WHERE c.artist_id=d.id);
    CREATE TEMP TABLE mb_match_targets(id INTEGER PRIMARY KEY);
    INSERT INTO mb_match_targets SELECT DISTINCT mb_artist FROM dc_artist_identity;
    CREATE TEMP TABLE mb_title_key(artist INTEGER NOT NULL,title_key TEXT NOT NULL,recording INTEGER NOT NULL,duration INTEGER,PRIMARY KEY(artist,title_key,recording)) WITHOUT ROWID;
    """)
    db.execute("DROP TABLE mb_name_key");db.execute("DROP TABLE dc_name_key")
def candidates(db):
    # Solo canonical credits only; collaborators are not equivalent solo artists.
    source=db.execute("""SELECT ca.artist,r.id,r.title,r.duration_ms
        FROM mb_match_targets t JOIN disc_credit_artist ca ON ca.artist=t.id AND ca.position=0
        JOIN disc_credit c ON c.id=ca.credit AND c.expected_artists=1
        JOIN disc_recording r ON r.credit_id=c.id ORDER BY ca.artist,r.id""")
    batched(db,"INSERT OR IGNORE INTO mb_title_key VALUES(?,?,?,?)",((artist,k,r,d) for artist,r,title,d in source if (k:=folded(title))))
    db.executescript("""
      INSERT INTO dc_candidate_overlap
      WITH counts AS (
        SELECT d.artist_id,d.title_key,a.mb_artist,a.evidence,COUNT(m.recording) AS n,
          SUM(CASE WHEN m.duration>0 AND d.min_duration>0 AND d.max_duration>0 AND d.max_duration-d.min_duration<=2 AND ABS(m.duration-d.min_duration*1000)<=2000 THEN 1 ELSE 0 END) AS durations,
          MIN(m.recording) AS only_id
        FROM dc_candidate d JOIN dc_artist_identity a ON a.artist_id=d.artist_id LEFT JOIN mb_title_key m ON m.artist=a.mb_artist AND m.title_key=d.title_key
        GROUP BY d.artist_id,d.title_key
      )
      SELECT artist_id,title_key,mb_artist,evidence,n,durations,
        CASE WHEN evidence='exact_source_artist_link' AND n=1 AND durations=1 THEN only_id ELSE NULL END,
        CASE WHEN evidence='exact_source_artist_link' AND n=0 THEN 'linked_artist_new_title_candidate'
             WHEN evidence='exact_source_artist_link' AND n=1 AND durations=1 THEN 'likely_metadata_overlap'
             WHEN evidence='exact_source_artist_link' THEN 'possible_title_overlap'
             WHEN n>0 THEN 'name_nomination_possible_overlap'
             ELSE 'name_nomination_no_title' END
      FROM counts;
    """)
    db.execute("DROP TABLE mb_title_key");db.execute("DROP TABLE mb_match_targets")
def artist_coverage(db):
    # Each recording/group has one credit; artist may occur more than once
    # per credit, so collapse credit membership first. Official group links
    # indicate at least one non-data recording, not complete edition tracklists.
    db.executescript("""
    CREATE TEMP TABLE credit_rec_counts AS SELECT credit_id,COUNT(*) n,SUM(is_video=0) audio FROM disc_recording GROUP BY credit_id;
    CREATE UNIQUE INDEX credit_rec_counts_key ON credit_rec_counts(credit_id);
    CREATE TEMP TABLE credit_group_counts AS SELECT g.credit_id,COUNT(*) n,
      SUM(EXISTS(SELECT 1 FROM disc_group_recording x WHERE x.release_group=g.id)) official,
      SUM(CASE WHEN LOWER(t.name)='album' THEN 1 ELSE 0 END) albums,
      SUM(CASE WHEN LOWER(t.name)='single' THEN 1 ELSE 0 END) singles,
      SUM(CASE WHEN LOWER(t.name)='ep' THEN 1 ELSE 0 END) eps
      FROM disc_group g LEFT JOIN disc_group_type t ON t.id=g.primary_type GROUP BY g.credit_id;
    CREATE UNIQUE INDEX credit_group_counts_key ON credit_group_counts(credit_id);
    CREATE TEMP TABLE artist_catalog_counts AS
      SELECT a.artist,SUM(COALESCE(r.n,0)) recordings,SUM(COALESCE(r.audio,0)) non_video,
        SUM(COALESCE(g.n,0)) groups_count,SUM(COALESCE(g.official,0)) official_groups,
        SUM(COALESCE(g.albums,0)) albums,SUM(COALESCE(g.singles,0)) singles,SUM(COALESCE(g.eps,0)) eps
      FROM (SELECT DISTINCT artist,credit FROM disc_credit_artist) a
      LEFT JOIN credit_rec_counts r ON r.credit_id=a.credit
      LEFT JOIN credit_group_counts g ON g.credit_id=a.credit GROUP BY a.artist;
    CREATE UNIQUE INDEX artist_catalog_counts_key ON artist_catalog_counts(artist);
    """)
    cols=["artists_in_credit_table","artists_with_recordings","artists_with_non_video_recordings","artists_with_groups","artists_with_official_groups_containing_recordings","artists_with_albums","artists_with_singles","artists_with_eps","artists_with_recordings_and_groups","artists_with_credit_but_no_recording_or_group"]
    row=db.execute("""SELECT COUNT(*),SUM(recordings>0),SUM(non_video>0),SUM(groups_count>0),SUM(official_groups>0),SUM(albums>0),SUM(singles>0),SUM(eps>0),SUM(recordings>0 AND groups_count>0),SUM(recordings=0 AND groups_count=0) FROM artist_catalog_counts""").fetchone()
    stats=dict(zip(cols,(v or 0 for v in row)))
    stats["artists_without_recording_or_group"]=count(db,"SELECT COUNT(*) FROM disc_artist")-count(db,"SELECT COUNT(*) FROM artist_catalog_counts WHERE recordings>0 OR groups_count>0")
    for col,label in (("non_video","non_video_recordings"),("groups_count","release_groups")):
        n,avg=db.execute(f"SELECT COUNT(*),AVG({col}) FROM artist_catalog_counts WHERE {col}>0").fetchone()
        stats[label+"_per_linked_artist_mean"]=round(avg or 0,2)
        stats[label+"_per_linked_artist_p50"]=db.execute(f"SELECT {col} FROM artist_catalog_counts WHERE {col}>0 ORDER BY {col} LIMIT 1 OFFSET ?",((n-1)//2,)).fetchone()[0] if n else 0
        stats[label+"_per_linked_artist_p90"]=db.execute(f"SELECT {col} FROM artist_catalog_counts WHERE {col}>0 ORDER BY {col} LIMIT 1 OFFSET ?",((n-1)*90//100,)).fetchone()[0] if n else 0
    for table in ("artist_catalog_counts","credit_rec_counts","credit_group_counts"):db.execute("DROP TABLE "+table)
    return stats
def metrics(db):
    q={
       "musicbrainz_recordings":"SELECT COUNT(*) FROM disc_recording",
       "musicbrainz_non_video":"SELECT COUNT(*) FROM disc_recording WHERE is_video=0",
       "discogs_title_occurrences":"SELECT COUNT(*) FROM dc_track",
       "discogs_conservative_native_keys":"SELECT COUNT(*) FROM dc_candidate",
       "exact_artist_links":"SELECT COUNT(*) FROM dc_artist_identity WHERE evidence='exact_source_artist_link'",
       "name_only_artist_nominations":"SELECT COUNT(*) FROM dc_artist_identity WHERE evidence='unique_name_nomination'",
       "unlinked_candidate_keys":"SELECT COUNT(*) FROM dc_candidate c LEFT JOIN dc_artist_identity a ON c.artist_id=a.artist_id WHERE a.artist_id IS NULL",
       "discogs_exact_artist_alias_keys_collapsed":"SELECT COUNT(*) FROM dc_candidate_overlap WHERE artist_evidence='exact_source_artist_link'",
       "discogs_distinct_exact_artist_title_keys":"SELECT COUNT(*) FROM (SELECT DISTINCT mb_artist,title_key FROM dc_candidate_overlap WHERE artist_evidence='exact_source_artist_link')",
       "exact_artist_titles_no_mb_title_hit":"SELECT COUNT(*) FROM (SELECT DISTINCT mb_artist,title_key FROM dc_candidate_overlap WHERE status='linked_artist_new_title_candidate')",
       "exact_artist_titles_with_mb_title_hit":"SELECT COUNT(*) FROM (SELECT DISTINCT mb_artist,title_key FROM dc_candidate_overlap WHERE artist_evidence='exact_source_artist_link' AND mb_title_matches>0)",
       "likely_overlaps_unique_mbids":"SELECT COUNT(DISTINCT unique_mb_recording) FROM dc_candidate_overlap WHERE status='likely_metadata_overlap'",
       "exact_linked_mb_artists_with_discogs_candidates":"SELECT COUNT(DISTINCT mb_artist) FROM dc_artist_identity WHERE evidence='exact_source_artist_link'",
       "discogs_candidate_artists_without_exact_mb_link":"SELECT COUNT(DISTINCT c.artist_id) FROM dc_candidate c LEFT JOIN dc_artist_identity a ON a.artist_id=c.artist_id AND a.evidence='exact_source_artist_link' WHERE a.artist_id IS NULL"
    }
    stats={k:count(db,v) for k,v in q.items()}
    stats["native_candidate_keys_by_match_status"]=dict(db.execute("SELECT status,COUNT(*) FROM dc_candidate_overlap GROUP BY status"))
    stats["exact_artist_alias_duplicate_keys"]=stats["discogs_exact_artist_alias_keys_collapsed"]-stats["discogs_distinct_exact_artist_title_keys"]
    # An upper bound for catalog *keys*, not distinct recording count. Subtract
    # known possible repeats by artist/title but keep unresolved keys separate.
    stats["upper_unresolved_catalog_key_count"]=stats["musicbrainz_recordings"]+stats["discogs_conservative_native_keys"]-stats["exact_artist_alias_duplicate_keys"]-stats["exact_artist_titles_with_mb_title_hit"]
    return stats
def main():
    p=argparse.ArgumentParser()
    for k in ("mb","mb-manifest","discogs","discogs-manifest","bridge","bridge-manifest","summary"):p.add_argument("--"+k,type=Path,required=True)
    p.add_argument("--discard-source-after-copy",action="store_true")
    a=p.parse_args();m=read(a.mb_manifest);d=read(a.discogs_manifest);b=read(a.bridge_manifest)
    require(m["scope"]=="global_musicbrainz_unified_candidate_not_production" and digest(a.mb)==m["database_sha256"],"MB provenance")
    require(d["scope"]=="discogs_native_cc0_source_candidate_not_recording_identity" and digest(a.discogs)==d["database_sha256"] and d["base_database_sha256"]==m["expanded_sha256"],"Discogs provenance")
    require(b["scope"]=="discogs_artist_url_hash_bridge_not_recording_identity" and digest(a.bridge)==b["database_sha256"] and b["base_database_sha256"]==m["expanded_sha256"] and b["core_sha256"]==m["inputs"]["mbdump.tar.bz2"] and b["snapshot"]==m["snapshot"],"bridge provenance")
    # The workflow owns this disposable candidate; do not mutate production.
    before=m["database_sha256"]
    with sqlite3.connect(a.mb) as db:
        db.execute("PRAGMA journal_mode=OFF");db.execute("PRAGMA synchronous=OFF");db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-524288")
        db.execute("ATTACH DATABASE ? AS dc",(a.discogs.resolve().as_uri()+"?mode=ro&immutable=1",))
        db.executescript(DISCOGS_SCHEMA)
        for table in ("dc_release","dc_track","dc_artist","dc_artist_bridge","dc_candidate"):
            db.execute("INSERT INTO main."+table+" SELECT * FROM dc."+table)
            require(count(db,"SELECT COUNT(*) FROM main."+table)==count(db,"SELECT COUNT(*) FROM dc."+table),"native source copy count")
            db.commit();print("ARIA_SOURCE_COPY",table,flush=True)
        db.execute("DETACH DATABASE dc")
        if a.discard_source_after_copy:a.discogs.unlink()
        db.execute("ATTACH DATABASE ? AS bridge",(a.bridge.resolve().as_uri()+"?mode=ro&immutable=1",))
        db.executescript(PROOF_SCHEMA)
        db.execute("INSERT INTO dc_artist_link_proof SELECT * FROM bridge.dc_artist_link_proof")
        require(count(db,"SELECT COUNT(*) FROM dc_artist_link_proof")==b["counts"]["parsed_proofs"],"bridge proof accounting")
        # The pinned native import had no parsed IDs. Recompute exact links
        # from all the recovered source-hash proofs, not name nominations.
        require(count(db,"SELECT COUNT(*) FROM dc_artist_bridge")==0,"unexpected pre-existing bridge")
        db.execute("INSERT INTO dc_artist_bridge SELECT b.id,b.mbid FROM bridge.dc_artist_bridge b JOIN disc_artist a ON a.mbid=b.mbid")
        require(count(db,"SELECT COUNT(*) FROM dc_artist_bridge")>0,"no recovered exact artist identity")
        db.commit();db.execute("DETACH DATABASE bridge")
        print("ARIA_UNIFIED_BRIDGE_LINKS",count(db,"SELECT COUNT(*) FROM dc_artist_bridge"),flush=True)
        identity_links(db);db.commit()
        candidates(db);db.commit()
        stats=metrics(db)
        coverage=artist_coverage(db)
        print("ARIA_UNIFIED_ARTIST_COVERAGE",json.dumps(coverage,sort_keys=True),flush=True)
        require(stats["musicbrainz_recordings"]==m["counts"]["all_recordings"] and stats["discogs_title_occurrences"]==d["counts"]["source_track_title_occurrences"] and stats["discogs_conservative_native_keys"]==d["counts"]["conservative_artist_title_candidates"],"source counts changed")
        manifest={"schema":1,"scope":"unified_musicbrainz_discogs_metadata_candidate_not_production","musicbrainz_snapshot":m["snapshot"],"musicbrainz_source_sha256":before,"discogs_source_sha256":d["database_sha256"],"musicbrainz_counts":m["counts"],"discogs_counts":d["counts"],"bridge_counts":b["counts"],"bridge_sha256":b["database_sha256"],"artist_coverage":coverage,"counts":stats,"attribution":[m["attribution"],d["attribution"]],"limitations":["A title occurrence is not a distinct recording; conservative Discogs title keys often aggregate multiple editions and may contain multiple performances","Exact artist-link plus title/duration suggests likely overlap, not audio/ISRC verification; name-only matches are unresolved nominations","Upper unresolved catalog key count is not a guaranteed distinct recording count; ambiguous multiartist/unpositioned Discogs track observations do not inflate it","No playback, provider availability, artwork or genre grants"]}
        db.execute("INSERT INTO meta VALUES(?,?)",("unified_mb_discogs_manifest",json.dumps(manifest,sort_keys=True)))
        db.commit();require(db.execute("PRAGMA main.quick_check").fetchone()==("ok",),"unified integrity")
    manifest["database_sha256"]=digest(a.mb)
    a.summary.write_text(json.dumps(manifest,sort_keys=True)+"\n")
    print("ARIA_UNIFIED_SOURCE_COUNTS",json.dumps(stats,sort_keys=True),flush=True)
if __name__=="__main__":main()
