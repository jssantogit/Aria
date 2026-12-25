#!/usr/bin/env python3
"""Gap source metadata pilot, never requests source media or scraped databases.
Wikidata CC0 external IDs and DOREMUS CC-BY 4.0 explicitly linked identifiers.
"""
import argparse
import json
import re
import time
from collections import Counter, defaultdict
from pathlib import Path
from urllib.parse import urlencode, urlsplit, unquote
from aria_index_catalog_mb_client import MusicBrainzClient
from aria_index_specialist_metadata_pilot import get_json, mbid
from aria_index_specialist_registry import sample_source, evaluate, build_graph

SPECS=[
    ("african_music_library","artist","P12925","africanmusiclibrary.org","/artist/"),
    ("african_music_library","band","P13832","africanmusiclibrary.org","/band/"),
    ("triple_j_unearthed","artist","P10249","abc.net.au","/triplejunearthed/artist/"),
]
DOR_LICENSE="https://data.doremus.org/"

def safe_id(ext):
    if not isinstance(ext,str) or len(ext)>512 or not re.fullmatch(r"(?:[A-Za-z0-9._~+-]|%[0-9A-Fa-f]{2})+",ext):
        return False
    decoded=unquote(ext)
    return decoded not in {".",".."} and not any(c in decoded for c in "/\\?#") and all(ord(c)>=32 and ord(c)!=127 for c in decoded)

def spec_from(rec):
    source,kind,prop,host,path=rec
    ident=r"(?:[A-Za-z0-9._~+-]|%[0-9A-Fa-f]{2})+" if source=="african_music_library" else r"[a-z]+(?:-[a-z0-9]+)*"
    return {"id":source,"property":prop,"role":"artist_candidate","hosts":[host],
            "path_pattern":re.escape(path)+"("+ident+")/?","id_pattern":ident,"namespace":kind}

def wd_pilot(client):
    outcomes={}; rows=[]
    for spec in map(spec_from,SPECS):
        key=spec["id"]+"/"+spec["namespace"]
        status,qids=sample_source(spec)
        outcome={"query":status,"sample_qids":len(qids),"property":spec["property"]}
        current=[]
        if qids:
            state,body=get_json("https://www.wikidata.org/w/api.php?"+urlencode(
                {"action":"wbgetentities","ids":"|".join(qids),"props":"claims","format":"json"}))
            outcome["entities"]=state
            for qid in qids:
                entity=(body or {}).get("entities",{}).get(qid)
                if not entity or entity.get("id")!=qid:
                    current.append({"qid":qid,"source":spec["id"],"status":"wd_entity_unavailable"})
                    continue
                result=evaluate(spec,qid,entity,client)
                if result.get("status")=="corroborated":
                    if not safe_id(result["source_id"]):
                        result["status"]="unsafe_identifier"
                    else:
                        result["source_id"]=spec["namespace"]+"/"+result["source_id"]
                        result["origin"]="gap_wikidata_pilot"
                current.append(result)
        rows+=current
        outcome["statuses"]=dict(Counter(r["status"] for r in current))
        outcomes[key]=outcome
        time.sleep(1.2)
        print("SPECIALIST_GAP_PROPERTY",key,json.dumps(outcome,sort_keys=True),flush=True)
    graph,conflicts=build_graph(rows)
    return {"queries":outcomes,"nodes":graph,"conflicts":conflicts,
            "unresolved":[r for r in rows if r["status"]!="corroborated"]}

def exact_doremus(result):
    # Only exact owl:sameAs from the documented dataset, no title-only joins.
    links=defaultdict(set)
    for row in result:
        src=row.get("source",{}); target=row.get("mb",{})
        if src.get("type")!="uri" or target.get("type")!="uri": continue
        a=urlsplit(src["value"]); b=urlsplit(target["value"])
        if a.scheme not in {"http","https"} or a.netloc!="data.doremus.org" or a.query or a.fragment:
            continue
        if b.scheme not in {"http","https"} or b.netloc!="musicbrainz.org" or b.query or b.fragment: continue
        items=b.path.strip("/").split("/")
        if len(items)!=2 or items[0] not in {"work","recording","release"} or not mbid(items[1]):
            continue
        if not re.fullmatch(r"/[a-z-]+/[0-9a-f-]{36}",a.path):
            continue
        links[a.path].add(tuple(items))
    return [{"source_id":s,"entity":list(ids)[0][0],"mbid":list(ids)[0][1]} for s,ids in sorted(links.items()) if len(ids)==1],sum(len(x)>1 for x in links.values())

def doremus(client):
    q="""PREFIX owl: <http://www.w3.org/2002/07/owl#>
SELECT DISTINCT ?source ?mb WHERE {
    ?source owl:sameAs ?mb .
    FILTER(STRSTARTS(STR(?source), "http://data.doremus.org/") || STRSTARTS(STR(?source), "https://data.doremus.org/"))
    FILTER(REGEX(STR(?mb), "^https?://musicbrainz[.]org/(work|recording|release)/"))
} ORDER BY ?source ?mb LIMIT 24"""
    status,body=get_json("https://data.doremus.org/sparql?"+urlencode({"query":q,"format":"application/sparql-results+json"}))
    raw=(body or {}).get("results",{}).get("bindings",[])
    if len(raw)>24: raise ValueError("DOREMUS query cap")
    edges,collisions=exact_doremus(raw)
    out=[]
    for e in edges:
        state,remote,_=client.get(f'{e["entity"]}/{e["mbid"]}?fmt=json',retries=1)
        out.append({**e,"source":"doremus","status":"corroborated_exact_id" if remote and remote.get("id")==e["mbid"] else "mb_unavailable_or_conflict","mb_http":state})
    return {"query":status,"raw_rows":len(raw),"conflicts":collisions,"rows":out,"license":"CC BY 4.0, DOREMUS project, "+DOR_LICENSE}

def main():
    p=argparse.ArgumentParser()
    p.add_argument("--cache",type=Path,required=True);p.add_argument("--output",type=Path,required=True)
    a=p.parse_args()
    client=MusicBrainzClient(a.cache)
    wd=wd_pilot(client); dor=doremus(client)
    result={"scope":"identity_hints_only_no_genre_or_runtime_admission","wikidata":wd,"doremus":dor}
    a.output.write_text(json.dumps(result,indent=2)+"\n")
    print("SPECIALIST_GAP_SUMMARY",json.dumps({"queries":wd["queries"],"artist_nodes":len(wd["nodes"]),
        "source_edges":dict(Counter(e["source"] for n in wd["nodes"] for e in n["edges"])),
        "conflicts":len(wd["conflicts"]),"doremus_query":dor["query"],"doremus_raw":dor["raw_rows"],
        "doremus_statuses":dict(Counter(r["status"] for r in dor["rows"]))},sort_keys=True))

if __name__=="__main__": main()
