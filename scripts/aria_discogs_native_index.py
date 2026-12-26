#!/usr/bin/env python3
"""Materialize Discogs CC0 native metadata and conservative recording keys.
Flattened CSV cannot restore multi-artist track relationships: retain those
observations without fabricating artist credits or distinct recording counts."""
import argparse,csv,collections,hashlib,io,json,sqlite3,sys
from pathlib import Path
from aria_discogs_census import folded,duration_secs
from aria_discogs_kaggle_census import values,ChunkStream
from aria_source_index import digest,read,require
SCHEMA="""
CREATE TABLE dc_release(id INTEGER PRIMARY KEY,master_id INTEGER,main_release INTEGER NOT NULL,title TEXT NOT NULL,released TEXT,artist_ids TEXT NOT NULL,genres TEXT NOT NULL,styles TEXT NOT NULL);
CREATE TABLE dc_track(release_id INTEGER NOT NULL,kind INTEGER NOT NULL,ordinal INTEGER NOT NULL,position TEXT,title TEXT NOT NULL,duration_seconds INTEGER,artist_id INTEGER,credit_scope TEXT NOT NULL,rejected_duration TEXT,PRIMARY KEY(release_id,kind,ordinal)) WITHOUT ROWID;
CREATE TABLE dc_artist(id INTEGER PRIMARY KEY,name TEXT);
CREATE TABLE dc_artist_bridge(id INTEGER PRIMARY KEY,mbid BLOB NOT NULL);
CREATE TABLE dc_candidate(artist_id INTEGER NOT NULL,title_key TEXT NOT NULL,display_title TEXT NOT NULL,representative_release INTEGER NOT NULL,representative_position TEXT NOT NULL,representative_rank INTEGER NOT NULL,occurrences INTEGER NOT NULL,min_duration INTEGER,max_duration INTEGER,PRIMARY KEY(artist_id,title_key)) WITHOUT ROWID;
"""
UPSERT="""
INSERT INTO dc_candidate VALUES(?,?,?,?,?,?,1,?,?)
ON CONFLICT(artist_id,title_key) DO UPDATE SET
 display_title=CASE WHEN excluded.representative_rank<dc_candidate.representative_rank THEN excluded.display_title ELSE dc_candidate.display_title END,
 representative_release=CASE WHEN excluded.representative_rank<dc_candidate.representative_rank THEN excluded.representative_release ELSE dc_candidate.representative_release END,
 representative_position=CASE WHEN excluded.representative_rank<dc_candidate.representative_rank THEN excluded.representative_position ELSE dc_candidate.representative_position END,
 representative_rank=MIN(excluded.representative_rank,dc_candidate.representative_rank),
 occurrences=dc_candidate.occurrences+1,
 min_duration=CASE WHEN dc_candidate.min_duration IS NULL THEN excluded.min_duration WHEN excluded.min_duration IS NULL THEN dc_candidate.min_duration ELSE MIN(dc_candidate.min_duration,excluded.min_duration) END,
 max_duration=CASE WHEN dc_candidate.max_duration IS NULL THEN excluded.max_duration WHEN excluded.max_duration IS NULL THEN dc_candidate.max_duration ELSE MAX(dc_candidate.max_duration,excluded.max_duration) END
"""
def optint(v):
    if not isinstance(v,str) or not v.isascii() or not v.isdigit():return None
    digits=v.lstrip("0")
    if not digits or len(digits)>19:return None
    n=int(digits)
    return n if n<=2**63-1 else None
def duration_metadata(raw):
    """Reject malformed/implausible duration, preserving its source text.
    Bound seconds before SQLite binding and never use invalid duration as match evidence."""
    if not raw:return None,None
    if len(raw)>24 or not raw.isascii():return None,raw
    parts=raw.split(":")
    if len(parts) not in (2,3) or not all(p.isdigit() for p in parts):return None,raw
    if any(int(p)>=60 for p in parts[1:]):return None,raw
    seconds=duration_secs(raw)
    return (seconds,None) if seconds is not None and seconds<=7*24*3600 else (None,raw)
def j(v):return json.dumps(v,ensure_ascii=False,separators=(",",":"))
def prepare_row(row):
    rid=optint(row.get("releases_release_id","") or row.get("release_id",""))
    require(rid is not None and rid<10**13,"invalid release ID or candidate rank overflow")
    master=optint(row.get("releases_release_master_id",""))
    main=row.get("releases_release_master_id_is_main_release","").lower()=="true"
    raw_ids=values(row.get("artists_artist_id",""))
    parsed_ids=[optint(v) for v in raw_ids]
    ids=sorted({v for v in parsed_ids if v is not None})
    names=values(row.get("artists_artist_name",""))
    genres=values(row.get("release_genres_genre",""));styles=values(row.get("release_styles_style",""))
    release=(rid,master,int(main),row.get("releases_release_title",""),row.get("releases_release_released",""),j(ids),j(genres),j(styles))
    artist=ids[0] if (len(ids)==1 and None not in parsed_ids and ids[0] not in {194,355,118760} and
        not any(folded(n) in {"various","various artists","unknown artist","no artist","unknown"} for n in names)) else None
    nonmusic=any(g.casefold()=="non-music" for g in genres)
    artist_row=(artist,names[0] if names else None) if artist is not None else None
    tracks=[];candidates=[]
    for kind,prefix in ((0,"tracklist"),(1,"sub_tracks")):
        titles=values(row.get(prefix+"_track_title",""));positions=values(row.get(prefix+"_track_position",""));durations=values(row.get(prefix+"_track_duration",""))
        aligned=len(titles)==len(positions)
        aligned_duration=len(titles)==len(durations)
        for ordinal,title in enumerate(titles):
            pos=positions[ordinal] if aligned and positions[ordinal].strip() else None
            duration,rejected_duration=duration_metadata(durations[ordinal]) if aligned_duration else (None,None)
            scope="single_artist_flattened" if artist is not None and pos is not None else "ambiguous_flattened_credit"
            tracks.append((rid,kind,ordinal,pos,title,duration,artist if scope=="single_artist_flattened" else None,scope,rejected_duration))
            key=folded(title)
            if nonmusic or artist is None or not pos or not key:continue
            # Main master/standalone edition preferred. Distinct versions not
            # manufactured from duration variation alone; retain min/max.
            rank=(0 if main or master is None else 1)*10**15+rid*100000+ordinal
            candidates.append((artist,key,title,rid,pos,rank,duration,duration))
    return release,tracks,candidates,artist_row
def scan(stream,db):
    csv.field_size_limit(32*1024*1024)
    r=csv.DictReader(stream)
    require(set(r.fieldnames or ())>={"releases_release_id","tracklist_track_title","tracklist_track_position","artists_artist_id","release_genres_genre","release_styles_style"},"unexpected CSV schema")
    rs=[];ts=[];cs=[];arts=[];n=0;track_count=0
    def flush():
        db.executemany("INSERT INTO dc_release VALUES(?,?,?,?,?,?,?,?)",rs)
        db.executemany("INSERT INTO dc_track VALUES(?,?,?,?,?,?,?,?,?)",ts)
        db.executemany("INSERT OR IGNORE INTO dc_artist VALUES(?,?)",arts)
        db.executemany(UPSERT,cs)
        rs.clear();ts.clear();cs.clear();arts.clear()
    for row in r:
        require(None not in row,"malformed CSV row")
        release,track,candidate,artist=prepare_row(row)
        rs.append(release);ts.extend(track);cs.extend(candidate)
        if artist is not None:arts.append(artist)
        n+=1;track_count+=len(track)
        if len(rs)>=4000:flush()
        if n%100000==0:db.commit();print("ARIA_DISCOGS_NATIVE_PROGRESS",n,track_count,flush=True)
    flush();db.commit()
    return n,track_count
def main():
    p=argparse.ArgumentParser()
    for k in ("base","base-manifest","database","manifest"):p.add_argument("--"+k,type=Path,required=True)
    p.add_argument("--csv-sha",required=True);p.add_argument("--csv-bytes",type=int,required=True)
    a=p.parse_args();m=read(a.base_manifest)
    require(m["scope"]=="expanded_unified_offline_candidate_not_production" and digest(a.base)==m["database_sha256"],"identity base")
    require(not a.database.exists(),"output exists")
    def chunks():
        while data:=sys.stdin.buffer.read(1024*1024):yield data
    stream=ChunkStream(chunks())
    with sqlite3.connect(a.database) as db:
        db.execute("PRAGMA journal_mode=OFF");db.execute("PRAGMA synchronous=OFF");db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-524288")
        db.executescript(SCHEMA)
        with io.TextIOWrapper(io.BufferedReader(stream),encoding="utf-8-sig",newline="") as f:n,tracks=scan(f,db)
        require(stream.bytes==a.csv_bytes and stream.sha.hexdigest()==a.csv_sha,"mirror changed or incomplete")
        require(n==19658112 and tracks==175140296+7609584,"census accounting changed")
        db.execute("ATTACH DATABASE ? AS base",(a.base.resolve().as_uri()+"?mode=ro&immutable=1",))
        # Only previously proven unambiguous Discogs artist external IDs.
        for ext,mbid in db.execute("""SELECT external_id,MIN(mbid) FROM base.usable_edge
          WHERE source='discogs' AND kind='artist' AND external_id!='' GROUP BY external_id HAVING COUNT(DISTINCT mbid)=1"""):
            aid=optint(ext)
            if aid is not None:db.execute("INSERT OR IGNORE INTO dc_artist_bridge VALUES(?,?)",(aid,mbid))
        db.commit()
        q={
           "source_release_rows":"SELECT COUNT(*) FROM dc_release",
           "source_track_title_occurrences":"SELECT COUNT(*) FROM dc_track",
           "source_main_title_occurrences":"SELECT COUNT(*) FROM dc_track WHERE kind=0",
           "source_subtitle_occurrences":"SELECT COUNT(*) FROM dc_track WHERE kind=1",
           "conservative_artist_title_candidates":"SELECT COUNT(*) FROM dc_candidate",
           "candidates_with_multiple_occurrences":"SELECT COUNT(*) FROM dc_candidate WHERE occurrences>1",
           "candidates_with_duration_variation":"SELECT COUNT(*) FROM dc_candidate WHERE max_duration-min_duration>2",
           "candidate_distinct_artist_ids":"SELECT COUNT(DISTINCT artist_id) FROM dc_candidate",
           "candidate_keys_with_exact_mb_artist_bridge":"SELECT COUNT(*) FROM dc_candidate c JOIN dc_artist_bridge b ON b.id=c.artist_id",
           "bridged_distinct_artist_ids":"SELECT COUNT(DISTINCT c.artist_id) FROM dc_candidate c JOIN dc_artist_bridge b ON b.id=c.artist_id",
           "ambiguous_track_credit_occurrences":"SELECT COUNT(*) FROM dc_track WHERE credit_scope='ambiguous_flattened_credit'",
           "rejected_aligned_duration_occurrences":"SELECT COUNT(*) FROM dc_track WHERE rejected_duration IS NOT NULL"
        }
        counts={k:db.execute(v).fetchone()[0] for k,v in q.items()}
        require(counts["source_release_rows"]==n and counts["source_track_title_occurrences"]==tracks,"database accounting")
        require(db.execute("PRAGMA main.quick_check").fetchone()==("ok",),"database integrity")
    doc={"schema":1,"scope":"discogs_native_cc0_source_candidate_not_recording_identity","dataset":"ofurkancoban/discogs-data-dumps-december-2026","csv_sha256":a.csv_sha,"csv_bytes":a.csv_bytes,"base_database_sha256":m["database_sha256"],"counts":counts,"database_sha256":digest(a.database),"attribution":"Discogs community, CC0 textual metadata; independently published December 2026 CSV mirror","limitations":["Source title occurrences retained by native release and ordinal, not fabricated recording IDs","Artist/title candidates are conservative normalized keys, not unique recordings; duration variation retained, not counted as distinct","Flattened CSV cannot resolve multiartist/unaligned track credit; no credit inferred for ambiguous rows; no playback/genre grants","Malformed or implausible aligned durations are preserved as source strings, with null numeric duration; no title occurrence discarded","Existing MusicBrainz artist links are exact identity only, not track matches"]}
    a.manifest.write_text(json.dumps(doc,sort_keys=True)+"\n");print("ARIA_DISCOGS_NATIVE_COUNTS",json.dumps(counts,sort_keys=True))
if __name__=="__main__":main()
