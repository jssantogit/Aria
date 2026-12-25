#!/usr/bin/env python3
"""Registry-driven offline specialist identity graph pilot (no app-side fanout).
The graph contains provenance-bearing artist/authority hints, not genre grants.
Only Wikidata and MusicBrainz metadata are queried, using bounded rate limits.
"""
import argparse
import hashlib
import json
import re
import tempfile
import time
from collections import Counter, defaultdict
from pathlib import Path
from urllib.parse import urlencode, urlsplit
from aria_index_catalog_mb_client import MusicBrainzClient
from aria_index_specialist_metadata_pilot import get_json, linked_urls, wd_link, mbid, apple_hint
from aria_index_specialist_prepare_ams import claim_values
from aria_index_specialist_index_overlap import analyze
from stage_musicbrainz_index_assets import stage

CAP = 12
QID = re.compile(r"Q[1-9][0-9]*")
PROP = re.compile(r"P[1-9][0-9]*")


def validate_registry(doc):
    if doc.get("schema") != 1 or not 1 <= len(doc["sources"]) <= 256:
        raise ValueError("registry schema")
    seen=set()
    for s in doc["sources"]:
        if not re.fullmatch(r"[a-z0-9_]+",s["id"]) or s["id"] in seen or not s["scope"] or not s["family"]:
            raise ValueError("source uniqueness/scope")
        seen.add(s["id"])
        for key in ("home","evidence_url"):
            p=urlsplit(s[key])
            if p.scheme not in {"http","https"} or not p.hostname or p.username or p.password:
                raise ValueError("registry URL")
        if s.get("pilot")=="wave1":
            if not PROP.fullmatch(s["property"]) or not s.get("hosts") or not s.get("role"):
                raise ValueError("invalid crosswalk")
            if re.compile(s["path_pattern"]).groups!=1:
                raise ValueError("crosswalk id capture")
            re.compile(s["id_pattern"])
    return doc["sources"]


def source_id(source,url):
    try:
        p=urlsplit(url)
        if p.scheme not in {"http","https"} or p.username or p.password or p.port:
            return None
        if (p.hostname or "").removeprefix("www.") not in source["hosts"]:
            return None
        path=p.path+("#"+p.fragment if source.get("fragment") and p.fragment else "")
        hit=re.fullmatch(source["path_pattern"],path)
        if not hit or not re.fullmatch(source["id_pattern"],hit.group(1)):
            return None
        return hit.group(1)
    except (ValueError,TypeError):
        return None


def sample_source(source):
    prop=source["property"]
    if not PROP.fullmatch(prop): raise ValueError("property")
    # Require a MusicBrainz artist identity; sources with work/person mixed IDs
    # are filtered by reviewed distinct entity scope before the quota.
    extra=""
    if source["id"]=="rism": extra='FILTER(STRSTARTS(STR(?ext), "people/"))'
    if source["id"]=="cravo_albin": extra='FILTER(STRSTARTS(STR(?ext), "artista/") || STRSTARTS(STR(?ext), "grupo/"))'
    query=f"""SELECT DISTINCT ?item WHERE {{
      ?item wdt:{prop} ?ext; wdt:P434 ?mb .
      {extra}
    }} ORDER BY ?item LIMIT {CAP}"""
    status,body=get_json("https://query.wikidata.org/sparql?"+urlencode({"query":query,"format":"json"}))
    if not body: return status,[]
    qids=sorted({r.get("item",{}).get("value","").rsplit("/",1)[-1] for r in body.get("results",{}).get("bindings",[])})
    qids=[q for q in qids if QID.fullmatch(q)]
    if len(qids)>CAP: raise ValueError("query cap")
    return status,qids


def evaluate(source,qid,entity,mb):
    row={"source":source["id"],"qid":qid,"role":source["role"]}
    source_ids=claim_values(entity,source["property"])
    artists=claim_values(entity,"P434")
    if len(source_ids)!=1 or len(artists)!=1:
        return {**row,"status":"ambiguous_or_missing_claim"}
    ext=next(iter(source_ids)); identity=next(iter(artists))
    if not re.fullmatch(source["id_pattern"],ext) or not mbid(identity):
        return {**row,"status":"wrong_scope_or_identifier"}
    status,artist,_=mb.get(f"artist/{identity}?fmt=json&inc=url-rels+genres+tags",retries=1)
    row.update({"mb_http":status,"source_id":ext})
    if not artist:
        return {**row,"status":"mb_unavailable"}
    if artist.get("id")!=identity:
        return {**row,"status":"mb_redirect_or_conflict"}
    urls=linked_urls(artist)
    direct={s for s in (source_id(source,u) for u in urls) if s}
    reciprocal=any(wd_link(u,qid) for u in urls)
    if direct-{ext}: return {**row,"status":"source_id_conflict"}
    if ext not in direct and not reciprocal:
        return {**row,"status":"not_corroborated"}
    genres=sorted({r["name"] for r in artist.get("genres",[]) if r.get("name") and int(r.get("count") or 0)>0})
    return {**row,"status":"corroborated","mbid":identity,"mb_name":artist.get("name",""),
            "source_backlink":ext in direct,"wikidata_backlink":reciprocal,
            "artist_genres":genres,"apple_hint":any(apple_hint(u) for u in urls),
            "origin":"wave1_current"}


def prior_rows(pilot):
    out=[]
    for row in pilot["artists"]:
        if row.get("status")!="corroborated" or len(row.get("source_ids",[]))!=1 or not mbid(row.get("mbid")):
            continue
        if row["source"]=="vocadb" and not row.get("vocadb_metadata",{}).get("musical_candidate"):
            continue
        if not (row.get("source_backlink") or row.get("wikidata_backlink")):
            continue
        out.append({"source":row["source"],"qid":row["qid"],"role":"artist_candidate",
                    "source_id":row["source_ids"][0],"mbid":row["mbid"],"mb_name":row.get("mb_name",""),
                    "status":"corroborated","source_backlink":row["source_backlink"],
                    "wikidata_backlink":row["wikidata_backlink"],
                    "artist_genres":row.get("mb_genres",[]),"apple_hint":row.get("apple_artist_link",False),
                    "origin":"prior_pilot_51692678933"})
    return out


def build_graph(rows):
    valid=[r for r in rows if r.get("status")=="corroborated"]
    claims=defaultdict(set); qids=defaultdict(set); qid_mbids=defaultdict(set)
    for r in valid:
        claims[(r["source"],r["source_id"])].add(r["mbid"])
        qids[r["mbid"]].add(r["qid"])
        qid_mbids[r["qid"]].add(r["mbid"])
    excluded=[]
    by_artist=defaultdict(list)
    seen=set()
    for r in valid:
        key=(r["source"],r["source_id"],r["mbid"])
        if len(claims[key[:2]])!=1 or len(qids[r["mbid"]])!=1 or len(qid_mbids[r["qid"]])!=1:
            excluded.append({"source":r["source"],"source_id":r["source_id"],"status":"graph_identity_collision"})
            continue
        if key not in seen:
            by_artist[r["mbid"]].append(r); seen.add(key)
    graph=[]
    for identity,edges in sorted(by_artist.items()):
        edges=sorted(edges,key=lambda x:(x["source"],x["source_id"]))
        origins={s["origin"] for s in edges}
        graph.append({"mbid":identity,"qid":edges[0]["qid"],"sources":sorted({s["source"] for s in edges}),
                      "roles":sorted({s["role"] for s in edges}),
                      "authority_only":all(s["role"].endswith("only") for s in edges),
                      "fresh": "wave1_current" in origins, "edges":edges,
                      "recording_genre_admitted":False,"storefront_availability":"not_evaluated"})
    return graph,excluded


def audit(registry,pilot,cache):
    sources=validate_registry(registry)
    client=MusicBrainzClient(cache)
    rows=[]; reports={}
    for source in (s for s in sources if s.get("pilot")=="wave1"):
        status,qids=sample_source(source)
        report={"wd_status":status,"sample_qids":len(qids)}
        current=[]
        if qids:
            wstatus, wd = get_json("https://www.wikidata.org/w/api.php?"+urlencode({
                "action":"wbgetentities","ids":"|".join(qids),"props":"claims","format":"json"}))
            report["wd_entities_status"]=wstatus
            for qid in qids:
                entity=(wd or {}).get("entities",{}).get(qid)
                if not entity or entity.get("id")!=qid:
                    current.append({"source":source["id"],"qid":qid,"status":"wd_entity_unavailable"})
                else:
                    current.append(evaluate(source,qid,entity,client))
        reports[source["id"]]={**report,"outcomes":dict(Counter(r["status"] for r in current))}
        rows+=current
        print("SPECIALIST_REGISTRY_SOURCE",source["id"],json.dumps(reports[source["id"]],sort_keys=True),flush=True)
        time.sleep(1.1)
    historic=prior_rows(pilot)
    graph,collisions=build_graph(historic+rows)
    jazz=[{"release_group_mbid":r["release_group_mbid"],"source":"jazz_discography",
           "proof":"prior_official_label_catalog_title_credit"} for r in pilot["jazz_releases"]
          if r.get("status")=="confirmed_release_group" and mbid(r.get("release_group_mbid"))]
    stats={"registry_sources":len(sources),"families":len({s["family"] for s in sources}),
           "wave1_sources":len(reports),"wave1_observed":len(rows),
           "wave1_statuses":dict(Counter(r["status"] for r in rows)),
           "historic_source_rows":len(historic),"distinct_artist_or_authority_nodes":len(graph),
           "distinct_fresh_nodes":sum(r["fresh"] for r in graph),
           "authority_only_nodes":sum(r["authority_only"] for r in graph),
           "source_edges":sum(len(r["edges"]) for r in graph),
           "collision_rows":len(collisions),"jazz_release_group_nodes":len(jazz)}
    return {"schema":1,"scope":"candidate_identity_graph_not_production","checked_at":int(time.time()),
            "license_notice":"Wikidata structured claims CC0; MusicBrainz contributors: core CC0, supplementary CC BY-NC-SA 3.0. No direct external source content imported. Jazz discrete facts from Jazz Discography Project, GFDL 1.3+.",
            "stats":stats,"by_source":reports,"nodes":graph,"release_group_hints":jazz,"unresolved": [r for r in rows if r["status"]!="corroborated"]+collisions}


def main():
    p=argparse.ArgumentParser(description=__doc__)
    for name in ("registry","pilot","cache","bundle","trusted-key","output"):
        p.add_argument("--"+name,required=True,type=Path)
    a=p.parse_args()
    # Baseline authentication first. The study never changes its generation.
    with tempfile.TemporaryDirectory() as tmp:
        dst=Path(tmp)/"verified"
        now=int(time.time())
        stage(a.bundle,a.trusted_key,dst,now=now,allow_aged=True)
        result=audit(json.loads(a.registry.read_text()),json.loads(a.pilot.read_text()),a.cache)
        seeds={__import__("uuid").UUID(r["mbid"]):{"sources":r["sources"]} for r in result["nodes"]}
        overlap=analyze(dst/"musicbrainz-index",seeds,now)
        result["signed_index_overlap"]=overlap
        by_id={row["mbid"]:row for row in overlap["rows"]}
        result["stats"]["fresh_non_authority_absent_shards"]=sum(r["fresh"] and not r["authority_only"] and
            by_id[r["mbid"]]["status"]=="not_in_published_shards" for r in result["nodes"])
    result["registry_sha256"]=hashlib.sha256(a.registry.read_bytes()).hexdigest()
    a.output.write_text(json.dumps(result,ensure_ascii=False,indent=2)+"\n")
    print("SPECIALIST_REGISTRY_GRAPH",json.dumps(result["stats"],sort_keys=True))
    print("SPECIALIST_REGISTRY_OVERLAP",json.dumps({k:v for k,v in overlap.items() if k!="rows"},sort_keys=True))


if __name__=="__main__":
    main()
