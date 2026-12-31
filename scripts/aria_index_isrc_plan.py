#!/usr/bin/env python3
"""Offline ISRC query plan, no provider availability claim or network calls.
Retain locally unique codes; global snapshot uniqueness must be audited before
promotion. Round-robin genre routes, one preferred code/recording, no total cap."""
import argparse,json,sqlite3
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,read,require
def plan(db,out):
    db.executescript("""
    CREATE TEMP TABLE unique_code(code TEXT PRIMARY KEY,recording INTEGER NOT NULL) WITHOUT ROWID;
    INSERT INTO unique_code SELECT isrc,MIN(recording) FROM full_isrc GROUP BY isrc HAVING COUNT(*)=1;
    CREATE INDEX unique_code_recording ON unique_code(recording,code);
    CREATE TEMP TABLE pending(recording INTEGER PRIMARY KEY,code TEXT NOT NULL);
    INSERT INTO pending SELECT u.recording,MIN(u.code) FROM unique_code u JOIN full_recording r ON r.id=u.recording
     WHERE NOT EXISTS(SELECT 1 FROM verified_provider p WHERE p.kind='recording' AND p.storefront='br' AND p.mbid=r.mbid)
     GROUP BY u.recording;
    CREATE TEMP TABLE genre_size(genre INTEGER PRIMARY KEY,n INTEGER NOT NULL);
    INSERT INTO genre_size SELECT genre,COUNT(*) FROM full_recording_genre GROUP BY genre;
    CREATE TEMP TABLE nominated(recording INTEGER PRIMARY KEY,genre INTEGER NOT NULL,priority INTEGER NOT NULL,rarity INTEGER NOT NULL);
    INSERT INTO nominated WITH choices AS (
     SELECT f.recording,f.genre,s.n,CASE lower(g.tag) WHEN 'v-pop' THEN 0 WHEN 'technical death metal' THEN 0 WHEN 'progressive death metal' THEN 0 WHEN 'djent' THEN 0 WHEN 'melodic death metal' THEN 0 WHEN 'vocal jazz' THEN 0 WHEN 'progressive metal' THEN 0 WHEN 'death metal' THEN 0 WHEN 'thrash metal' THEN 0 ELSE 1 END AS p
     FROM full_recording_genre f JOIN pending x ON x.recording=f.recording JOIN genre_size s ON s.genre=f.genre JOIN full_genre g ON g.id=f.genre
    ), ranked AS (
      SELECT *,ROW_NUMBER() OVER(PARTITION BY recording ORDER BY p,n,genre) AS pick FROM choices
    ) SELECT recording,genre,p,n FROM ranked WHERE pick=1;
    """)
    stats={
       "recordings_with_any_isrc":db.execute("SELECT COUNT(DISTINCT recording) FROM full_isrc").fetchone()[0],
       "distinct_local_isrc_codes":db.execute("SELECT COUNT(DISTINCT isrc) FROM full_isrc").fetchone()[0],
       "locally_unique_codes":db.execute("SELECT COUNT(*) FROM unique_code").fetchone()[0],
       "locally_ambiguous_codes":db.execute("SELECT COUNT(DISTINCT isrc) FROM full_isrc").fetchone()[0]-db.execute("SELECT COUNT(*) FROM unique_code").fetchone()[0],
       "recordings_with_locally_unique_code":db.execute("SELECT COUNT(DISTINCT recording) FROM unique_code").fetchone()[0],
       "pending_recordings":db.execute("SELECT COUNT(*) FROM pending").fetchone()[0],
       "planned_recordings":db.execute("SELECT COUNT(*) FROM nominated").fetchone()[0],
       "planned_routes":db.execute("SELECT COUNT(DISTINCT genre) FROM nominated").fetchone()[0]
    }
    rows=db.execute("""WITH ranked AS (
       SELECT n.*,ROW_NUMBER() OVER(PARTITION BY genre ORDER BY recording) AS pos FROM nominated n
    )
    SELECT r.mbid,p.code,r.title,c.name,r.duration_ms,g.mbid,g.tag,a.mbid,
       (SELECT MIN(v.apple_id) FROM verified_provider v WHERE v.kind='artist' AND v.storefront='br' AND v.mbid=a.mbid),
       (SELECT COUNT(*) FROM unique_code u WHERE u.recording=r.id)
    FROM ranked n JOIN pending p ON p.recording=n.recording JOIN full_recording r ON r.id=n.recording JOIN full_credit c ON c.id=r.credit_id
    JOIN full_genre g ON g.id=n.genre LEFT JOIN full_credit_artist ca ON ca.credit=c.id AND ca.position=0 LEFT JOIN full_artist a ON a.id=ca.artist
    ORDER BY pos,n.priority,n.rarity,n.genre,n.recording""")
    total=0
    with out.open("w",encoding="utf-8") as file:
        for mbid,code,title,credit,duration,genre,tag,artist,apple_artist,alternate_count in rows:
            file.write(json.dumps({"mbid":str(UUID(bytes=mbid)),"isrc":code,"title":title,"credit":credit,"duration_ms":duration,"route_mbid":str(UUID(bytes=genre)),"route":tag,"lead_artist_mbid":str(UUID(bytes=artist)) if artist else None,"expected_apple_artist_id":apple_artist,"unique_code_count":alternate_count},ensure_ascii=False,separators=(",",":"))+"\n")
            total+=1
    require(total==stats["planned_recordings"]==stats["pending_recordings"],"unplanned recording")
    return stats
def main():
    p=argparse.ArgumentParser()
    for k in ("database","manifest","output","summary"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args();m=read(a.manifest)
    require(m["scope"]=="expanded_unified_offline_candidate_not_production" and digest(a.database)==m["database_sha256"],"invalid catalog")
    with sqlite3.connect(a.database.resolve().as_uri()+"?mode=ro&immutable=1",uri=True) as db:
        db.execute("PRAGMA temp_store=FILE")
        stats=plan(db,a.output)
    summary={"schema":1,"scope":"locally_unique_isrc_provider_query_plan_not_verified_availability","coverage":stats,"snapshot":m["snapshot"],"source_database_sha256":m["database_sha256"],"plan_sha256":digest(a.output),"limitations":["Local selected-corpus uniqueness only; global source collision audit required before promotion","One preferred code per recording; alternative codes retained in original DB","No query to provider, absence or playback claim"]}
    a.summary.write_text(json.dumps(summary,sort_keys=True)+"\n");print("ARIA_ISRC_PLAN",json.dumps(stats,sort_keys=True))
if __name__=="__main__":main()
