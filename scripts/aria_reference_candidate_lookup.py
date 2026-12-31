#!/usr/bin/env python3
"""Unsigned exact-ID reference candidate lookup; never public admission.
Only conflict-free MB URL candidates with >=2 independent catalogs.
Reuse the existing static pack contract without signing or publishing it.
"""
import argparse,collections,itertools,json,sqlite3
from pathlib import Path
from aria_source_index import digest,require
from aria_index_static_v2 import build
from aria_index_static_lookup import route_for,exact_rows
from aria_reference_link_inventory import KINDS,PROVIDERS
SCOPE="unsigned_link_inventory_not_live_confirmation_not_public_admission"
NS={"artist":"musicbrainz_artist","recording":"musicbrainz_recording","release":"musicbrainz_release"}
EVIDENCE="independent_native_url_candidates_not_live_consensus"
def row(kind,key,mbid,raw):
    links=json.loads(raw)
    require(2<=len(links)<=3 and set(links)<=set(PROVIDERS),"candidate agreement")
    return dict(key=key,identity=dict(namespace=NS[kind],id=mbid),references=[
        dict(provider=p,native_id=links[p]) for p in sorted(links)],evidence=EVIDENCE)
def route_rows(db,counts,samples):
    db.executescript("""
        CREATE TEMP TABLE groups AS
          SELECT c.kind,c.mbid,json_group_object(c.provider,c.native_id) AS links
          FROM candidate_links c JOIN candidate_agreement a USING(kind,mbid)
          WHERE a.independent_links>=2 GROUP BY c.kind,c.mbid;
        CREATE UNIQUE INDEX temp.group_key ON groups(kind,mbid);
    """)
    for kind in KINDS:
        for family,provider,sql,args in [
            ("reference_mbid/"+kind,None,"SELECT mbid,mbid,links FROM groups WHERE kind=? ORDER BY mbid",(kind,)),
            *[("reference_native/"+kind+"/"+p,p,
               "SELECT c.native_id,c.mbid,g.links FROM candidate_links c JOIN groups g USING(kind,mbid) WHERE c.kind=? AND c.provider=? ORDER BY c.native_id",(kind,p)) for p in PROVIDERS]
        ]:
            source=(row(kind,key,mbid,raw) for key,mbid,raw in db.execute(sql,args))
            for route,items in itertools.groupby(source,lambda r:route_for(family,r["key"])):
                def counted():
                    for r in items:
                        counts[family]+=1
                        if counts[family]==1 or counts[family]%100000==0:
                            samples.append((family,r))
                        yield r
                yield route,counted()
            expected=db.execute("SELECT count(*) FROM ("+sql+")",args).fetchone()[0]
            require(counts[family]==expected,"candidate lookup row coverage "+family)
def project(database,summary,output):
    receipt=json.loads(summary.read_text())
    require(receipt["schema"]=="aria-reference-url-candidates-v1" and receipt["scope"]==SCOPE,"inventory scope")
    generation=digest(database)
    require(receipt["database_sha256"]==generation,"inventory digest")
    counts=collections.Counter();samples=[]
    db=sqlite3.connect(database.resolve().as_uri()+"?mode=ro&immutable=1",uri=True)
    try:
        root=build(output,generation,route_rows(db,counts,samples),
            dict(family="reference_candidates",source_snapshot=receipt["snapshot"],
                 source_inventory_sha256=generation,inventory_manifest_sha256=digest(summary),
                 scope=EVIDENCE,minimum_independent_candidate_links=2,
                 source_link_counts=receipt["counts"],publication="unsigned_not_active"))
        for family,r in samples:
            require(list(exact_rows(output,root,family,r["key"]))==[r],"lookup readback")
        for name,asset in root["assets"].items():
            require((output/name).stat().st_size==asset["size"] and digest(output/name)==asset["sha256"],"pack digest")
        proof=dict(scope=EVIDENCE,source_snapshot=receipt["snapshot"],inventory_sha256=generation,
            root_sha256=digest(output/"catalog-root-v2.json"),counts=dict(counts),
            samples_verified=len(samples),route_count=root["route_count"],packs=len(root["assets"]),
            bytes=sum(x["size"] for x in root["assets"].values()),public_admission=False)
        (output/"projection-proof.json").write_text(json.dumps(proof,sort_keys=True)+"\n")
        print("ARIA_REFERENCE_LOOKUP "+json.dumps(proof,sort_keys=True),flush=True)
        return root,proof
    finally:db.close()
if __name__=="__main__":
    p=argparse.ArgumentParser()
    for k in ("database","summary","output"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args();project(a.database,a.summary,a.output)
