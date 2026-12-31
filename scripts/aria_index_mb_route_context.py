#!/usr/bin/env python3
"""Materialize related discography routes separately from true recording genres.
A track in a tagged release or by an artist of a style is contextual discovery,
not proof that the recording itself is that style."""
import argparse,collections,json,sqlite3
from pathlib import Path
from aria_source_index import digest,read,require
SCHEMA="""
CREATE TABLE route_recording_context(
 route TEXT NOT NULL,recording INTEGER NOT NULL,tagged_official_groups INTEGER NOT NULL DEFAULT 0,
 solo_artist INTEGER,artist_evidence TEXT,artist_votes INTEGER,artist_support INTEGER,artist_sample INTEGER,
 existing_recording_membership INTEGER NOT NULL DEFAULT 0,
 PRIMARY KEY(route,recording)
) WITHOUT ROWID;
"""
def project(db):
    db.executescript(SCHEMA+"""
    CREATE TEMP TABLE genre_route(route TEXT PRIMARY KEY,genre INTEGER UNIQUE NOT NULL) WITHOUT ROWID;
    INSERT INTO genre_route SELECT r.id,g.id FROM bank.route r JOIN base.full_genre g ON g.mbid=r.genre_mbid;
    CREATE TEMP TABLE excluded_recording(recording INTEGER PRIMARY KEY);
    INSERT INTO excluded_recording
      SELECT DISTINCT g.entity_id FROM base.global_direct_genre g JOIN base.full_genre t ON t.id=g.genre
      WHERE g.entity='recording' AND g.votes>0 AND lower(t.tag) IN ('non-music','spoken word');
    INSERT INTO route_recording_context(route,recording,tagged_official_groups)
      SELECT g.route,x.recording,COUNT(*)
      FROM bank.route_release_group g CROSS JOIN base.disc_group_recording x ON x.release_group=g.release_group
      JOIN base.disc_recording r ON r.id=x.recording AND r.is_video=0
      JOIN genre_route t ON t.route=g.route
      WHERE NOT EXISTS(SELECT 1 FROM excluded_recording e WHERE e.recording=x.recording)
        AND NOT EXISTS(SELECT 1 FROM base.global_direct_genre n WHERE n.entity='recording' AND n.entity_id=x.recording AND n.genre=t.genre AND n.votes<0)
        AND NOT EXISTS(SELECT 1 FROM base.full_genre_quarantine q WHERE q.recording=x.recording AND q.genre=t.genre)
      GROUP BY g.route,x.recording;
    """)
    db.commit()
    print("ARIA_MB_RELEASE_CONTEXT_STAGE",db.execute("SELECT COUNT(*) FROM route_recording_context").fetchone()[0],flush=True)
    db.executescript("""
    INSERT INTO route_recording_context(route,recording,solo_artist,artist_evidence,artist_votes,artist_support,artist_sample)
      SELECT a.route,r.id,a.artist,
        CASE WHEN a.direct_votes>0 THEN 'artist_direct_positive' ELSE 'artist_predominant_inferred' END,
        a.direct_votes,a.inference_support,a.inference_sample
      FROM bank.route_artist a
      CROSS JOIN base.disc_credit_artist ca ON ca.artist=a.artist AND ca.position=0
      JOIN base.disc_credit c ON c.id=ca.credit AND c.expected_artists=1
      CROSS JOIN base.disc_recording r ON r.credit_id=c.id AND r.is_video=0
      JOIN base.disc_artist artist ON artist.id=a.artist
      JOIN genre_route t ON t.route=a.route
      WHERE (a.direct_votes>0 OR a.inference_class='predominant_inferred')
        AND lower(trim(artist.name)) NOT IN ('various artists','various','vários artistas','[unknown]','[no artist]','[traditional]','[anonymous]','unknown artist')
        AND NOT EXISTS(SELECT 1 FROM excluded_recording e WHERE e.recording=r.id)
        AND NOT EXISTS(SELECT 1 FROM base.global_direct_genre n WHERE n.entity='recording' AND n.entity_id=r.id AND n.genre=t.genre AND n.votes<0)
        AND NOT EXISTS(SELECT 1 FROM base.full_genre_quarantine q WHERE q.recording=r.id AND q.genre=t.genre)
      ON CONFLICT(route,recording) DO UPDATE SET solo_artist=excluded.solo_artist,artist_evidence=excluded.artist_evidence,
           artist_votes=excluded.artist_votes,artist_support=excluded.artist_support,artist_sample=excluded.artist_sample;
    UPDATE route_recording_context AS c SET existing_recording_membership=1
      WHERE EXISTS(SELECT 1 FROM bank.route_recording r WHERE r.route=c.route AND r.recording=c.recording);
    """)
    db.commit()
    q={
      "routes":"SELECT COUNT(DISTINCT route) FROM route_recording_context",
      "context_pairs":"SELECT COUNT(*) FROM route_recording_context",
      "distinct_context_recordings":"SELECT COUNT(DISTINCT recording) FROM route_recording_context",
      "tagged_release_context_pairs":"SELECT COUNT(*) FROM route_recording_context WHERE tagged_official_groups>0",
      "direct_artist_context_pairs":"SELECT COUNT(*) FROM route_recording_context WHERE artist_evidence='artist_direct_positive'",
      "predominant_artist_context_pairs":"SELECT COUNT(*) FROM route_recording_context WHERE artist_evidence='artist_predominant_inferred'",
      "both_release_and_artist_context_pairs":"SELECT COUNT(*) FROM route_recording_context WHERE tagged_official_groups>0 AND solo_artist IS NOT NULL",
      "already_direct_recording_pairs":"SELECT COUNT(*) FROM route_recording_context WHERE existing_recording_membership=1",
      "context_only_pairs":"SELECT COUNT(*) FROM route_recording_context WHERE existing_recording_membership=0",
      "context_only_distinct_recordings":"SELECT COUNT(DISTINCT recording) FROM route_recording_context WHERE existing_recording_membership=0",
      "excluded_nonmusic_or_spoken_word_recordings":"SELECT COUNT(*) FROM excluded_recording",
      "video_context_pairs":"SELECT COUNT(*) FROM route_recording_context c JOIN base.disc_recording r ON r.id=c.recording WHERE r.is_video!=0",
      "negative_context_pairs":"SELECT COUNT(*) FROM route_recording_context c JOIN genre_route t ON t.route=c.route JOIN base.global_direct_genre n ON n.entity='recording' AND n.entity_id=c.recording AND n.genre=t.genre AND n.votes<0",
      "quarantined_context_pairs":"SELECT COUNT(*) FROM route_recording_context c JOIN genre_route t ON t.route=c.route JOIN base.full_genre_quarantine q ON q.recording=c.recording AND q.genre=t.genre",
      "excluded_context_pairs":"SELECT COUNT(*) FROM route_recording_context c JOIN excluded_recording e ON e.recording=c.recording",
      "new_recording_genre_grants":"SELECT 0"
    }
    counts={k:db.execute(v).fetchone()[0] for k,v in q.items()}
    require(counts["context_pairs"]==counts["already_direct_recording_pairs"]+counts["context_only_pairs"],"context accounting")
    require(not any(counts[k] for k in ("video_context_pairs","negative_context_pairs","quarantined_context_pairs","excluded_context_pairs")),"invalid context")
    details=[dict(route=r,context_pairs=n,context_only=o,tagged_groups=g,direct_artist=a,predominant_artist=i,already_direct=d) for r,n,o,g,a,i,d in db.execute("""
      SELECT route,COUNT(*),SUM(existing_recording_membership=0),SUM(tagged_official_groups>0),SUM(CASE WHEN artist_evidence='artist_direct_positive' THEN 1 ELSE 0 END),SUM(CASE WHEN artist_evidence='artist_predominant_inferred' THEN 1 ELSE 0 END),SUM(existing_recording_membership)
      FROM route_recording_context GROUP BY route ORDER BY route
    """)]
    require(db.execute("PRAGMA main.quick_check").fetchone()==("ok",),"context integrity")
    return counts,details

def main():
    p=argparse.ArgumentParser()
    for k in ("base","base-manifest","bank","bank-manifest","database","manifest"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args();m=read(a.base_manifest);b=read(a.bank_manifest)
    require(m["scope"]=="global_musicbrainz_unified_candidate_not_production" and digest(a.base)==m["database_sha256"],"source provenance")
    require(b["scope"]=="catalog_route_membership_candidate_not_production" and digest(a.bank)==b["database_sha256"] and b["base_sha256"]==m["database_sha256"] and b["snapshot"]==m["snapshot"],"route provenance")
    require(not a.database.exists(),"output exists")
    with sqlite3.connect(a.database) as db:
        db.execute("PRAGMA journal_mode=OFF");db.execute("PRAGMA synchronous=OFF");db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-524288")
        for name,path in (("base",a.base),("bank",a.bank)):db.execute("ATTACH DATABASE ? AS "+name,(path.resolve().as_uri()+"?mode=ro&immutable=1",))
        counts,details=project(db)
        require(counts["distinct_context_recordings"]<=m["counts"]["non_video_recordings"],"recording accounting")
    doc=dict(scope="musicbrainz_release_and_artist_discography_context_not_recording_genre_grants",snapshot=m["snapshot"],base_sha256=m["database_sha256"],bank_sha256=b["database_sha256"],database_sha256=digest(a.database),counts=counts,routes=details,limitations=["Tagged release-group official membership and solo artist genre are related discovery context, not a recording genre","Only direct or predominant artist inference qualifies; secondary inference and multiartist credits do not qualify via artist","Excluded negative/quarantine/video/non-music/spoken-word recording evidence","Existing true recording-membership flag prevents duplicate display; no app or production deployment"])
    a.manifest.write_text(json.dumps(doc,ensure_ascii=False,sort_keys=True)+"\n")
    print("ARIA_MB_DISCOVERY_CONTEXT_COUNTS",json.dumps(counts,sort_keys=True),flush=True)
    print("ARIA_MB_DISCOVERY_CONTEXT_CONTROLS",json.dumps([r for r in details if r["route"] in {"progressive metal","technical death metal","death metal","djent","vocal jazz","v-pop","j-pop","k-pop"}],ensure_ascii=False),flush=True)
if __name__=="__main__":main()
