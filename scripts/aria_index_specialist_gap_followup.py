#!/usr/bin/env python3
"""Independent gap-source audit, using CC0 references and minimal discrete facts.
No remote media, source-database bulk extraction, genre or playback inference.
"""
import argparse,json,re,time
from collections import Counter,defaultdict
from pathlib import Path
from urllib.parse import urlencode,urlsplit,parse_qs
from aria_index_catalog_mb_client import MusicBrainzClient
from aria_index_catalog_matching import fold,compact
from aria_index_specialist_metadata_pilot import get_json,mbid,linked_urls,wd_link
from aria_index_specialist_prepare_ams import claim_values
from aria_index_specialist_gap_pilot import exact_doremus

GAPS={"rap_music_guide","animethemes","circle_chart","doremus","discografia_brasileira","afrodisc","ama_mainz",
      "african_cassettes","african_center","samap","quebec_info_musique","45worlds","riddimguide","roots_archives",
      "country_music_hof","country_music_records"}
MB_PROPS={"artist":"P434","recording":"P4404","release":"P5813","release_group":"P436","work":"P435"}
HOSTS_EXTRA={"ama_mainz":["ama.ifeas.uni-mainz.de","ub.uni-mainz.de"],
             "circle_chart":["gaonchart.co.kr"],"rap_music_guide":["host.rapmusicguide.com"]}
CAP=12
PATHS={
    "rap_music_guide":{"release":r"/(?:cd|record|cassette)/[0-9]+/[^/]+/?"}, 
    "animethemes":{"artist":r"/artist/[^/]+/?"},
    "discografia_brasileira":{"artist":r"/artista/[0-9]+(?:/[^/]+)?/?","recording":r"/fonograma/[0-9]+(?:/[^/]+)?/?"},
    "45worlds":{"release":r"/(?:78rpm|vinyl|cd|cdsingle|cassette)/record/[^/]+/?"},
    "roots_archives":{"artist":r"/artist/[0-9]+/?"},
    # A riddim results page is not an individual recording or work.
    "doremus":{"work":r"/work/[0-9a-f-]{36}","recording":r"/recording/[0-9a-f-]{36}","release":r"/release/[0-9a-f-]{36}"},
}

def hosts(s):
    return sorted({urlsplit(s["home"]).hostname.removeprefix("www."),*HOSTS_EXTRA.get(s["id"],[])})

def trusted(url,s):
    try:
        p=urlsplit(url)
        if p.scheme not in {"http","https"} or p.username or p.password or p.port or (p.hostname or "").removeprefix("www.") not in hosts(s):
            return None
        if len(url)>2048 or any(ord(c)<32 for c in url): return None
        if s["id"]=="country_music_records" and not p.path.startswith("/book/48930"):return None
        if s["id"]=="ama_mainz" and p.hostname.removeprefix("www.")=="blogs.uni-mainz.de" and not p.path.startswith("/fb07-ifeas-ama-eng/"):return None
        return p
    except (ValueError,TypeError):return None

def exact_path(url,s,entity):
    p=trusted(url,s)
    if not p or p.fragment:return False
    pattern=PATHS.get(s["id"],{}).get(entity)
    if pattern and not p.query and re.fullmatch(pattern,p.path):return True
    return False

def lookup(client,entity,gid):
    return client.get(f"{entity.replace('_','-')}/{gid}?fmt=json&inc=url-rels",retries=1)

def query_wd(q):
    return get_json("https://query.wikidata.org/sparql?"+urlencode({"query":q,"format":"json"}))

def host_filter(s,var):
    h="|".join(re.escape(x) for x in hosts(s))
    # SPARQL string escaping via JSON; no untrusted query fragments.
    return f"FILTER(REGEX(STR(?{var}), {json.dumps('^https?://(www[.])?('+h+')/')}, \"i\"))"

def reference_query(s):
    values=" ".join(f'(wdt:{MB_PROPS[e]} "{e}")' for e in s["scope"] if e in MB_PROPS)
    # P973 pages, or described-by-source claims with explicit URL qualifiers/references.
    return f"""SELECT DISTINCT ?item ?entity ?mb ?url ?kind WHERE {{
      VALUES (?prop ?entity) {{ {values} }}
      {{
        ?item wdt:P973 ?url . BIND("described_at_url" AS ?kind)
      }} UNION {{
        ?item p:P1343 ?stmt . ?stmt pq:P2699 ?url . BIND("described_by_qualified_url" AS ?kind)
      }} UNION {{
        ?item p:P1343 ?stmt . ?stmt prov:wasDerivedFrom/pr:P854 ?url . BIND("described_by_reference_url" AS ?kind)
      }}
      {host_filter(s,"url")}
      ?item ?prop ?mb .
    }} ORDER BY ?item ?entity ?mb ?url LIMIT {CAP}"""

def val(r,key):
    return (r.get(key) or {}).get("value","")

def snak_value(snak):
    return (snak.get("datavalue") or {}).get("value")

def current_url(item,url,kind):
    if kind=="described_at_url":
        return any(r.get("rank")!="deprecated" and snak_value(r.get("mainsnak",{}))==url for r in item.get("claims",{}).get("P973",[]))
    for r in item.get("claims",{}).get("P1343",[]):
        if r.get("rank")=="deprecated":continue
        if kind=="described_by_qualified_url" and any(snak_value(x)==url for x in r.get("qualifiers",{}).get("P2699",[])):return True
        if kind=="described_by_reference_url" and any(snak_value(x)==url for ref in r.get("references",[]) for x in ref.get("snaks",{}).get("P854",[])):return True
    return False

def wd_source(client,s):
    status,body=query_wd(reference_query(s))
    raw=(body or {}).get("results",{}).get("bindings",[])
    if len(raw)>CAP:raise ValueError("WD sample cap")
    rows=[]
    # Re-read current claims instead of trusting a stale SPARQL join.
    qids=sorted({val(r,"item").rsplit("/",1)[-1] for r in raw if re.fullmatch(r"Q[1-9][0-9]*",val(r,"item").rsplit("/",1)[-1])})
    st,claims=get_json("https://www.wikidata.org/w/api.php?"+urlencode({"action":"wbgetentities","ids":"|".join(qids),"props":"claims","format":"json"})) if qids else ("not_needed",{})
    for r in raw:
        qid=val(r,"item").rsplit("/",1)[-1]; entity=val(r,"entity"); gid=val(r,"mb");url=val(r,"url")
        if not trusted(url,s) or entity not in s["scope"] or entity not in MB_PROPS or not mbid(gid):continue
        item=(claims or {}).get("entities",{}).get(qid,{})
        row={"source":s["id"],"qid":qid,"entity":entity,"mbid":gid,"source_url":url,"claim":val(r,"kind")}
        if claim_values(item,MB_PROPS[entity])!={gid} or not current_url(item,url,val(r,"kind")):
            rows.append({**row,"status":"missing_or_ambiguous_current_claim"});continue
        if not exact_path(url,s,entity):
            rows.append({**row,"status":"context_reference_only"});continue
        http,remote,_=lookup(client,entity,gid)
        if not remote or remote.get("id")!=gid:
            rows.append({**row,"status":"mb_unavailable_or_conflict","http":http});continue
        # Exact URL match or confirmed reciprocal link to the same WD entity.
        direct=any(x.rstrip("/")==url.rstrip("/") for x in linked_urls(remote))
        reciprocal=any(wd_link(x,qid) for x in linked_urls(remote))
        rows.append({**row,"status":"corroborated_scoped_reference" if direct or reciprocal else "unconfirmed_reference",
                     "direct":direct,"reciprocal":reciprocal,"http":http})
    return {"query":status,"claims":st,"raw_rows":len(raw),"rows":rows}

def quote(s):
    return '"'+s.replace("\\","\\\\").replace('"','\\"')+'"'

def artist_fact(client,f):
    state,body,_=client.get("artist?"+urlencode({"query":"artist:"+quote(f["name"]),"fmt":"json","limit":25}),retries=1)
    if (body or {}).get("count",0)>25:return {"query":state,"status":"search_population_too_large","mbids":[]}
    hits={}
    for a in (body or {}).get("artists",[]):
        if not mbid(a.get("id")) or fold(a.get("name"))!=fold(f["name"]):continue
        http,detail,_=client.get("artist/"+a["id"]+"?fmt=json&inc=url-rels",retries=1)
        if not detail or detail.get("id")!=a["id"]:continue
        span=detail.get("life-span") or {}
        if span.get("begin")!=f["born"] or detail.get("type")!="Person":continue
        if f.get("died") and span.get("end")!=f["died"]:continue
        if f.get("birth_area") and fold((detail.get("begin-area") or {}).get("name"))!=fold(f["birth_area"]):continue
        hits[a["id"]]=detail
    return {"query":state,"status":"corroborated_artist_fact" if len(hits)==1 else "ambiguous_or_unconfirmed_fact",
            "mbids":sorted(hits)}

def release_fact(client,f):
    query="catno:"+quote(f["catalog"])+" AND artist:"+quote(f["artist"])
    state,body,_=client.get("release?"+urlencode({"query":query,"fmt":"json","limit":50}),retries=1)
    if (body or {}).get("count",0)>50:return {"query":state,"status":"search_population_too_large","mbids":[]}
    hits={}
    for r in (body or {}).get("releases",[]):
        if not mbid(r.get("id")) or fold(r.get("title")) not in {fold(x) for x in f.get("titles",[f["title"]])}:continue
        credit="".join((a.get("name") or (a.get("artist") or {}).get("name") or "")+(a.get("joinphrase") or "") for a in r.get("artist-credit",[]))
        if fold(credit)!=fold(f["artist"]): continue
        if not str(r.get("date") or "").startswith(str(f["year"])):continue
        if f.get("barcode") and str(r.get("barcode") or "").lstrip("0")!=f["barcode"].lstrip("0"):continue
        valid=any(compact(x.get("catalog-number"))==compact(f["catalog"]) and
                  (not f.get("label") or fold((x.get("label") or {}).get("name"))==fold(f["label"]))
                  for x in r.get("label-info",[]))
        if valid: hits[r["id"]]=r
    return {"query":state,"status":"corroborated_release_fact" if len(hits)==1 else "ambiguous_or_unconfirmed_fact",
            "mbids":sorted(hits)}

def doremus_followup(client):
    control,control_body=get_json("https://data.doremus.org/sparql?"+urlencode({"query":"ASK { ?s ?p ?o }","format":"application/sparql-results+json"}))
    q="""PREFIX owl: <http://www.w3.org/2002/07/owl#>
    SELECT DISTINCT ?source ?mb WHERE {
      { GRAPH ?graph { ?source owl:sameAs ?mb } } UNION { GRAPH ?graph { ?mb owl:sameAs ?source } }
      FILTER(REGEX(STR(?source), "^https?://data[.]doremus[.]org/"))
      FILTER(REGEX(STR(?mb), "^https?://musicbrainz[.]org/(work|recording|release)/"))
    } ORDER BY ?source ?mb LIMIT 24"""
    state,body=get_json("https://data.doremus.org/sparql?"+urlencode({"query":q,"format":"application/sparql-results+json"}))
    raw=(body or {}).get("results",{}).get("bindings",[])
    edges,conflicts=exact_doremus(raw)
    out=[]
    for r in edges:
        http,e,_=lookup(client,r["entity"],r["mbid"])
        out.append({**r,"source":"doremus","http":http,"status":"corroborated_named_graph" if e and e.get("id")==r["mbid"] else "mb_unavailable_or_conflict"})
    return {"control":control,"dataset_nonempty":(control_body or {}).get("boolean"),"query":state,"raw":len(raw),"conflicts":conflicts,"rows":out}

def main():
    p=argparse.ArgumentParser()
    for f in ("registry","facts","cache","output"):p.add_argument("--"+f,type=Path,required=True)
    a=p.parse_args();registry=json.loads(a.registry.read_text());facts=json.loads(a.facts.read_text())
    sources={s["id"]:s for s in registry["sources"] if s["id"] in GAPS}
    if set(sources)!=GAPS:raise ValueError("gap inventory mismatch")
    client=MusicBrainzClient(a.cache)
    result={"scope":"candidate_reference_audit_no_direct_ingestion","by_source":{},"facts":[]}
    for source,s in sorted(sources.items()):
        data=wd_source(client,s)
        result["by_source"][source]=data
        print("SPECIALIST_GAP16",source,json.dumps({"query":data["query"],"raw":data["raw_rows"],"status":dict(Counter(x["status"] for x in data["rows"]))},sort_keys=True),flush=True)
        time.sleep(1.2)
    for f in facts:
        if f["source"] not in sources or not trusted(f["url"],sources[f["source"]]):raise ValueError("unverified fact source")
        row=(artist_fact if f["entity"]=="artist" else release_fact)(client,f)
        result["facts"].append({"source":f["source"],"url":f["url"],"entity":f["entity"],**row})
        print("SPECIALIST_GAP_FACT",f["source"],f["entity"],row["status"],"matches",len(row["mbids"]),flush=True)
    result["doremus"]=doremus_followup(client)
    print("SPECIALIST_GAP_DOREMUS",json.dumps({k:v for k,v in result["doremus"].items() if k!="rows"},sort_keys=True))
    refs=[x for v in result["by_source"].values() for x in v["rows"]]
    good={r["source"] for r in refs+result["facts"]+result["doremus"]["rows"] if r["status"].startswith("corroborated_")}
    result["summary"]={"tested":len(sources),"sources_with_corroboration":sorted(good),"remaining_gap":sorted(GAPS-good),
        "wd_rows":len(refs),"wd_statuses":dict(Counter(r["status"] for r in refs)),"fact_statuses":dict(Counter(r["status"] for r in result["facts"]))}
    a.output.write_text(json.dumps(result,indent=2)+"\n")
    print("SPECIALIST_GAP16_SUMMARY",json.dumps(result["summary"],sort_keys=True))
if __name__=="__main__":main()
