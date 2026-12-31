#!/usr/bin/env python3
"""Infer artist styles from independently classified solo nonvideo recordings across
full MusicBrainz. Negative evidence and previous quarantine take precedence.
Never infer a recording's genre from its artist."""
import argparse,json,sqlite3
from pathlib import Path
from aria_source_index import digest,read,require
SCHEMA="""
CREATE TABLE global_artist_genre_inference(
 artist_id INTEGER NOT NULL,artist_mbid BLOB NOT NULL,genre_id INTEGER NOT NULL,genre_mbid BLOB NOT NULL,tag TEXT NOT NULL,
 support INTEGER NOT NULL,classified_recordings INTEGER NOT NULL,direct_support INTEGER NOT NULL,confirmed_support INTEGER NOT NULL,
 signed_support INTEGER NOT NULL,agreement_bp INTEGER NOT NULL,rank INTEGER NOT NULL,classification TEXT NOT NULL,
 artist_direct_votes INTEGER NOT NULL,disposition TEXT NOT NULL,PRIMARY KEY(artist_id,genre_id)
) WITHOUT ROWID;
CREATE INDEX global_artist_genre_route ON global_artist_genre_inference(genre_id,disposition,classification,support DESC,agreement_bp DESC,artist_id);
"""
def project(db):
    db.executescript(SCHEMA+"""
    CREATE TEMP TABLE candidate_recording_genre(recording INTEGER NOT NULL,genre INTEGER NOT NULL,direct INTEGER NOT NULL,confirmed INTEGER NOT NULL,PRIMARY KEY(recording,genre)) WITHOUT ROWID;
    INSERT INTO candidate_recording_genre SELECT entity_id,genre,1,0 FROM base.global_direct_genre WHERE entity='recording' AND votes>0;
    INSERT INTO candidate_recording_genre SELECT recording,genre,0,1 FROM base.full_recording_genre WHERE 1
    ON CONFLICT(recording,genre) DO UPDATE SET confirmed=1;
    DELETE FROM candidate_recording_genre WHERE EXISTS(SELECT 1 FROM base.global_direct_genre n WHERE n.entity='recording' AND n.entity_id=candidate_recording_genre.recording AND n.genre=candidate_recording_genre.genre AND n.votes<0)
      OR EXISTS(SELECT 1 FROM base.full_genre_quarantine q WHERE q.recording=candidate_recording_genre.recording AND q.genre=candidate_recording_genre.genre);
    CREATE TEMP TABLE solo_evidence(artist INTEGER NOT NULL,recording INTEGER NOT NULL,genre INTEGER NOT NULL,direct INTEGER NOT NULL,confirmed INTEGER NOT NULL,signed INTEGER NOT NULL,PRIMARY KEY(artist,recording,genre)) WITHOUT ROWID;
    INSERT INTO solo_evidence
    SELECT ca.artist,e.recording,e.genre,e.direct,e.confirmed,CASE WHEN s.recording IS NOT NULL THEN 1 ELSE 0 END
    FROM candidate_recording_genre e JOIN base.disc_recording r ON r.id=e.recording AND r.is_video=0
    JOIN base.disc_credit c ON c.id=r.credit_id AND c.expected_artists=1
    JOIN base.disc_credit_artist ca ON ca.credit=c.id AND ca.position=0
    JOIN base.disc_artist a ON a.id=ca.artist JOIN base.full_genre g ON g.id=e.genre
    LEFT JOIN base.signed_recording_genre s ON s.recording=r.mbid AND s.genre=g.mbid
    WHERE lower(trim(a.name)) NOT IN ('various artists','various','vários artistas','[unknown]','[no artist]','[traditional]','[anonymous]','unknown artist');
    CREATE TEMP TABLE artist_sample(artist INTEGER PRIMARY KEY,n INTEGER NOT NULL);
    INSERT INTO artist_sample SELECT artist,COUNT(DISTINCT recording) FROM solo_evidence GROUP BY artist;
    CREATE TEMP TABLE artist_support(artist INTEGER,genre INTEGER,n INTEGER,direct INTEGER,confirmed INTEGER,signed INTEGER,PRIMARY KEY(artist,genre)) WITHOUT ROWID;
    INSERT INTO artist_support SELECT artist,genre,COUNT(*),SUM(direct),SUM(confirmed),SUM(signed) FROM solo_evidence GROUP BY artist,genre;
    INSERT INTO global_artist_genre_inference
    WITH ranked AS (
      SELECT e.*,p.n AS sample,(e.n*10000)/p.n AS agreement,DENSE_RANK() OVER(PARTITION BY e.artist ORDER BY e.n DESC) AS rank
      FROM artist_support e JOIN artist_sample p ON p.artist=e.artist
    )
    SELECT q.artist,a.mbid,q.genre,g.mbid,g.tag,q.n,q.sample,q.direct,q.confirmed,q.signed,q.agreement,q.rank,
      CASE WHEN q.agreement>=6000 AND(q.n>=3 OR q.signed>=2) THEN 'predominant_inferred' ELSE 'secondary_inferred' END,
      COALESCE(v.votes,0),
      CASE WHEN v.votes<0 THEN 'quarantine_negative_artist_vote' WHEN v.votes>0 THEN 'corroborates_direct_artist_vote' ELSE 'candidate_new_artist_style' END
    FROM ranked q JOIN base.disc_artist a ON a.id=q.artist JOIN base.full_genre g ON g.id=q.genre
    LEFT JOIN base.global_direct_genre v ON v.entity='artist' AND v.entity_id=q.artist AND v.genre=q.genre
    WHERE (q.agreement>=6000 AND(q.n>=3 OR q.signed>=2)) OR (q.n>=3 AND q.agreement>=2000);
    """)
    q={
      "solo_classified_recordings":"SELECT COUNT(DISTINCT recording) FROM solo_evidence",
      "solo_classified_artists":"SELECT COUNT(*) FROM artist_sample",
      "solo_evidence_pairs":"SELECT COUNT(*) FROM solo_evidence",
      "prior_inference_pairs":"SELECT COUNT(*) FROM base.inferred_artist_genre",
      "inference_pairs":"SELECT COUNT(*) FROM global_artist_genre_inference",
      "inference_artists":"SELECT COUNT(DISTINCT artist_id) FROM global_artist_genre_inference",
      "predominant_pairs_nonconflicting":"SELECT COUNT(*) FROM global_artist_genre_inference WHERE classification='predominant_inferred' AND disposition!='quarantine_negative_artist_vote'",
      "secondary_pairs_nonconflicting":"SELECT COUNT(*) FROM global_artist_genre_inference WHERE classification='secondary_inferred' AND disposition!='quarantine_negative_artist_vote'",
      "negative_artist_vote_conflicts":"SELECT COUNT(*) FROM global_artist_genre_inference WHERE disposition='quarantine_negative_artist_vote'",
      "corroborates_direct_artist_vote":"SELECT COUNT(*) FROM global_artist_genre_inference WHERE disposition='corroborates_direct_artist_vote'",
      "new_artist_style_candidates":"SELECT COUNT(*) FROM global_artist_genre_inference WHERE disposition='candidate_new_artist_style'",
      "artist_style_candidates_without_any_direct_artist_genre":"SELECT COUNT(DISTINCT i.artist_id) FROM global_artist_genre_inference i WHERE i.disposition='candidate_new_artist_style' AND NOT EXISTS(SELECT 1 FROM base.global_direct_genre g WHERE g.entity='artist' AND g.entity_id=i.artist_id AND g.votes>0)",
      "new_pairs_vs_previous_inference":"SELECT COUNT(*) FROM global_artist_genre_inference i LEFT JOIN base.inferred_artist_genre p ON p.artist_id=i.artist_id AND p.genre_id=i.genre_id WHERE p.artist_id IS NULL AND i.disposition!='quarantine_negative_artist_vote'",
      "prior_pairs_no_longer_nonconflicting":"SELECT COUNT(*) FROM base.inferred_artist_genre p LEFT JOIN global_artist_genre_inference i ON p.artist_id=i.artist_id AND p.genre_id=i.genre_id AND i.disposition!='quarantine_negative_artist_vote' WHERE i.artist_id IS NULL"
    }
    counts={k:db.execute(v).fetchone()[0] for k,v in q.items()}
    require(counts["inference_pairs"]==counts["negative_artist_vote_conflicts"]+counts["corroborates_direct_artist_vote"]+counts["new_artist_style_candidates"],"inference dispositions")
    require(counts["inference_pairs"]==counts["negative_artist_vote_conflicts"]+counts["predominant_pairs_nonconflicting"]+counts["secondary_pairs_nonconflicting"],"inference classes")
    return counts
def main():
    p=argparse.ArgumentParser()
    for k in ("base","base-manifest","output","summary"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args();m=read(a.base_manifest)
    require(m["scope"]=="global_musicbrainz_unified_candidate_not_production" and digest(a.base)==m["database_sha256"],"base provenance")
    require(not a.output.exists(),"output exists")
    with sqlite3.connect(a.output) as db:
        db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-262144")
        db.execute("ATTACH DATABASE ? AS base",(a.base.resolve().as_uri()+"?mode=ro&immutable=1",))
        stats=project(db);require(stats["inference_artists"]>0,"empty inference")
        controls=[dict(artist=n,tag=t,support=s,sample=c,agreement_bp=b,classification=k,disposition=d) for n,t,s,c,b,k,d in db.execute("SELECT a.name,i.tag,i.support,i.classified_recordings,i.agreement_bp,i.classification,i.disposition FROM global_artist_genre_inference i JOIN base.disc_artist a ON a.id=i.artist_id WHERE lower(a.name) IN ('caligula''s horse','caligula horse','metallica','haken','opeth','death','kylie minogue','frank sinatra') AND i.classification='predominant_inferred' ORDER BY a.name,i.support DESC,i.tag")]
        routes=[dict(tag=t,classification=c,disposition=d,artists=n) for t,c,d,n in db.execute("SELECT tag,classification,disposition,COUNT(*) FROM global_artist_genre_inference GROUP BY tag,classification,disposition ORDER BY tag,classification,disposition")]
        db.commit();require(db.execute("PRAGMA main.quick_check").fetchone()==("ok",),"integrity")
    doc={"scope":"global_artist_genre_inference_review_not_recording_genre_grants","base_sha256":m["database_sha256"],"snapshot":m["snapshot"],"database_sha256":digest(a.output),"counts":stats,"controls":controls,"routes":routes,"policy":{"solo_nonvideo":True,"predominant_minimum_support":3,"alternate_minimum_signed":2,"predominant_minimum_agreement_bp":6000,"secondary_minimum_support":3,"secondary_minimum_agreement_bp":2000,"denominator":"distinct independently classified solo recordings","negative_artist_vote":"quarantine","negative_recording_vote":"exclude","no_artist_to_track_inheritance":True}}
    a.summary.write_text(json.dumps(doc,sort_keys=True,ensure_ascii=False)+"\n")
    print("ARIA_GLOBAL_ARTIST_INFERENCE_COUNTS",json.dumps(stats,sort_keys=True),flush=True)
    print("ARIA_GLOBAL_ARTIST_INFERENCE_CONTROLS",json.dumps(controls,ensure_ascii=False),flush=True)
if __name__=="__main__":main()
