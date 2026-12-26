#!/usr/bin/env python3
"""Early full-data verification of inherited sources and taxonomy facets."""
import argparse,hashlib,json,sqlite3
from pathlib import Path
from aria_source_index import digest,read,require
from aria_index_query_bank import stable_json
from aria_index_full_package_proof import prove_artist,prove_specialists,prove_facets

def main():
    p=argparse.ArgumentParser()
    for name in ("root","prior-proof","report"):p.add_argument("--"+name,type=Path,required=True)
    a=p.parse_args()
    filenames={"base":"aria-index.sqlite","bank":"route-bank.sqlite","graph":"taxonomy.sqlite"}
    manifests={k:read(a.root/k/"manifest.json") for k in filenames}
    prior=read(a.prior_proof)
    require(prior["scope"]=="nine_component_logical_source_package_proof_not_deployed","prior receipt scope")
    require(prior["generation"]==hashlib.sha256(stable_json(prior["components"])).hexdigest(),"prior receipt generation")
    require(manifests["base"]["scope"]=="global_musicbrainz_unified_candidate_not_production","MB base scope")
    require(manifests["bank"]["base_sha256"]==manifests["base"]["database_sha256"] and manifests["bank"]["snapshot"]==manifests["base"]["snapshot"],"bank lineage")
    require(manifests["graph"]["base_sha256"]==prior["components"]["base"]["database_sha256"],"unified graph lineage")
    for k in ("bank","graph"):
        require(manifests[k]["database_sha256"]==prior["components"][k]["database_sha256"] and
          digest(a.root/k/"manifest.json")==prior["components"][k]["manifest_sha256"],"prior component mismatch")
    pins={}
    for k,name in filenames.items():
        dbpath=a.root/k/name;md=manifests[k]
        require(digest(dbpath)==md["database_sha256"],"database checksum")
        pins[k]=dict(database_sha256=md["database_sha256"],manifest_sha256=digest(a.root/k/"manifest.json"),scope=md["scope"],filename=name)
    m=dict(generation=hashlib.sha256(stable_json(pins)).hexdigest(),components=pins,snapshot=manifests["base"]["snapshot"])
    with sqlite3.connect(":memory:") as db:
        db.row_factory=sqlite3.Row
        for k,name in filenames.items():db.execute("ATTACH DATABASE ? AS "+k,((a.root/k/name).resolve().as_uri()+"?mode=ro&immutable=1",))
        db.execute("PRAGMA query_only=ON")
        artist=prove_artist(db,m);print("ARIA_PILOT_ARTIST",json.dumps(artist,sort_keys=True),flush=True)
        sources=prove_specialists(db,m);print("ARIA_PILOT_SOURCES",json.dumps(sources["counts"],sort_keys=True),flush=True)
        facets=prove_facets(db,m);print("ARIA_PILOT_FACETS",json.dumps(facets,ensure_ascii=False,sort_keys=True),flush=True)
    a.report.write_text(json.dumps(dict(m,scope="inherited_source_and_taxonomy_pilot_not_full_package",prior_proof_sha256=digest(a.prior_proof),artist=artist,specialists=sources,facets=facets),sort_keys=True,ensure_ascii=False)+"\n")
if __name__=="__main__":main()
