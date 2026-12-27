#!/usr/bin/env python3
"""Materialize exact specialist artist claims and cautious solo discographies.
Candidate only; free tags (including negative tags) must be checked before any
publication. Retains source facts separately from inferred memberships.
"""
import argparse,json,sqlite3,tempfile,time
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,read,require
from aria_index_restore import api_json,extract_exact,download
from aria_index_static_projection import NEEDED,selected
import subprocess

SPECIALIST=dict(run=52005539981,job=160795539560,head="66e5981044b97a6224bea09b01d78b6941904e34",
 artifact_id=17934696467,zip_sha256="d07349a507385627a1f7ad4beb296f484d074c0f069a9e49d54103d30d5dd9da")
TARGETS={"progressive death metal","raw black metal"}
TYPES={"artist":("disc_artist","artist","route_artist"),"recording":("disc_recording","recording","route_recording"),"release_group":("disc_group","release_group","route_release_group")}
def specialist_claims(doc):
    require(doc["scope"]=="specialist_artist_evidence_only_no_track_inheritance" and not doc["wikidata_error"],"specialist scope")
    for row in doc["wikidata"]:
        require(row["route"] in TARGETS and row["evidence"]=="wikidata_artist_genre_claim","specialist claim")
        yield dict(route=row["route"],kind="artist",mbid=row["mbid"],source="wikidata_artist_genre_claim",votes=None,detail=row)
    for row in doc["reviewed_metallum_seeds"]:
        if row.get("verified_mbid"):
            require(row["route"] in TARGETS and row["reason"] in ("exact_musicbrainz_metallum_band_relationship","wikidata_exact_metallum_to_musicbrainz_crosswalk"),"reviewed identity")
            yield dict(route=row["route"],kind="artist",mbid=row["verified_mbid"],source="reviewed_metallum_artist_genre",votes=None,detail=row)

def obtain(stage):
    p=SPECIALIST;prefix="repos/jssantogit/Aria/actions"
    run=api_json(f'{prefix}/runs/{p["run"]}')
    jobs=api_json(f'{prefix}/runs/{p["run"]}/jobs')["jobs"]
    matches=[j for j in jobs if j["id"]==p["job"]]
    require(run["head_sha"]==p["head"] and len(matches)==1 and matches[0]["name"]=="specialist" and matches[0]["conclusion"]=="success","independent specialist job proof")
    a=api_json(f'{prefix}/artifacts/{p["artifact_id"]}')
    require(a["name"]=="aria-metal-specialist-evidence" and a["workflow_run"]["id"]==p["run"] and a["digest"]=="sha256:"+p["zip_sha256"] and not a["expired"],"artifact identity")
    z=stage/"specialist.zip"
    with z.open("xb") as f:subprocess.run(["gh","api",f'{prefix}/artifacts/{p["artifact_id"]}/zip'],stdout=f,check=True)
    require(z.stat().st_size==a["size_in_bytes"] and digest(z)==p["zip_sha256"],"artifact bytes")
    folder=stage/"specialist";extract_exact(z,folder,{"specialist-evidence.json"});z.unlink()
    return read(folder/"specialist-evidence.json"),digest(folder/"specialist-evidence.json")

BRIDGE=dict(run=52022581811,head="4fe04f193326c201cb84f124979dbbb95f1a8ca4",artifact_id=17941947325,zip_sha256="9722a2a73abd669901d91797f0aee14767a206dfe77e2eadfb8f26f0088f29ed")
def obtain_bridge(stage,m,fsha):
    z=stage/"bridge.zip";download(BRIDGE,z);folder=stage/"bridge"
    extract_exact(z,folder,{"report.json","free-tag-evidence.json"});z.unlink()
    proof=read(folder/"report.json");evidence=folder/"free-tag-evidence.json"
    require(proof["scope"]=="candidate_exact_recording_group_community_tags_edition_bridge_not_promoted"
         and proof["generation"]==m["generation"] and proof["full_proof_sha256"]==fsha
         and proof["evidence_sha256"]==digest(evidence)=="6342cd4a0a9f90a938eb8d44e5c1013d7798442c2b0aea1e18e806997b4e5e6f"
         and proof["edition_component"]==m["components"]["editions"],"signed bridge lineage")
    claims=read(evidence)
    require(all(i["kind"] in ("recording","release_group") and i["source"]=="musicbrainz_signed_community_tag" for i in claims),"bridge evidence")
    return [dict(i,detail=i) for i in claims],dict(artifact=BRIDGE,evidence_sha256=digest(evidence))

ARTISTS=dict(run=52025982379,head="ab7a3c1c5bca54ec57b21daa56989910b05ef9ee",artifact_id=17943097503,zip_sha256="935e131104d4dd1234d8f5e9dd2be9a3c85b65bce41feb052865772e876ecc40")
def obtain_artist_json(stage):
    z=stage/"artist-json.zip";download(ARTISTS,z);folder=stage/"artist-json"
    extract_exact(z,folder,{"report.json","artist-tag-evidence.json"});z.unlink()
    proof=read(folder/"report.json");evidence=folder/"artist-tag-evidence.json"
    require(proof["scope"]=="signed_artist_json_community_tags_candidate_not_promoted"
       and proof["snapshot"]=="20261226-001001" and proof["artists_scanned"]==3081877
       and proof["archive_sha256"]=="8981b8f2f72854e62c70b5b3602f23629b6cbcecc06024adc4e28ac9b7917171"
       and proof["evidence_sha256"]==digest(evidence)=="363a0d2e622e20a4f1453a15bb1da18e8b90901f01d60412898fa26b3f2503e2","artist JSON proof")
    claims=read(evidence)
    require(all(i["kind"]=="artist" and i["source"]=="musicbrainz_signed_artist_json_tag" for i in claims),"artist JSON evidence")
    return [dict(i,detail=i) for i in claims],dict(artifact=ARTISTS,evidence_sha256=digest(evidence),snapshot=proof["snapshot"])

def phase(name):
    print(f'ARIA_METAL_PHASE {name} monotonic={time.monotonic():.2f}',flush=True)

def prepare_reverse_artist_induction(db):
    # Only independently tagged original works. A derived artist never seeds
    # the forward artist-discography query in this same materialization.
    db.executescript("""
    CREATE TEMP TABLE artist_work(artist INTEGER,kind TEXT,entity INTEGER,route TEXT,PRIMARY KEY(artist,kind,entity,route)) WITHOUT ROWID;
    INSERT OR IGNORE INTO artist_work SELECT ca.artist,'recording',r.id,p.route FROM positive p
      JOIN base.disc_recording r ON r.id=p.entity AND r.is_video=0
      JOIN base.disc_credit c ON c.id=r.credit_id AND c.expected_artists=1
      JOIN base.disc_credit_artist ca ON ca.credit=c.id AND ca.position=0 WHERE p.kind='recording';
    INSERT OR IGNORE INTO artist_work SELECT ca.artist,'release_group',g.id,p.route FROM positive p
      JOIN base.disc_group g ON g.id=p.entity JOIN base.disc_credit c ON c.id=g.credit_id AND c.expected_artists=1
      JOIN base.disc_credit_artist ca ON ca.credit=c.id AND ca.position=0 WHERE p.kind='release_group';
    CREATE TEMP TABLE artist_target(artist INTEGER,route TEXT,PRIMARY KEY(artist,route)) WITHOUT ROWID;
    INSERT OR IGNORE INTO artist_target SELECT artist,route FROM artist_work;
    CREATE TEMP TABLE artist_target_id(artist INTEGER PRIMARY KEY);
    INSERT OR IGNORE INTO artist_target_id SELECT artist FROM artist_target;
    -- Restrict reverse membership to exact solo credited entity IDs BEFORE
    -- touching the route-first bank. Never run a per-recording scan of it.
    CREATE TEMP TABLE reverse_recording(entity INTEGER,artist INTEGER,PRIMARY KEY(entity,artist)) WITHOUT ROWID;
    INSERT OR IGNORE INTO reverse_recording SELECT r.id,ca.artist FROM artist_target_id a
       CROSS JOIN base.disc_credit_artist ca ON ca.artist=a.artist AND ca.position=0
       CROSS JOIN base.disc_credit c ON c.id=ca.credit AND c.expected_artists=1
       CROSS JOIN base.disc_recording r ON r.credit_id=c.id AND r.is_video=0;
    CREATE TEMP TABLE reverse_group(entity INTEGER,artist INTEGER,PRIMARY KEY(entity,artist)) WITHOUT ROWID;
    INSERT OR IGNORE INTO reverse_group SELECT g.id,ca.artist FROM artist_target_id a
       CROSS JOIN base.disc_credit_artist ca ON ca.artist=a.artist AND ca.position=0
       CROSS JOIN base.disc_credit c ON c.id=ca.credit AND c.expected_artists=1
       CROSS JOIN base.disc_group g ON g.credit_id=c.id;
    """)
    phase("reverse_entity_ids_ready")

def finish_reverse_artist_induction(db):
    db.executescript("""
    INSERT OR IGNORE INTO artist_work SELECT a.artist,'recording',b.entity,b.route
       FROM reverse_recording a JOIN bank_subset_recording b ON b.entity=a.entity;
    INSERT OR IGNORE INTO artist_work SELECT a.artist,'release_group',b.entity,b.route
       FROM reverse_group a JOIN bank_subset_group b ON b.entity=a.entity;
    CREATE INDEX artist_work_by_artist ON artist_work(artist,kind,entity);
    CREATE TABLE result.artist_support(route TEXT,artist INTEGER,support INTEGER,sample INTEGER,agreement_bp INTEGER,PRIMARY KEY(route,artist)) WITHOUT ROWID;
    WITH counts AS(SELECT artist,route,count(*) n FROM artist_work GROUP BY artist,route),
    samples AS(SELECT artist,count(*) n FROM (SELECT DISTINCT artist,kind,entity FROM artist_work) GROUP BY artist),
    ranked AS(SELECT c.*,s.n sample,max(c.n) OVER(PARTITION BY c.artist) best,
        count(*) OVER(PARTITION BY c.artist,c.n) ties FROM counts c JOIN samples s ON s.artist=c.artist)
    INSERT INTO result.artist_support SELECT r.route,r.artist,r.n,r.sample,r.n*10000/r.sample FROM ranked r
        JOIN artist_target t ON t.artist=r.artist AND t.route=r.route
        JOIN base.disc_artist a ON a.id=r.artist
        WHERE r.n=r.best AND r.ties=1 AND r.n*10000>=6000*r.sample
        AND lower(trim(a.name)) NOT IN ('various artists','various','vários artistas','[unknown]','[no artist]','[traditional]','[anonymous]','unknown artist')
        AND NOT EXISTS(SELECT 1 FROM positive p WHERE p.kind='artist' AND p.entity=r.artist AND p.route=r.route)
        AND NOT EXISTS(SELECT 1 FROM bank.route_artist b WHERE b.route=r.route AND b.artist=r.artist)
        AND NOT EXISTS(SELECT 1 FROM result.source_claim n WHERE n.route=r.route AND n.kind='artist' AND n.entity=r.artist AND n.votes<=0)
        AND NOT EXISTS(SELECT 1 FROM genre_route t JOIN base.global_direct_genre n ON n.genre=t.genre WHERE t.route=r.route AND n.entity='artist' AND n.entity_id=r.artist AND n.votes<0);
    INSERT OR IGNORE INTO result.supp_artist SELECT r.route,r.artist,a.mbid,
        CASE WHEN r.support>=3 THEN 'predominant_from_original_tagged_works' ELSE 'provisional_from_original_tagged_works' END,
        NULL,NULL,NULL FROM result.artist_support r JOIN base.disc_artist a ON a.id=r.artist;
    """)

def release_context(db):
    db.executescript("""
      CREATE TEMP TABLE release_context(route TEXT,entity INTEGER,mbid BLOB,release_group INTEGER,group_mbid BLOB,PRIMARY KEY(route,entity,release_group)) WITHOUT ROWID;
      INSERT OR IGNORE INTO release_context SELECT p.route,r.id,r.mbid,p.entity,p.mbid FROM positive p
        JOIN base.disc_group_recording gr ON gr.release_group=p.entity
        JOIN base.disc_recording r ON r.id=gr.recording AND r.is_video=0 WHERE p.kind='release_group';
      CREATE TABLE result.release_origin(route TEXT,entity INTEGER,release_group INTEGER,group_mbid BLOB,PRIMARY KEY(route,entity,release_group)) WITHOUT ROWID;
    """)

def finish_release_context(db):
    db.executescript("""
      INSERT OR IGNORE INTO result.supp_recording
      SELECT c.route,c.entity,c.mbid,'inferred_from_tagged_release_group',NULL,NULL,NULL FROM release_context c
      WHERE NOT EXISTS(SELECT 1 FROM known_recording k WHERE k.entity=c.entity AND (k.route=c.route OR NOT EXISTS(SELECT 1 FROM comparable a WHERE a.a=c.route AND a.b=k.route)))
      AND NOT EXISTS(SELECT 1 FROM result.source_claim n WHERE n.route=c.route AND n.kind='recording' AND n.entity=c.entity AND n.votes<=0)
      AND NOT EXISTS(SELECT 1 FROM genre_route t JOIN base.global_direct_genre n ON n.genre=t.genre WHERE t.route=c.route AND n.entity='recording' AND n.entity_id=c.entity AND n.votes<0)
      AND NOT EXISTS(SELECT 1 FROM genre_route t JOIN base.full_genre_quarantine q ON q.genre=t.genre WHERE t.route=c.route AND q.recording=c.entity);
      INSERT INTO result.release_origin SELECT c.route,c.entity,c.release_group,c.group_mbid FROM release_context c
      JOIN result.supp_recording r ON r.route=c.route AND r.entity=c.entity WHERE r.evidence='inferred_from_tagged_release_group';
    """)

def materialize(db,claims,include_release_context=False):
    db.executescript("""
    CREATE TABLE result.source_claim(route TEXT NOT NULL,kind TEXT NOT NULL,mbid BLOB NOT NULL,entity INTEGER,source TEXT NOT NULL,votes INTEGER,detail TEXT NOT NULL);
    CREATE TEMP TABLE comparable(a TEXT,b TEXT,PRIMARY KEY(a,b)) WITHOUT ROWID;
    INSERT INTO comparable SELECT id,id FROM bank.route;
    WITH RECURSIVE ancestors(child,parent) AS (
       SELECT route,parent FROM bank.route_parent UNION SELECT a.child,p.parent FROM ancestors a JOIN bank.route_parent p ON p.route=a.parent
    ) INSERT OR IGNORE INTO comparable SELECT child,parent FROM ancestors UNION SELECT parent,child FROM ancestors;
    CREATE TEMP TABLE genre_route(route TEXT PRIMARY KEY,genre INTEGER UNIQUE) WITHOUT ROWID;
    INSERT INTO genre_route SELECT r.id,g.id FROM bank.route r JOIN base.full_genre g ON g.mbid=r.genre_mbid;
    """)
    for claim in claims:
        require(claim["kind"] in TYPES,"claim kind")
        require(claim["source"] in ("wikidata_artist_genre_claim","reviewed_metallum_artist_genre","musicbrainz_signed_community_tag","musicbrainz_signed_artist_json_tag"),"claim provenance")
        table,_,_=TYPES[claim["kind"]]
        mbid=UUID(claim["mbid"]).bytes
        matches=db.execute("SELECT id FROM bank.route WHERE lower(id)=? OR lower(title)=?",(claim["route"].casefold(),claim["route"].casefold())).fetchall()
        require(len(matches)==1,"unresolved or ambiguous genre route "+claim["route"])
        entity=db.execute("SELECT id FROM base."+table+" WHERE mbid=?",(mbid,)).fetchall()
        require(len(entity)<=1,"ambiguous snapshot UUID")
        db.execute("INSERT INTO result.source_claim VALUES(?,?,?,?,?,?,?)",(matches[0][0],claim["kind"],mbid,entity[0][0] if entity else None,claim["source"],claim["votes"],json.dumps(claim["detail"],ensure_ascii=False,sort_keys=True)))
    db.executescript("""
    CREATE INDEX result.claim_entity ON source_claim(kind,entity,route);
    CREATE TEMP TABLE positive(route TEXT,kind TEXT,entity INTEGER,mbid BLOB,evidence TEXT,votes INTEGER,PRIMARY KEY(route,kind,entity)) WITHOUT ROWID;
    INSERT INTO positive SELECT route,kind,entity,mbid,
      CASE WHEN MAX(source='reviewed_metallum_artist_genre') THEN 'reviewed_metallum_artist_genre'
           WHEN MAX(source='wikidata_artist_genre_claim') THEN 'wikidata_artist_genre_claim'
           WHEN MAX(source='musicbrainz_signed_artist_json_tag') THEN 'musicbrainz_signed_artist_json_tag'
           ELSE 'musicbrainz_signed_community_tag' END,MAX(votes)
      FROM result.source_claim WHERE entity IS NOT NULL GROUP BY route,kind,entity,mbid
      HAVING MIN(coalesce(votes,1))>0;
    DELETE FROM positive WHERE EXISTS(SELECT 1 FROM genre_route t JOIN base.global_direct_genre g ON g.genre=t.genre WHERE t.route=positive.route AND g.entity=positive.kind AND g.entity_id=positive.entity AND g.votes<0);
    DELETE FROM positive WHERE kind='recording' AND EXISTS(SELECT 1 FROM genre_route t JOIN base.full_genre_quarantine q ON q.genre=t.genre WHERE t.route=positive.route AND q.recording=positive.entity);
    CREATE TABLE result.supp_artist(route TEXT,entity INTEGER,mbid BLOB,evidence TEXT,source_votes INTEGER,artist INTEGER,artist_mbid BLOB,PRIMARY KEY(route,entity)) WITHOUT ROWID;
    CREATE TABLE result.supp_recording(route TEXT,entity INTEGER,mbid BLOB,evidence TEXT,source_votes INTEGER,artist INTEGER,artist_mbid BLOB,PRIMARY KEY(route,entity)) WITHOUT ROWID;
    CREATE TABLE result.supp_group(route TEXT,entity INTEGER,mbid BLOB,evidence TEXT,source_votes INTEGER,artist INTEGER,artist_mbid BLOB,PRIMARY KEY(route,entity)) WITHOUT ROWID;
    INSERT INTO result.supp_artist SELECT route,entity,mbid,evidence,votes,NULL,NULL FROM positive p WHERE kind='artist'
       AND NOT EXISTS(SELECT 1 FROM bank.route_artist b WHERE b.route=p.route AND b.artist=p.entity);
    INSERT INTO result.supp_recording SELECT p.route,p.entity,p.mbid,p.evidence,p.votes,NULL,NULL FROM positive p
       JOIN base.disc_recording r ON r.id=p.entity AND r.is_video=0 WHERE p.kind='recording'
       AND NOT EXISTS(SELECT 1 FROM bank.route_recording b WHERE b.route=p.route AND b.recording=p.entity);
    INSERT INTO result.supp_group SELECT route,entity,mbid,evidence,votes,NULL,NULL FROM positive p WHERE kind='release_group'
       AND NOT EXISTS(SELECT 1 FROM bank.route_release_group b WHERE b.route=p.route AND b.release_group=p.entity);
    CREATE TEMP TABLE candidate_recording(route TEXT,entity INTEGER,mbid BLOB,artist INTEGER,artist_mbid BLOB,PRIMARY KEY(route,entity)) WITHOUT ROWID;
    CREATE TEMP TABLE candidate_group(route TEXT,entity INTEGER,mbid BLOB,artist INTEGER,artist_mbid BLOB,PRIMARY KEY(route,entity)) WITHOUT ROWID;
    INSERT OR IGNORE INTO candidate_recording SELECT p.route,r.id,r.mbid,p.entity,p.mbid
      FROM positive p JOIN base.disc_artist ar ON ar.id=p.entity
      CROSS JOIN base.disc_credit_artist ca ON ca.artist=p.entity AND ca.position=0
      JOIN base.disc_credit c ON c.id=ca.credit AND c.expected_artists=1
      CROSS JOIN base.disc_recording r ON r.credit_id=c.id AND r.is_video=0
      WHERE p.kind='artist' AND lower(trim(ar.name)) NOT IN ('various artists','various','vários artistas','[unknown]','[no artist]','[traditional]','[anonymous]','unknown artist');
    INSERT OR IGNORE INTO candidate_group SELECT p.route,g.id,g.mbid,p.entity,p.mbid
      FROM positive p JOIN base.disc_artist ar ON ar.id=p.entity
      CROSS JOIN base.disc_credit_artist ca ON ca.artist=p.entity AND ca.position=0
      JOIN base.disc_credit c ON c.id=ca.credit AND c.expected_artists=1
      CROSS JOIN base.disc_group g ON g.credit_id=c.id
      WHERE p.kind='artist' AND lower(trim(ar.name)) NOT IN ('various artists','various','vários artistas','[unknown]','[no artist]','[traditional]','[anonymous]','unknown artist');
    """)
    phase("direct_and_forward_candidates_ready")
    if include_release_context:
        release_context(db)
        prepare_reverse_artist_induction(db)
    # Restrict explicit-conflict materialization to exact candidate entities.
    for suffix,kind,field,bank,table in (("recording","recording","recording","route_recording","disc_recording"),("group","release_group","release_group","route_release_group","disc_group")):
        append_release_ids="INSERT OR IGNORE INTO candidate_recording_id SELECT entity FROM release_context;" if suffix=="recording" and include_release_context else ""
        append_reverse_ids=f"INSERT OR IGNORE INTO candidate_{suffix}_all_id SELECT entity FROM reverse_{suffix};" if include_release_context else ""
        phase("bank_subset_"+suffix+"_start")
        db.executescript(f"""
        CREATE TEMP TABLE candidate_{suffix}_id(entity INTEGER PRIMARY KEY);
        INSERT OR IGNORE INTO candidate_{suffix}_id SELECT entity FROM candidate_{suffix};
        {append_release_ids}
        CREATE TEMP TABLE candidate_{suffix}_all_id(entity INTEGER PRIMARY KEY);
        INSERT OR IGNORE INTO candidate_{suffix}_all_id SELECT entity FROM candidate_{suffix}_id;
        {append_reverse_ids}
        CREATE TEMP TABLE bank_subset_{suffix}(entity INTEGER,route TEXT,PRIMARY KEY(entity,route)) WITHOUT ROWID;
        """)
        # bank PK is (route,entity), not (entity,route). A forced single scan of
        # the immutable bank with point lookups into the small integer PK table
        # avoids quadratic loops or building an automatic index on the full bank.
        scan=f"SELECT b.{field},b.route FROM bank.{bank} b CROSS JOIN candidate_{suffix}_all_id c ON c.entity=b.{field}"
        print("ARIA_METAL_PLAN "+suffix+" "+json.dumps([tuple(x) for x in db.execute("EXPLAIN QUERY PLAN "+scan)]),flush=True)
        db.execute(f"INSERT OR IGNORE INTO bank_subset_{suffix} "+scan)
        phase("bank_subset_"+suffix+"_ready")
        db.executescript(f"""
        CREATE TEMP TABLE known_{suffix}(entity INTEGER,route TEXT,PRIMARY KEY(entity,route)) WITHOUT ROWID;
        INSERT OR IGNORE INTO known_{suffix} SELECT b.entity,b.route FROM candidate_{suffix}_id c CROSS JOIN bank_subset_{suffix} b ON b.entity=c.entity;
        INSERT OR IGNORE INTO known_{suffix} SELECT g.entity_id,coalesce(t.route,'unmapped-source-genre:'||g.genre)
           FROM candidate_{suffix}_id c CROSS JOIN base.global_direct_genre g ON g.entity='{kind}' AND g.entity_id=c.entity
           LEFT JOIN genre_route t ON t.genre=g.genre WHERE g.votes>0;
        INSERT OR IGNORE INTO known_{suffix} SELECT p.entity,p.route FROM positive p JOIN candidate_{suffix}_id c ON c.entity=p.entity WHERE p.kind='{kind}';
        """)
        quarantine="AND NOT EXISTS(SELECT 1 FROM genre_route t JOIN base.full_genre_quarantine q ON q.genre=t.genre WHERE t.route=c.route AND q.recording=c.entity)" if suffix=="recording" else ""
        db.execute(f"""INSERT INTO result.supp_{suffix}
          SELECT c.route,c.entity,c.mbid,CASE WHEN EXISTS(SELECT 1 FROM positive p WHERE p.route=c.route AND p.kind='artist' AND p.entity=c.artist AND p.evidence='musicbrainz_signed_artist_json_tag') THEN 'inferred_from_signed_artist_tag' ELSE 'inferred_from_specialist_artist_genre' END,NULL,c.artist,c.artist_mbid FROM candidate_{suffix} c
          WHERE NOT EXISTS(SELECT 1 FROM known_{suffix} k WHERE k.entity=c.entity AND (k.route=c.route OR NOT EXISTS(SELECT 1 FROM comparable a WHERE a.a=c.route AND a.b=k.route)))
          AND NOT EXISTS(SELECT 1 FROM result.source_claim n WHERE n.route=c.route AND n.kind='{kind}' AND n.entity=c.entity AND n.votes<=0)
          AND NOT EXISTS(SELECT 1 FROM genre_route t JOIN base.global_direct_genre n ON n.genre=t.genre WHERE t.route=c.route AND n.entity='{kind}' AND n.entity_id=c.entity AND n.votes<0)
          {quarantine}""")
        phase("inferred_"+suffix+"_ready")
    if include_release_context:
        finish_release_context(db)
        phase("release_context_ready")
        finish_reverse_artist_induction(db)
        phase("reverse_artist_ready")
    db.commit()
    stats={}
    for t in ("artist","recording","group"):
        for route,evidence,n in db.execute("SELECT route,evidence,count(*) FROM result.supp_"+t+" GROUP BY route,evidence"):
            stats.setdefault(route,{}).setdefault(t,{})[evidence]=n
    return dict(counts=stats,source_claims=db.execute("SELECT COUNT(*) FROM result.source_claim").fetchone()[0],
        unresolved_claims=db.execute("SELECT COUNT(*) FROM result.source_claim WHERE entity IS NULL").fetchone()[0])

def main():
    p=argparse.ArgumentParser();p.add_argument("--work",type=Path,required=True);p.add_argument("--out",type=Path,required=True);p.add_argument("--bridge",action="store_true");a=p.parse_args()
    a.work.mkdir(parents=True,exist_ok=True);a.out.mkdir(exist_ok=True);path=a.out/"supplement.sqlite";require(not path.exists(),"existing output")
    here=Path(__file__).parent;NEEDED["metal-supplement"]=("base","bank")
    with tempfile.TemporaryDirectory(dir=a.work) as td:
        stage=Path(td);phase("specialist_restore_start");doc,source_sha=obtain(stage);phase("specialist_restore_done")
        phase("base_bank_restore_start");db,m,fsha=selected(stage,"metal-supplement",read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"))
        phase("base_bank_restore_done")
        try:
            db.execute("PRAGMA query_only=OFF");db.execute("PRAGMA temp_store=FILE")
            claims=list(specialist_claims(doc));bridge=None
            if a.bridge:
                additional,bridge=obtain_bridge(stage,m,fsha);claims.extend(additional)
                artist_claims,artist_proof=obtain_artist_json(stage);claims.extend(artist_claims)
            phase("all_sources_ready")
            db.execute("ATTACH DATABASE ? AS result",(str(path),));stats=materialize(db,claims,include_release_context=a.bridge)
        finally:db.close()
    receipt=dict(scope="specialist_supplement_candidate_pending_free_tag_negatives_not_published",generation=m["generation"],full_proof_sha256=fsha,source_components={k:m["components"][k] for k in ("base","bank")},artifact=SPECIALIST,source_sha256=source_sha,database_sha256=digest(path),**stats)
    if a.bridge:receipt.update(scope="specialist_signed_artist_recording_group_tags_complete_candidate_not_published",bridge=bridge,artist_json=artist_proof)
    (a.out/"manifest.json").write_text(json.dumps(receipt,sort_keys=True)+"\n")
    print("ARIA_METAL_SUPPLEMENT "+json.dumps(receipt,sort_keys=True),flush=True)
if __name__=="__main__":main()
