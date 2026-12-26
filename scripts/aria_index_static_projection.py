#!/usr/bin/env python3
"""Generate complete independently reconciled static catalog and genre families.
Only selected authenticated components are restored, reducing peak runner disk.
"""
import argparse,collections,json,sqlite3,tempfile
from pathlib import Path
from aria_source_index import digest,read,require
from aria_index_restore import fetch,validate_proofs
from aria_index_query_bank import ALL_COMPONENTS,QUERIES,page,routes
from aria_index_global_catalog_query import SECTIONS,page_catalog
from aria_index_static_v2 import build,get_page,route_segment,PAGE
from aria_index_paged_catalog import enc,sha

NEEDED={"catalog":("base","editions"),"genre":("base","bank","mbctx","dcctx")}
CATALOG_COUNTS={
 "recordings":"SELECT COUNT(*) FROM base.disc_recording WHERE is_video=0",
 "videos":"SELECT COUNT(*) FROM base.disc_recording WHERE is_video=1",
 "artists":"SELECT COUNT(*) FROM base.disc_artist",
 "release_groups":"SELECT COUNT(*) FROM base.disc_group",
 "discogs_artists":"SELECT COUNT(*) FROM base.dc_artist",
 "discogs_releases":"SELECT COUNT(*) FROM base.dc_release",
 "discogs_titles":"SELECT COUNT(*) FROM base.dc_candidate",
 "official_editions":"SELECT COUNT(*) FROM editions.edition",
}
GENRE_COUNTS={
 "tracks":"SELECT route,COUNT(*) FROM bank.route_recording GROUP BY route",
 "artists":"SELECT route,COUNT(*) FROM bank.route_artist GROUP BY route",
 "related_releases":"SELECT route,COUNT(*) FROM mbctx.route_recording_context WHERE existing_recording_membership=0 AND tagged_official_groups>0 GROUP BY route",
 "related_artists":"SELECT route,COUNT(*) FROM mbctx.route_recording_context WHERE existing_recording_membership=0 AND tagged_official_groups=0 AND solo_artist IS NOT NULL GROUP BY route",
 "discogs_releases":"SELECT route,COUNT(*) FROM dcctx.dc_route_release GROUP BY route",
 "discogs_titles":"SELECT route,COUNT(*) FROM dcctx.dc_route_candidate_context GROUP BY route",
}
FORMS_SQL="""SELECT x.route,
 CASE WHEN lower(coalesce(t.name,''))='album' THEN 'albums'
 WHEN lower(coalesce(t.name,'')) IN ('single','ep') THEN 'singles_eps' ELSE 'other_releases' END kind,COUNT(*)
 FROM bank.route_release_group x JOIN base.disc_group g ON g.id=x.release_group
 LEFT JOIN base.disc_group_type t ON t.id=g.primary_type GROUP BY x.route,kind"""

def selected(stage,family,pins,proof_pins):
    receipt=fetch(proof_pins["full"],stage,"full-receipt",{"full-proof.json","receipt-pins.json"})
    cat=fetch(proof_pins["global"],stage,"global-receipt",{"global-catalog-proof.json"})
    fullpath=receipt/"full-proof.json";full=read(fullpath);glob=read(cat/"global-catalog-proof.json")
    require(glob["full_package_proof_sha256"]==digest(fullpath),"global/full proof mismatch")
    gen=validate_proofs(full,glob,pins)
    db=sqlite3.connect(":memory:");db.row_factory=sqlite3.Row
    try:
        for k in NEEDED[family]:
            filename,scope=ALL_COMPONENTS[k];folder=fetch(pins[k],stage,k,{filename,"manifest.json"})
            p=folder/filename;m=read(folder/"manifest.json");proof=full["components"][k]
            require(proof["filename"]==filename and proof["database_sha256"]==m["database_sha256"]==digest(p) and proof["manifest_sha256"]==digest(folder/"manifest.json") and proof["scope"]==m["scope"],"component lineage")
            if scope:require(m["scope"]==scope,"scope")
            db.execute("ATTACH DATABASE ? AS "+k,(p.resolve().as_uri()+"?mode=ro&immutable=1",))
        db.execute("PRAGMA query_only=ON")
        return db,full,digest(fullpath)
    except Exception:db.close();raise

def expected(db,family):
    if family=="catalog":
        require(set(CATALOG_COUNTS)==set(SECTIONS),"catalog sections diverged")
        return {"catalog/"+section:db.execute(sql).fetchone()[0] for section,sql in CATALOG_COUNTS.items()}
    route_ids=[x["id"] for x in routes(db)]
    out={"genre/"+route_segment(r)+"/"+sec:0 for r in route_ids for sec in QUERIES}
    for sec,sql in GENRE_COUNTS.items():
        for r,n in db.execute(sql):
            key="genre/"+route_segment(r)+"/"+sec;require(key in out,"unknown route");out[key]=n
    for r,sec,n in db.execute(FORMS_SQL):
        key="genre/"+route_segment(r)+"/"+sec;require(key in out,"unknown release route");out[key]=n
    return out

def sampled(fn,route,samples):
    cursor=None;count=0;chunk=[];first=None;last=None
    while True:
        p=fn(cursor)
        for row in p["rows"]:
            chunk.append(row);count+=1
            if len(chunk)==PAGE:
                last=sha(enc(chunk))
                if first is None:first=last
                chunk=[]
            yield row
        cursor=p["next"]
        if cursor is None:break
        require(bool(p["rows"]),"empty continuation")
    if chunk:
        last=sha(enc(chunk))
        if first is None:first=last
    samples[route]=dict(count=count,first=first,last=last)

def sources(db,m,family,samples):
    if family=="catalog":
        for sec in SECTIONS:
            route="catalog/"+sec
            yield route,sampled(lambda c:page_catalog(db,m,sec,100,c),route,samples)
    else:
        for item in routes(db):
            rid=item["id"]
            for sec in QUERIES:
                route="genre/"+route_segment(rid)+"/"+sec
                yield route,sampled(lambda c:page(db,m,rid,sec,100,c),route,samples)

def project(db,m,full_sha,family,output,expected_fn=expected,sources_fn=sources,revision=None):
    exp=expected_fn(db,family);samples={}
    metadata=dict(family=family,source_generation=m["generation"],full_proof_sha256=full_sha,
                  components={k:m["components"][k] for k in NEEDED[family]})
    if family=="genre":
        from uuid import UUID
        labels=collections.defaultdict(set)
        for r in db.execute("SELECT id,title,genre_mbid FROM bank.route ORDER BY id"):
            segment=route_segment(r["id"])
            for label in (r["id"],r["title"],r["title"].casefold(),str(UUID(bytes=r["genre_mbid"])) if r["genre_mbid"] else None):
                if label:
                    labels[label].add(segment)
        metadata["genre_routes"]={label:next(iter(ids)) for label,ids in labels.items() if len(ids)==1}
        metadata["ambiguous_genre_labels"]=sorted(label for label,ids in labels.items() if len(ids)>1)
    if revision is not None:
        require(family=="genre","revision family")
        metadata["genre_revision"]=revision
    root=build(output,m["generation"],sources_fn(db,m,family,samples),metadata)
    got={k:v["count"] for k,v in samples.items()}
    require(exp==got,"independent source count mismatch")
    require(root["route_count"]==sum(v>0 for v in exp.values()),"route count")
    for route,s in samples.items():
        first=get_page(output,root,route)
        n=s["count"];require(first["total"]==n,"static route total")
        if n:
            require(sha(enc(first["rows"]))==s["first"],"first page metadata mismatch")
            tail=get_page(output,root,route,dict(generation=root["generation"],route=route,page=(n-1)//PAGE))
            require(tail["next"] is None and sha(enc(tail["rows"]))==s["last"],"last page metadata mismatch")
        else:require(first["next"] is None and not first["rows"],"empty route")
    for name,a in root["assets"].items():
        require((output/name).stat().st_size==a["size"] and digest(output/name)==a["sha256"],"pack digest")
    totals=collections.Counter()
    for route,n in got.items():totals[route.split("/")[-1]]+=n
    proof=dict(scope="complete_static_projection_reconciled_not_published",generation=m["generation"],family=family,
         full_proof_sha256=full_sha,root_sha256=digest(output/"catalog-root-v2.json"),route_counts=got,
         independent_counts_equal=True,first_and_last_verified=len(samples),section_totals=dict(totals),
         total_rows=sum(got.values()),packs=len(root["assets"]),bytes=sum(x["size"] for x in root["assets"].values()))
    if revision is not None:proof["genre_revision"]=revision
    (output/"projection-proof.json").write_text(json.dumps(proof,sort_keys=True)+"\n")
    print("ARIA_STATIC_REAL "+json.dumps({k:v for k,v in proof.items() if k!="route_counts"},sort_keys=True),flush=True)
    return proof

def main():
    p=argparse.ArgumentParser();p.add_argument("--family",choices=NEEDED,required=True);p.add_argument("--work",type=Path,required=True);p.add_argument("--output",type=Path,required=True);a=p.parse_args()
    here=Path(__file__).parent;a.work.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=a.work) as td:
        db,m,fsha=selected(Path(td),a.family,read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"))
        try:project(db,m,fsha,a.family,a.output)
        finally:db.close()
if __name__=="__main__":main()
