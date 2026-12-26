#!/usr/bin/env python3
"""Induction sidecar for owner-approved personal genre discovery.
Never rewrites direct claims or treats inferred genre as verified playback.
Only use direct/predominant source artist evidence for forward induction;
new reverse inference is not fed back into the same generation."""
import argparse,collections,json,sqlite3,tempfile
from pathlib import Path
from aria_source_index import digest,read,require
from aria_index_static_projection import NEEDED,selected

SCHEMA="""
CREATE TABLE result.induced_recording(route TEXT NOT NULL,recording INTEGER NOT NULL,recording_mbid BLOB NOT NULL,artist INTEGER NOT NULL,artist_mbid BLOB NOT NULL,evidence TEXT NOT NULL,artist_votes INTEGER,artist_support INTEGER,artist_sample INTEGER,PRIMARY KEY(route,recording)) WITHOUT ROWID;
CREATE TABLE result.induced_group(route TEXT NOT NULL,release_group INTEGER NOT NULL,release_group_mbid BLOB NOT NULL,artist INTEGER NOT NULL,artist_mbid BLOB NOT NULL,evidence TEXT NOT NULL,artist_votes INTEGER,artist_support INTEGER,artist_sample INTEGER,PRIMARY KEY(route,release_group)) WITHOUT ROWID;
CREATE TABLE result.induced_artist(route TEXT NOT NULL,artist INTEGER NOT NULL,artist_mbid BLOB NOT NULL,support INTEGER NOT NULL,sample INTEGER NOT NULL,agreement_bp INTEGER NOT NULL,evidence TEXT NOT NULL,PRIMARY KEY(route,artist)) WITHOUT ROWID;
"""
def project(db):
    db.executescript(SCHEMA+"""
    CREATE TEMP TABLE genre_route(route TEXT PRIMARY KEY,genre INTEGER UNIQUE) WITHOUT ROWID;
    INSERT INTO genre_route SELECT r.id,g.id FROM bank.route r JOIN base.full_genre g ON g.mbid=r.genre_mbid;
    CREATE TEMP TABLE comparable(a TEXT,b TEXT,PRIMARY KEY(a,b)) WITHOUT ROWID;
    INSERT INTO comparable SELECT id,id FROM bank.route;
    WITH RECURSIVE ancestors(child,parent) AS (
        SELECT route,parent FROM bank.route_parent
        UNION SELECT a.child,p.parent FROM ancestors a JOIN bank.route_parent p ON p.route=a.parent
    ) INSERT OR IGNORE INTO comparable SELECT child,parent FROM ancestors UNION SELECT parent,child FROM ancestors;
    -- Hierarchy defines non-conflict with broader/narrower evidence only, never a genre grant.
    CREATE TEMP TABLE known_recording(recording INTEGER,route TEXT,PRIMARY KEY(recording,route)) WITHOUT ROWID;
    CREATE TEMP TABLE known_group(release_group INTEGER,route TEXT,PRIMARY KEY(release_group,route)) WITHOUT ROWID;
    CREATE TEMP TABLE known_artist(artist INTEGER PRIMARY KEY);
    INSERT OR IGNORE INTO known_recording SELECT recording,route FROM bank.route_recording;
    INSERT OR IGNORE INTO known_group SELECT release_group,route FROM bank.route_release_group;
    INSERT OR IGNORE INTO known_artist SELECT artist FROM bank.route_artist WHERE direct_votes>0 OR inference_class='predominant_inferred';
    INSERT OR IGNORE INTO known_artist SELECT entity_id FROM base.global_direct_genre WHERE entity='artist' AND votes>0;
    INSERT OR IGNORE INTO known_recording SELECT g.entity_id,coalesce(r.route,'unmapped-source-genre:'||g.genre)
      FROM base.global_direct_genre g LEFT JOIN genre_route r ON r.genre=g.genre WHERE g.entity='recording' AND g.votes>0;
    INSERT OR IGNORE INTO known_group SELECT g.entity_id,coalesce(r.route,'unmapped-source-genre:'||g.genre)
      FROM base.global_direct_genre g LEFT JOIN genre_route r ON r.genre=g.genre WHERE g.entity='release_group' AND g.votes>0;
    """)
    db.commit()
    # Use the authenticated 75.9M-pair context index, which already carries solo artist proof
    # and rejected explicit negative/quarantine/video/non-music inputs. Recheck critical gates.
    db.executescript("""
    INSERT INTO result.induced_recording
      SELECT c.route,r.id,r.mbid,a.artist,ar.mbid,
        CASE WHEN a.direct_votes>0 THEN 'inferred_from_direct_artist_genre' ELSE 'inferred_from_predominant_artist_genre' END,
        a.direct_votes,a.inference_support,a.inference_sample
      FROM mbctx.route_recording_context c JOIN bank.route_artist a ON a.route=c.route AND a.artist=c.solo_artist
      JOIN base.disc_recording r ON r.id=c.recording AND r.is_video=0
      JOIN base.disc_artist ar ON ar.id=a.artist JOIN genre_route t ON t.route=c.route
      WHERE c.solo_artist IS NOT NULL AND c.existing_recording_membership=0
        AND (a.direct_votes>0 OR a.inference_class='predominant_inferred')
        AND NOT EXISTS(SELECT 1 FROM known_recording k WHERE k.recording=r.id
          AND (k.route=c.route OR NOT EXISTS(SELECT 1 FROM comparable e WHERE e.a=c.route AND e.b=k.route)))
        AND NOT EXISTS(SELECT 1 FROM base.global_direct_genre g WHERE g.entity='recording' AND g.entity_id=r.id AND g.genre=t.genre AND g.votes<0)
        AND NOT EXISTS(SELECT 1 FROM base.full_genre_quarantine q WHERE q.recording=r.id AND q.genre=t.genre);
    """)
    db.commit()
    print("ARIA_INDUCTION_RECORDINGS",db.execute("SELECT COUNT(*) FROM result.induced_recording").fetchone()[0],flush=True)
    db.executescript("""
    INSERT OR IGNORE INTO result.induced_group
      SELECT a.route,g.id,g.mbid,a.artist,ar.mbid,
        CASE WHEN a.direct_votes>0 THEN 'inferred_from_direct_artist_genre' ELSE 'inferred_from_predominant_artist_genre' END,
        a.direct_votes,a.inference_support,a.inference_sample
      FROM bank.route_artist a
      CROSS JOIN base.disc_credit_artist ca ON ca.artist=a.artist AND ca.position=0
      JOIN base.disc_credit c ON c.id=ca.credit AND c.expected_artists=1
      CROSS JOIN base.disc_group g ON g.credit_id=c.id
      JOIN base.disc_artist ar ON ar.id=a.artist JOIN genre_route t ON t.route=a.route
      WHERE (a.direct_votes>0 OR a.inference_class='predominant_inferred')
        AND lower(trim(ar.name)) NOT IN ('various artists','various','vários artistas','[unknown]','[no artist]','[traditional]','[anonymous]','unknown artist')
        AND NOT EXISTS(SELECT 1 FROM known_group k WHERE k.release_group=g.id
          AND (k.route=a.route OR NOT EXISTS(SELECT 1 FROM comparable e WHERE e.a=a.route AND e.b=k.route)))
        AND NOT EXISTS(SELECT 1 FROM base.global_direct_genre n WHERE n.entity='release_group' AND n.entity_id=g.id AND n.genre=t.genre AND n.votes<0);
    """)
    db.commit()
    print("ARIA_INDUCTION_GROUPS",db.execute("SELECT COUNT(*) FROM result.induced_group").fetchone()[0],flush=True)
    # Reverse induction: count only original independently classified recording rows.
    # Unclassified artists only; choose unique majority, not an arbitrary tied label.
    # One/two supporting recordings may help discovery, but never seed forward inference.
    db.executescript("""
    CREATE TEMP TABLE solo_evidence(artist INTEGER,recording INTEGER,route TEXT,PRIMARY KEY(artist,recording,route)) WITHOUT ROWID;
    INSERT OR IGNORE INTO solo_evidence
      SELECT ca.artist,x.recording,x.route FROM bank.route_recording x
      CROSS JOIN base.disc_recording r ON r.id=x.recording AND r.is_video=0
      JOIN base.disc_credit c ON c.id=r.credit_id AND c.expected_artists=1
      JOIN base.disc_credit_artist ca ON ca.credit=c.id AND ca.position=0
      JOIN base.disc_artist ar ON ar.id=ca.artist
      WHERE NOT EXISTS(SELECT 1 FROM known_artist k WHERE k.artist=ar.id)
        AND lower(trim(ar.name)) NOT IN ('various artists','various','vários artistas','[unknown]','[no artist]','[traditional]','[anonymous]','unknown artist');
    WITH support AS (SELECT artist,route,COUNT(*) n FROM solo_evidence GROUP BY artist,route),
      sample AS (SELECT artist,COUNT(DISTINCT recording) n FROM solo_evidence GROUP BY artist),
      ranked AS (SELECT s.artist,s.route,s.n,p.n sample,MAX(s.n) OVER(PARTITION BY s.artist) maximum,
                 COUNT(*) OVER(PARTITION BY s.artist,s.n) ties FROM support s JOIN sample p ON p.artist=s.artist)
    INSERT INTO result.induced_artist
      SELECT r.route,r.artist,a.mbid,r.n,r.sample,(r.n*10000)/r.sample,
        CASE WHEN r.n>=3 THEN 'predominant_from_original_recordings' ELSE 'provisional_predominant_from_original_recordings' END
      FROM ranked r JOIN base.disc_artist a ON a.id=r.artist JOIN genre_route t ON t.route=r.route
      WHERE r.n=r.maximum AND r.ties=1 AND r.n*10000>=6000*r.sample
        AND NOT EXISTS(SELECT 1 FROM base.global_direct_genre g WHERE g.entity='artist' AND g.entity_id=r.artist AND g.genre=t.genre AND g.votes<0);
    """)
    db.commit()
    count=lambda sql:db.execute(sql).fetchone()[0]
    violations={
      "recording_conflict":count("SELECT COUNT(*) FROM result.induced_recording i JOIN known_recording k ON k.recording=i.recording WHERE k.route=i.route OR NOT EXISTS(SELECT 1 FROM comparable e WHERE e.a=i.route AND e.b=k.route)"),
      "group_conflict":count("SELECT COUNT(*) FROM result.induced_group i JOIN known_group k ON k.release_group=i.release_group WHERE k.route=i.route OR NOT EXISTS(SELECT 1 FROM comparable e WHERE e.a=i.route AND e.b=k.route)"),
      "artist_already_classified":count("SELECT COUNT(*) FROM result.induced_artist i JOIN known_artist k ON k.artist=i.artist"),
      "recording_negative":count("SELECT COUNT(*) FROM result.induced_recording i JOIN genre_route t ON t.route=i.route JOIN base.global_direct_genre g ON g.entity='recording' AND g.entity_id=i.recording AND g.genre=t.genre AND g.votes<0"),
      "recording_quarantine":count("SELECT COUNT(*) FROM result.induced_recording i JOIN genre_route t ON t.route=i.route JOIN base.full_genre_quarantine q ON q.recording=i.recording AND q.genre=t.genre"),
      "group_negative":count("SELECT COUNT(*) FROM result.induced_group i JOIN genre_route t ON t.route=i.route JOIN base.global_direct_genre g ON g.entity='release_group' AND g.entity_id=i.release_group AND g.genre=t.genre AND g.votes<0"),
      "artist_negative":count("SELECT COUNT(*) FROM result.induced_artist i JOIN genre_route t ON t.route=i.route JOIN base.global_direct_genre g ON g.entity='artist' AND g.entity_id=i.artist AND g.genre=t.genre AND g.votes<0"),
      "multi_credit_recording":count("SELECT COUNT(*) FROM result.induced_recording i JOIN base.disc_recording r ON r.id=i.recording JOIN base.disc_credit c ON c.id=r.credit_id WHERE c.expected_artists!=1"),
      "multi_credit_group":count("SELECT COUNT(*) FROM result.induced_group i JOIN base.disc_group g ON g.id=i.release_group JOIN base.disc_credit c ON c.id=g.credit_id WHERE c.expected_artists!=1"),
    }
    require(not any(violations.values()),"induction gate "+str(violations))
    stats={}
    for table,key in (("induced_recording","recording"),("induced_group","release_group"),("induced_artist","artist")):
        stats[table+"_pairs"]=count(f"SELECT COUNT(*) FROM result.{table}")
        stats[table+"_distinct"]=count(f"SELECT COUNT(DISTINCT {key}) FROM result.{table}")
    stats["reverse_provisional"]=count("SELECT COUNT(*) FROM result.induced_artist WHERE support<3")
    per={r[0]:dict(route=r[0],tracks_direct=0,artists_existing=0,albums_direct=0,tracks_induced=0,artists_induced=0,albums_induced=0,other_groups_induced=0) for r in db.execute("SELECT id FROM bank.route")}
    for field,sql in (
      ("tracks_direct","SELECT route,COUNT(*) FROM bank.route_recording GROUP BY route"),
      ("artists_existing","SELECT route,COUNT(*) FROM bank.route_artist GROUP BY route"),
      ("albums_direct","SELECT i.route,COUNT(*) FROM bank.route_release_group i JOIN base.disc_group g ON g.id=i.release_group JOIN base.disc_group_type t ON t.id=g.primary_type WHERE lower(t.name)='album' GROUP BY i.route"),
      ("tracks_induced","SELECT route,COUNT(*) FROM result.induced_recording GROUP BY route"),
      ("artists_induced","SELECT route,COUNT(*) FROM result.induced_artist GROUP BY route"),
      ("albums_induced","SELECT i.route,COUNT(*) FROM result.induced_group i JOIN base.disc_group g ON g.id=i.release_group JOIN base.disc_group_type t ON t.id=g.primary_type WHERE lower(t.name)='album' GROUP BY i.route"),
      ("other_groups_induced","SELECT i.route,COUNT(*) FROM result.induced_group i JOIN base.disc_group g ON g.id=i.release_group LEFT JOIN base.disc_group_type t ON t.id=g.primary_type WHERE lower(coalesce(t.name,''))!='album' GROUP BY i.route"),
    ):
        for route,n in db.execute(sql):per[route][field]=n
    require(db.execute("PRAGMA result.quick_check").fetchone()[0]=="ok","induction integrity")
    return stats,violations,list(per.values())

def main():
    p=argparse.ArgumentParser();p.add_argument("--work",type=Path,required=True);p.add_argument("--out",type=Path,required=True);a=p.parse_args()
    a.work.mkdir(parents=True,exist_ok=True);a.out.mkdir(exist_ok=True);out=a.out/"induction.sqlite";require(not out.exists(),"existing output")
    here=Path(__file__).parent
    NEEDED["induction"]=("base","bank","mbctx")
    with tempfile.TemporaryDirectory(dir=a.work) as td:
        db,m,fsha=selected(Path(td),"induction",read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"))
        try:
            db.execute("PRAGMA query_only=OFF") # immutable input attachments stay read-only
            db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-262144")
            db.execute("ATTACH DATABASE ? AS result",(str(out),));db.execute("PRAGMA result.journal_mode=OFF");db.execute("PRAGMA result.synchronous=OFF")
            stats,violations,per=project(db)
        finally:db.close()
    doc=dict(scope="owner_approved_genre_induction_candidate_not_direct_genre_or_playback",generation=m["generation"],full_proof_sha256=fsha,source_components={k:m["components"][k] for k in NEEDED["induction"]},database_sha256=digest(out),stats=stats,violations=violations,routes=per,policy={"forward":"direct or supported predominant artist; solo credit; no incompatible explicit evidence, negative tag, quarantine, video or nonmusic","reverse":"unique >=60% of original classified solo recordings; 1-2 support provisional, never fed forward","direct_data_unchanged":True})
    (a.out/"manifest.json").write_text(json.dumps(doc,ensure_ascii=False,sort_keys=True)+"\n")
    focus={"progressive metal","technical death metal","death metal","djent","v-pop","t-pop","k-pop","j-pop","vocal jazz"}
    print("ARIA_INDUCTION_PROOF "+json.dumps(dict(generation=m["generation"],stats=stats,violations=violations,focus=[r for r in per if r["route"] in focus],database_sha256=doc["database_sha256"]),ensure_ascii=False,sort_keys=True),flush=True)
if __name__=="__main__":main()
