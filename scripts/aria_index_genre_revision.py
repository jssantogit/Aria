#!/usr/bin/env python3
"""Compatible genre revision: original claims first, typed inferred claims second.
No source DB mutations; remove promoted recordings from context only on the same
route, and do not duplicate existing direct or previously inferred artist rows.
"""
import argparse,json,tempfile
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,read,require
from aria_index_restore import download,extract_exact
from aria_index_query_bank import QUERIES,FORMS,page,routes
from aria_index_static_projection import selected,expected,project,sampled
from aria_index_static_v2 import route_segment

INDUCTION=dict(run=52005428508,head="e6dfe49c78497c5074f2131c8e379720f877090b",
 artifact_id=17935242393,zip_sha256="c01999d83069c6a0010dd829c67d08d3064761403983462ed1774a4df39f8c95")
INDUCTION_DB="c7264efe1c56198c7a427075ebecac75594bb54bc7ce6afae4eb906fdcbd3a73"
GUARDS={
 "tracks":"NOT EXISTS(SELECT 1 FROM bank.route_recording b WHERE b.route=i.route AND b.recording=i.recording)",
 "artists":"NOT EXISTS(SELECT 1 FROM bank.route_artist b WHERE b.route=i.route AND b.artist=i.artist)",
 "groups":"NOT EXISTS(SELECT 1 FROM bank.route_release_group b WHERE b.route=i.route AND b.release_group=i.release_group)"
}
CONTEXT_GUARD="""NOT EXISTS(SELECT 1 FROM induction.induced_recording i
 WHERE i.route=x.route AND i.recording=x.recording)"""
def context_queries():
    q=dict(QUERIES)
    for section in ("related_releases","related_artists"):
        old=q[section];require(old.count(" ORDER BY x.recording LIMIT ?")==1,"context query contract")
        q[section]=old.replace(" ORDER BY x.recording LIMIT ?"," AND "+CONTEXT_GUARD+" ORDER BY x.recording LIMIT ?")
    return q

def attach_induction(db,m,full_sha,stage):
    archive=stage/"induction.zip";download(INDUCTION,archive)
    folder=stage/"induction";extract_exact(archive,folder,{"induction.sqlite","manifest.json"});archive.unlink()
    proof=read(folder/"manifest.json");path=folder/"induction.sqlite"
    require(proof["scope"]=="owner_approved_genre_induction_candidate_not_direct_genre_or_playback"
     and proof["generation"]==m["generation"] and proof["full_proof_sha256"]==full_sha
     and proof["source_components"]=={k:m["components"][k] for k in ("base","bank","mbctx")}
     and proof["database_sha256"]==INDUCTION_DB==digest(path)
     and proof["policy"]["direct_data_unchanged"] is True and proof["violations"] and not any(proof["violations"].values()),"induction lineage")
    db.execute("ATTACH DATABASE ? AS induction",(path.resolve().as_uri()+"?mode=ro&immutable=1",))
    for table in ("induced_recording","induced_artist","induced_group"):
        require(db.execute("SELECT COUNT(*) FROM induction."+table).fetchone()[0]==proof["stats"][table+"_pairs"],"induction pair count")
    return dict(induction_artifact=INDUCTION,induction_database_sha256=INDUCTION_DB,
                induction_manifest_sha256=digest(folder/"manifest.json"),policy="direct_preserved_inferred_context_deduplicated")

def additions(db,route,section,guards=GUARDS):
    if section=="tracks":
        sql="""SELECT r.mbid,r.title,c.name credit,r.duration_ms,0 direct_votes,0 prior_confirmed,
         i.evidence,i.artist_votes,i.artist_support,i.artist_sample,i.artist_mbid AS inferred_artist_mbid
         FROM induction.induced_recording i JOIN base.disc_recording r ON r.id=i.recording AND r.mbid=i.recording_mbid
         JOIN base.disc_credit c ON c.id=r.credit_id WHERE i.route=? AND """+guards["tracks"]+" ORDER BY i.recording"
        ns="musicbrainz_recording"
    elif section=="artists":
        sql="""SELECT a.mbid,a.name title,0 direct_votes,i.evidence inference_class,i.support inference_support,
         i.sample inference_sample,i.agreement_bp,i.evidence
         FROM induction.induced_artist i JOIN base.disc_artist a ON a.id=i.artist AND a.mbid=i.artist_mbid
         WHERE i.route=? AND """+guards["artists"]+" ORDER BY i.artist"
        ns="musicbrainz_artist"
    elif section in FORMS:
        sql="""SELECT g.mbid,g.title,c.name credit,t.name primary_type,g.first_year,g.first_month,g.first_day,0 direct_votes,
         i.evidence,i.artist_votes,i.artist_support,i.artist_sample,i.artist_mbid inferred_artist_mbid
         FROM induction.induced_group i JOIN base.disc_group g ON g.id=i.release_group AND g.mbid=i.release_group_mbid
         JOIN base.disc_credit c ON c.id=g.credit_id LEFT JOIN base.disc_group_type t ON t.id=g.primary_type
         WHERE i.route=? AND """+guards["groups"]+" AND "+FORMS[section]+" ORDER BY i.release_group"
        ns="musicbrainz_release_group"
    else:return
    for row in db.execute(sql,(route,)):
        result=dict(row);result["identity"]=dict(namespace=ns,id=str(UUID(bytes=result.pop("mbid"))))
        if "inferred_artist_mbid" in result:result["inferred_artist_mbid"]=str(UUID(bytes=result["inferred_artist_mbid"]))
        yield result

def revised_rows(db,m,route,section):
    cursor=None;q=context_queries()
    while True:
        p=page(db,m,route,section,100,cursor,queries=q)
        yield from p["rows"]
        cursor=p["next"]
        if cursor is None:break
        require(bool(p["rows"]),"empty continuation")
    yield from additions(db,route,section)

def revised_expected(db,family):
    require(family=="genre","genre only")
    out=expected(db,family)
    def adjust(section,sql,sign=1):
        for route,n in db.execute(sql):
            key="genre/"+route_segment(route)+"/"+section
            require(key in out,"unknown induction route")
            out[key]+=sign*n;require(out[key]>=0,"negative count")
    adjust("tracks","SELECT i.route,COUNT(*) FROM induction.induced_recording i WHERE "+GUARDS["tracks"]+" GROUP BY i.route")
    adjust("artists","SELECT i.route,COUNT(*) FROM induction.induced_artist i WHERE "+GUARDS["artists"]+" GROUP BY i.route")
    for section,cond in FORMS.items():
        adjust(section,"SELECT i.route,COUNT(*) FROM induction.induced_group i JOIN base.disc_group g ON g.id=i.release_group LEFT JOIN base.disc_group_type t ON t.id=g.primary_type WHERE "+GUARDS["groups"]+" AND "+cond+" GROUP BY i.route")
    for section,condition in (("related_releases","x.tagged_official_groups>0"),("related_artists","x.tagged_official_groups=0 AND x.solo_artist IS NOT NULL")):
        adjust(section,"SELECT x.route,COUNT(*) FROM mbctx.route_recording_context x JOIN induction.induced_recording i ON i.route=x.route AND i.recording=x.recording WHERE x.existing_recording_membership=0 AND "+condition+" GROUP BY x.route",-1)
    return out

def revision_sources(db,m,family,samples):
    # sampled() expects a cursor callback. Each generator advances only once.
    for item in routes(db):
        rid=item["id"]
        for sec in QUERIES:
            route="genre/"+route_segment(rid)+"/"+sec
            it=iter(revised_rows(db,m,rid,sec))
            def fetch(cursor):
                import itertools
                rows=list(itertools.islice(it,100))
                return dict(rows=rows,next=True if len(rows)==100 else None)
            yield route,sampled(fetch,route,samples)

def main():
    p=argparse.ArgumentParser();p.add_argument("--work",type=Path,required=True);p.add_argument("--output",type=Path,required=True);a=p.parse_args()
    here=Path(__file__).parent;a.work.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=a.work) as td:
        stage=Path(td);db,m,full_sha=selected(stage,"genre",read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"))
        try:
            receipt=attach_induction(db,m,full_sha,stage)
            project(db,m,full_sha,"genre",a.output,expected_fn=revised_expected,sources_fn=revision_sources,revision=receipt)
        finally:db.close()
if __name__=="__main__":main()
