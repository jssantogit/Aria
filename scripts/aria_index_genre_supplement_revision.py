#!/usr/bin/env python3
"""Fold the individually verified supplemental genre claims into the active induction.
Original bank is immutable. Exact new direct claims supersede older inferred rows;
explicit non-positive source votes suppress only inferred membership on that route.
All other earlier evidence remains intact. Context is not a genre assignment.
"""
import argparse,itertools,json,tempfile
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,read,require
from aria_index_restore import download,extract_exact
from aria_index_query_bank import QUERIES,FORMS,page,routes
from aria_index_static_projection import selected,expected,project,sampled
from aria_index_static_v2 import route_segment,get_page,PAGE
from aria_index_genre_revision import attach_induction,additions,GUARDS

KINDS = {
    "tracks": ("recording","recording","induced_recording","recording","route_recording","recording"),
    "artists": ("artist","artist","induced_artist","artist","route_artist","artist"),
    "groups": ("group","release_group","induced_group","release_group","route_release_group","release_group"),
}
DIRECT = ("reviewed_metallum_artist_genre","wikidata_artist_genre_claim",
          "musicbrainz_signed_artist_json_tag","musicbrainz_signed_community_tag")
DIRECT_SQL="("+",".join("'"+e+"'" for e in DIRECT)+")"

def attach_supplement(db,m,full_sha,stage,pins):
    archive=stage/"supplement.zip";download(pins["artifact"],archive)
    folder=stage/"supplement";extract_exact(archive,folder,{"supplement.sqlite","manifest.json"});archive.unlink()
    proof=read(folder/"manifest.json");path=folder/"supplement.sqlite"
    require(proof["scope"]=="specialist_signed_artist_recording_group_tags_complete_candidate_not_published"
      and proof["generation"]==m["generation"] and proof["full_proof_sha256"]==full_sha
      and proof["source_components"]=={k:m["components"][k] for k in ("base","bank")}
      and proof["database_sha256"]==pins["database_sha256"]==digest(path)
      and digest(folder/"manifest.json")==pins["manifest_sha256"]
      and proof["artist_json"] and proof["bridge"],"supplement lineage")
    db.execute("ATTACH DATABASE ? AS supp",(path.resolve().as_uri()+"?mode=ro&immutable=1",))
    actual={}
    for suffix in ("artist","recording","group"):
        for route,evidence,n in db.execute("SELECT route,evidence,count(*) FROM supp.supp_"+suffix+" GROUP BY route,evidence"):
            actual.setdefault(route,{}).setdefault(suffix,{})[evidence]=n
    require(actual==proof["counts"],"supplement counts")
    require(db.execute("SELECT count(*) FROM supp.source_claim").fetchone()[0]==proof["source_claims"],"source claim total")
    require(db.execute("SELECT count(*) FROM supp.source_claim WHERE entity IS NULL").fetchone()[0]==proof["unresolved_claims"],"unresolved source claim total")
    return dict(supplement_artifact=pins["artifact"],supplement_database_sha256=pins["database_sha256"],
                supplement_manifest_sha256=pins["manifest_sha256"],policy="original_bank_immutable_new_direct_over_inference_negative_suppresses_inference")

def old_guards():
    return {section:GUARDS[section]+f" AND NOT EXISTS(SELECT 1 FROM blocked_{suffix} z WHERE z.route=i.route AND z.entity=i.{oldfield})"
      for section,(suffix,kind,oldtable,oldfield,bank,bankfield) in KINDS.items()}

def extra_guard(section):
    suffix,kind,oldtable,oldfield,bank,bankfield=KINDS[section]
    return f"""NOT EXISTS(SELECT 1 FROM bank.{bank} b WHERE b.route=s.route AND b.{bankfield}=s.entity)
        AND NOT EXISTS(SELECT 1 FROM induction.{oldtable} i WHERE i.route=s.route AND i.{oldfield}=s.entity
          AND NOT EXISTS(SELECT 1 FROM blocked_{suffix} z WHERE z.route=i.route AND z.entity=i.{oldfield}))
        AND NOT EXISTS(SELECT 1 FROM supp.source_claim n WHERE n.route=s.route AND n.kind='{kind}' AND n.entity=s.entity AND n.votes<=0)"""

def prepare(db):
    # Only TEMP tables are writable. All source connections were attached immutable.
    prior=db.execute("PRAGMA query_only").fetchone()[0]
    db.execute("PRAGMA query_only=OFF")
    stats={}
    try:
        for section,(suffix,kind,oldtable,oldfield,bank,bankfield) in KINDS.items():
            db.executescript(f"""
              CREATE TEMP TABLE blocked_{suffix}(route TEXT,entity INTEGER,PRIMARY KEY(route,entity)) WITHOUT ROWID;
              INSERT INTO blocked_{suffix} SELECT route,entity FROM supp.supp_{suffix} WHERE evidence IN {DIRECT_SQL};
              INSERT OR IGNORE INTO blocked_{suffix} SELECT route,entity FROM supp.source_claim
                 WHERE kind='{kind}' AND entity IS NOT NULL AND votes<=0;
            """)
            # Count only previously published inferred rows, not original bank rows.
            stats[section]=dict(prior_inferred_overridden_or_excluded=db.execute(
                f"""SELECT count(*) FROM blocked_{suffix} z JOIN induction.{oldtable} i
                ON i.route=z.route AND i.{oldfield}=z.entity WHERE {GUARDS[section]}""").fetchone()[0],
              supplemental_rows=db.execute(f"SELECT count(*) FROM supp.supp_{suffix} s WHERE "+extra_guard(section)).fetchone()[0])
        db.commit()
    finally:
        db.execute("PRAGMA query_only="+("ON" if prior else "OFF"))
    return stats

CONTEXT_GUARD="""NOT EXISTS(SELECT 1 FROM induction.induced_recording i
    WHERE i.route=x.route AND i.recording=x.recording
      AND NOT EXISTS(SELECT 1 FROM blocked_recording z WHERE z.route=i.route AND z.entity=i.recording))
    AND NOT EXISTS(SELECT 1 FROM supp.supp_recording s WHERE s.route=x.route AND s.entity=x.recording
      AND NOT EXISTS(SELECT 1 FROM supp.source_claim n WHERE n.route=s.route AND n.kind='recording' AND n.entity=s.entity AND n.votes<=0))"""

def context_queries():
    q=dict(QUERIES)
    for sec in ("related_releases","related_artists"):
        old=q[sec];require(old.count(" ORDER BY x.recording LIMIT ?")==1,"context query contract")
        q[sec]=old.replace(" ORDER BY x.recording LIMIT ?"," AND "+CONTEXT_GUARD+" ORDER BY x.recording LIMIT ?")
    return q

def supplemental_rows(db,route,section):
    if section=="tracks":
        sql="""SELECT r.mbid,r.title,c.name credit,r.duration_ms,
          CASE WHEN s.evidence IN """+DIRECT_SQL+""" THEN coalesce(s.source_votes,0) ELSE 0 END direct_votes,
          0 prior_confirmed,s.evidence,s.source_votes,s.artist_mbid inferred_artist_mbid
          FROM supp.supp_recording s JOIN base.disc_recording r ON r.id=s.entity AND r.mbid=s.mbid
          JOIN base.disc_credit c ON c.id=r.credit_id WHERE s.route=? AND """+extra_guard("tracks")+" ORDER BY s.entity"
        ns="musicbrainz_recording"
    elif section=="artists":
        sql="""SELECT a.mbid,a.name title,
          CASE WHEN s.evidence IN """+DIRECT_SQL+""" THEN coalesce(s.source_votes,0) ELSE 0 END direct_votes,
          s.evidence inference_class,p.support inference_support,p.sample inference_sample,p.agreement_bp,s.evidence,s.source_votes
          FROM supp.supp_artist s JOIN base.disc_artist a ON a.id=s.entity AND a.mbid=s.mbid
          LEFT JOIN supp.artist_support p ON p.route=s.route AND p.artist=s.entity
          WHERE s.route=? AND """+extra_guard("artists")+" ORDER BY s.entity"
        ns="musicbrainz_artist"
    elif section in FORMS:
        sql="""SELECT g.mbid,g.title,c.name credit,t.name primary_type,g.first_year,g.first_month,g.first_day,
          CASE WHEN s.evidence IN """+DIRECT_SQL+""" THEN coalesce(s.source_votes,0) ELSE 0 END direct_votes,
          s.evidence,s.source_votes,s.artist_mbid inferred_artist_mbid
          FROM supp.supp_group s JOIN base.disc_group g ON g.id=s.entity AND g.mbid=s.mbid
          JOIN base.disc_credit c ON c.id=g.credit_id LEFT JOIN base.disc_group_type t ON t.id=g.primary_type
          WHERE s.route=? AND """+extra_guard("groups")+" AND "+FORMS[section]+" ORDER BY s.entity"
        ns="musicbrainz_release_group"
    else:return
    for row in db.execute(sql,(route,)):
        result=dict(row);result["identity"]=dict(namespace=ns,id=str(UUID(bytes=result.pop("mbid"))))
        if "inferred_artist_mbid" in result:
            value=result.pop("inferred_artist_mbid")
            if value is not None:result["inferred_artist_mbid"]=str(UUID(bytes=value))
        yield result

def merged_rows(db,m,route,section):
    cursor=None;q=context_queries()
    while True:
        p=page(db,m,route,section,100,cursor,queries=q)
        yield from p["rows"]
        cursor=p["next"]
        if cursor is None:break
        require(bool(p["rows"]),"empty continuation")
    yield from additions(db,route,section,old_guards())
    yield from supplemental_rows(db,route,section)

def merged_expected(db,family):
    require(family=="genre","genre only");out=expected(db,family);old=old_guards()
    def adjust(section,sql,sign=1):
        for route,n in db.execute(sql):
            key="genre/"+route_segment(route)+"/"+section
            require(key in out,"unknown supplement route");out[key]+=sign*n;require(out[key]>=0,"negative count")
    for section,(suffix,kind,oldtable,oldfield,bank,bankfield) in KINDS.items():
        if section=="groups":
            for sec,cond in FORMS.items():
                adjust(sec,f"SELECT i.route,count(*) FROM induction.{oldtable} i JOIN base.disc_group g ON g.id=i.{oldfield} LEFT JOIN base.disc_group_type t ON t.id=g.primary_type WHERE "+old[section]+" AND "+cond+" GROUP BY i.route")
                adjust(sec,f"SELECT s.route,count(*) FROM supp.supp_{suffix} s JOIN base.disc_group g ON g.id=s.entity LEFT JOIN base.disc_group_type t ON t.id=g.primary_type WHERE "+extra_guard(section)+" AND "+cond+" GROUP BY s.route")
        else:
            adjust(section,f"SELECT i.route,count(*) FROM induction.{oldtable} i WHERE "+old[section]+" GROUP BY i.route")
            adjust(section,f"SELECT s.route,count(*) FROM supp.supp_{suffix} s WHERE "+extra_guard(section)+" GROUP BY s.route")
    # Disjoint union of effective old inference and actual supplemental additions.
    for section,cond in (("related_releases","x.tagged_official_groups>0"),("related_artists","x.tagged_official_groups=0 AND x.solo_artist IS NOT NULL")):
        adjust(section,"SELECT x.route,count(*) FROM mbctx.route_recording_context x JOIN induction.induced_recording i ON i.route=x.route AND i.recording=x.recording WHERE x.existing_recording_membership=0 AND "+cond+" AND "+old["tracks"]+" GROUP BY x.route",-1)
        adjust(section,"SELECT x.route,count(*) FROM mbctx.route_recording_context x JOIN supp.supp_recording s ON s.route=x.route AND s.entity=x.recording WHERE x.existing_recording_membership=0 AND "+cond+" AND "+extra_guard("tracks")+" GROUP BY x.route",-1)
    return out

BASE_FOCUS=("progressive metal","technical death metal","death metal","djent","vocal jazz","v-pop","t-pop","k-pop","j-pop")
METAL_FOCUS=("progressive death metal","raw black metal")

def capture_track_probes(rows,route,label,probes):
    checks=probes.setdefault(route,{})
    for index,row in enumerate(rows):
        evidence=row["evidence"]
        category=("inferred" if evidence.startswith("inferred_from_") else
                  "signed" if evidence=="musicbrainz_signed_community_tag" and label in METAL_FOCUS else None)
        if category and category not in checks:
            checks[category]=dict(page=index//PAGE,row=index%PAGE,identity=row["identity"],evidence=evidence)
        yield row

def merged_sources(db,m,family,samples,probes=None):
    for item in routes(db):
        rid=item["id"]
        for sec in QUERIES:
            route="genre/"+route_segment(rid)+"/"+sec
            label=item["title"].casefold()
            rows=merged_rows(db,m,rid,sec)
            if probes is not None and sec=="tracks" and label in BASE_FOCUS+METAL_FOCUS:
                rows=capture_track_probes(rows,route,label,probes)
            it=iter(rows)
            def fetch(cursor):
                rows=list(itertools.islice(it,100))
                return dict(rows=rows,next=True if len(rows)==100 else None)
            yield route,sampled(fetch,route,samples)

def main():
    p=argparse.ArgumentParser();p.add_argument("--work",type=Path,required=True);p.add_argument("--output",type=Path,required=True);p.add_argument("--supplement-pins",type=Path,required=True);a=p.parse_args()
    pins=read(a.supplement_pins);here=Path(__file__).parent;a.work.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=a.work) as td:
        stage=Path(td);db,m,full_sha=selected(stage,"genre",read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"))
        try:
            receipt=attach_induction(db,m,full_sha,stage);receipt.update(attach_supplement(db,m,full_sha,stage,pins))
            receipt["merge_counts"]=prepare(db)
            print("ARIA_GENRE_SUPPLEMENT_MERGE "+json.dumps(receipt,sort_keys=True),flush=True)
            probes={}
            project(db,m,full_sha,"genre",a.output,expected_fn=merged_expected,
                    sources_fn=lambda db,m,family,samples:merged_sources(db,m,family,samples,probes),revision=receipt)
            root=read(a.output/"catalog-root-v2.json")
            for label in BASE_FOCUS+METAL_FOCUS:
                segment=root["provenance"]["genre_routes"][label]
                route="genre/"+segment+"/tracks"
                require(set(probes[route])==({"inferred","signed"} if label in METAL_FOCUS else {"inferred"}),"required evidence "+route)
                for probe in probes[route].values():
                    page0=get_page(a.output,root,route,dict(generation=root["generation"],route=route,page=probe["page"]))
                    row=page0["rows"][probe["row"]]
                    require(row["identity"]==probe["identity"] and row["evidence"]==probe["evidence"],"evidence roundtrip")
            proof=read(a.output/"projection-proof.json")
            proof["supplement_evidence_probes"]=probes
            (a.output/"projection-proof.json").write_text(json.dumps(proof,sort_keys=True)+"\n")
            print("ARIA_GENRE_SUPPLEMENT_EVIDENCE "+json.dumps(probes,sort_keys=True),flush=True)
        finally:db.close()
if __name__=="__main__":main()
