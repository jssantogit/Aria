#!/usr/bin/env python3
"""Artist genre inference from repeated independently classified recording credits.
No artist-to-recording grant. Solo credits only; exclude multi-artist ambiguity.
A score is agreement among classified recordings, not whole-catalog certainty."""
import argparse,json,sqlite3
from pathlib import Path
from aria_source_index import digest,read,require

SCHEMA="""
CREATE TABLE inferred_artist_genre(
 artist_id INTEGER NOT NULL,artist_mbid BLOB NOT NULL,genre_id INTEGER NOT NULL,genre_mbid BLOB NOT NULL,tag TEXT NOT NULL,
 support INTEGER NOT NULL,classified_recordings INTEGER NOT NULL,signed_support INTEGER NOT NULL,
 agreement_bp INTEGER NOT NULL,rank INTEGER NOT NULL,classification TEXT NOT NULL,
 PRIMARY KEY(artist_id,genre_id)
) WITHOUT ROWID;
CREATE INDEX inferred_artist_genre_rank ON inferred_artist_genre(genre_id,classification,support DESC,agreement_bp DESC,artist_id);
"""
def project(db):
    db.executescript(SCHEMA+"""
    CREATE TEMP TABLE solo_evidence(artist INTEGER NOT NULL,recording INTEGER NOT NULL,genre INTEGER NOT NULL,signed INTEGER NOT NULL,PRIMARY KEY(artist,recording,genre)) WITHOUT ROWID;
    INSERT INTO solo_evidence
    SELECT ca.artist,f.recording,f.genre,CASE WHEN s.recording IS NOT NULL THEN 1 ELSE 0 END
    FROM base.full_recording_genre f JOIN base.full_recording r ON r.id=f.recording
    JOIN base.full_credit c ON c.id=r.credit_id AND c.expected_artists=1
    JOIN base.full_credit_artist ca ON ca.credit=c.id AND ca.position=0
    JOIN base.full_artist a ON a.id=ca.artist
    JOIN base.full_genre g ON g.id=f.genre
    LEFT JOIN base.signed_recording_genre s ON s.recording=r.mbid AND s.genre=g.mbid
    WHERE lower(trim(a.name)) NOT IN ('various artists','various','vários artistas','[unknown]','[no artist]','[traditional]','[anonymous]','unknown artist')
      AND NOT EXISTS(SELECT 1 FROM base.full_genre_quarantine q WHERE q.genre=f.genre AND q.recording=f.recording);
    CREATE TEMP TABLE artist_sample(artist INTEGER PRIMARY KEY,n INTEGER NOT NULL);
    INSERT INTO artist_sample SELECT artist,COUNT(DISTINCT recording) FROM solo_evidence GROUP BY artist;
    CREATE TEMP TABLE artist_support(artist INTEGER,genre INTEGER,n INTEGER,signed INTEGER,PRIMARY KEY(artist,genre)) WITHOUT ROWID;
    INSERT INTO artist_support SELECT artist,genre,COUNT(*),SUM(signed) FROM solo_evidence GROUP BY artist,genre;
    INSERT INTO inferred_artist_genre
    WITH ranked AS (
     SELECT e.artist,e.genre,e.n,e.signed,p.n AS sample,
       (e.n*10000)/p.n AS agreement,
       DENSE_RANK() OVER(PARTITION BY e.artist ORDER BY e.n DESC) AS rank
     FROM artist_support e JOIN artist_sample p ON p.artist=e.artist
    )
    SELECT q.artist,a.mbid,q.genre,g.mbid,g.tag,q.n,q.sample,q.signed,q.agreement,q.rank,
       CASE WHEN q.agreement>=6000 AND (q.n>=3 OR q.signed>=2) THEN 'predominant_inferred'
            ELSE 'secondary_inferred' END
    FROM ranked q JOIN base.full_artist a ON a.id=q.artist JOIN base.full_genre g ON g.id=q.genre
    WHERE (q.agreement>=6000 AND (q.n>=3 OR q.signed>=2))
       OR (q.n>=3 AND q.agreement>=2000);
    """)
    return {
      "artists_with_inferred_genres":db.execute("SELECT COUNT(DISTINCT artist_id) FROM inferred_artist_genre").fetchone()[0],
      "predominant_artists":db.execute("SELECT COUNT(DISTINCT artist_id) FROM inferred_artist_genre WHERE classification='predominant_inferred'").fetchone()[0],
      "predominant_pairs":db.execute("SELECT COUNT(*) FROM inferred_artist_genre WHERE classification='predominant_inferred'").fetchone()[0],
      "secondary_pairs":db.execute("SELECT COUNT(*) FROM inferred_artist_genre WHERE classification='secondary_inferred'").fetchone()[0],
      "solo_classified_artists":db.execute("SELECT COUNT(*) FROM artist_sample").fetchone()[0],
      "solo_evidence_pairs":db.execute("SELECT COUNT(*) FROM solo_evidence").fetchone()[0]
    }
def main():
    p=argparse.ArgumentParser()
    for k in ("database","manifest","output","summary"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args();m=read(a.manifest)
    require(m["scope"] in {"expanded_unified_offline_candidate_not_production","expanded_unified_discographies_offline_candidate_not_production"} and digest(a.database)==m["database_sha256"],"invalid candidate")
    require(not a.output.exists(),"output exists")
    with sqlite3.connect(a.output) as db:
        db.execute("PRAGMA temp_store=FILE")
        db.execute("ATTACH DATABASE ? AS base",(a.database.resolve().as_uri()+"?mode=ro&immutable=1",))
        stats=project(db)
        require(stats["predominant_artists"]>0,"empty inferred artist table")
        db.commit()
        require(db.execute("PRAGMA main.quick_check").fetchone()==("ok",),"projection integrity")
        controls=[dict(name=n,tag=t,support=s,sample=c,agreement_bp=b,classification=k) for n,t,s,c,b,k in db.execute("SELECT a.name,i.tag,i.support,i.classified_recordings,i.agreement_bp,i.classification FROM inferred_artist_genre i JOIN base.full_artist a ON a.id=i.artist_id WHERE lower(a.name) IN ('caligula''s horse','caligula horse','metallica','haken','opeth','death','kylie minogue','frank sinatra') AND i.classification='predominant_inferred' ORDER BY a.name,i.support DESC,i.tag")]
    out=dict(schema=1,scope="artist_genre_inference_from_recording_evidence_not_recording_grants",database_sha256=digest(a.output),source_database_sha256=m["database_sha256"],snapshot=m["snapshot"],counts=stats,controls=controls,
       policy={"solo_credit_only":True,"predominant":{"minimum_support":3,"alternate_minimum_signed":2,"minimum_agreement_bp":6000},"secondary":{"minimum_support":3,"minimum_agreement_bp":2000},"minimum_agreement_denominator":"distinct classified solo recordings","multiple_genres_allowed":True,"no_inherited_recording_genres":True})
    a.summary.write_text(json.dumps(out,sort_keys=True)+"\n")
    print("ARIA_ARTIST_GENRE_INFERENCE",json.dumps(stats,sort_keys=True))
    print("ARIA_ARTIST_GENRE_CONTROLS",json.dumps(controls,sort_keys=True))
if __name__=="__main__":main()
