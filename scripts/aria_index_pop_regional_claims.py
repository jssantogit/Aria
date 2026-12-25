#!/usr/bin/env python3
"""Regional pop candidate inventory; scoped Wikidata CC0 claims and factual references.
Never infer recording genre from an artist or release-group claim, or availability from IDs.
"""
import argparse,hashlib,json,re,tempfile,time
from collections import Counter,defaultdict
from pathlib import Path
from urllib.parse import urlencode,urlsplit
from aria_index_catalog_mb_client import MusicBrainzClient
from aria_index_catalog_matching import fold
from aria_index_specialist_metadata_pilot import get_json,linked_urls,wd_link,mbid
from aria_index_specialist_registry import validate_registry
from aria_index_specialist_census_overlap import read_index,canonical
from stage_musicbrainz_index_assets import stage

ROUTES={
 "v-pop":"Q5398894","t-pop":"Q3328764","p-pop":"Q18370965","opm":"Q107565104",
 "indo-pop":"Q1884689","malaysian pop":"Q6742070","k-pop":"Q213665","j-pop":"Q131578",
 "c-pop":"Q1192110","cantopop":"Q853873","mandopop":"Q973150","hokkien pop":"Q278409",
 "city pop":"Q11307326","neo-city pop":"Q113086512","african popular music":"Q972634",
 "latin pop":"Q547137","arabic pop":"Q624081","indian pop":"Q3535998","q-pop":"Q28055053"}
PAGE=1000
MAX_PAGES=8
KINDS={"artist","recording","release_group"}
KEYS=("mb","apple","aoty","allmusic")
NUM=re.compile(r"[1-9][0-9]{0,19}")

def query(genre,offset):
    if genre not in ROUTES.values() or not 0<=offset<PAGE*MAX_PAGES:raise ValueError("query scope")
    # P0 is deliberately unbound for non-applicable AOTY record scope.
    return f"""SELECT DISTINCT ?item ?kind ?mb ?apple ?aoty ?allmusic WHERE {{
      ?item wdt:P136 wd:{genre} .
      VALUES (?kind ?mbprop ?appleprop ?aotyprop ?allprop) {{
        ("artist" wdt:P434 wdt:P2850 wdt:P7050 wdt:P1728)
        ("recording" wdt:P4404 wdt:P10110 wdt:P0 wdt:P1730)
        ("release_group" wdt:P436 wdt:P2281 wdt:P7067 wdt:P1729)
      }}
      OPTIONAL {{ ?item ?mbprop ?mb . }}
      OPTIONAL {{ ?item ?appleprop ?apple . }}
      FILTER(BOUND(?mb) || BOUND(?apple))
      OPTIONAL {{ ?item ?aotyprop ?aoty . }}
      OPTIONAL {{ ?item ?allprop ?allmusic . }}
    }} ORDER BY ?item ?kind ?mb ?apple ?aoty ?allmusic LIMIT {PAGE+1} OFFSET {offset}"""

def value(row,k):return (row.get(k) or {}).get("value","")

def parse(rows):
    data=defaultdict(lambda:defaultdict(set))
    invalid=0
    for row in rows:
        item=value(row,"item"); kind=value(row,"kind")
        if not re.fullmatch(r"https?://www.wikidata.org/entity/Q[1-9][0-9]*",item) or kind not in KINDS:
            invalid+=1; continue
        qid=item.rsplit("/",1)[-1]; pair=(qid,kind)
        for key in KEYS:
            v=value(row,key)
            valid=(canonical(v) if key=="mb" else bool(NUM.fullmatch(v)) if key in {"apple","aoty"} else bool(re.fullmatch(r"m[nwts][0-9]+",v)))
            if v and not valid: invalid+=1
            elif v: data[pair][key].add(v)
    mixed=defaultdict(set)
    for q,k in data:mixed[q].add(k)
    out=[]
    for (qid,kind),values in sorted(data.items()):
        if not values["mb"] and not values["apple"]:continue
        # A Wikidata single may conflate composition, track and release. Preserve roles,
        # block promotion of mixed-item claims; Apple group IDs remain album hints.
        status="scoped_claim_candidate"
        if len(values["mb"])>1 or (kind!="release_group" and len(values["apple"])>1):
            status="ambiguous_identifier"
        elif len(mixed[qid])>1:
            status="mixed_entity_scope"
        out.append({"qid":qid,"entity":kind,**{k:sorted(values[k]) for k in KEYS},
                    "status":status,"genre_evidence":"wikidata_direct_P136_on_this_item","availability":"not_evaluated"})
    return out,invalid

def fetch_route(route):
    rows=[]; pages=0; statuses=[]; complete=False
    for n in range(MAX_PAGES):
        status,body=get_json("https://query.wikidata.org/sparql?"+urlencode({"query":query(ROUTES[route],n*PAGE),"format":"json"}))
        statuses.append(status)
        if not body or not isinstance(body.get("results",{}).get("bindings"),list):break
        raw=body["results"]["bindings"];pages+=1
        if len(raw)>PAGE+1:raise ValueError("query cap")
        rows+=raw[:PAGE]
        if len(raw)<=PAGE:complete=True;break
        time.sleep(1.2)
    # Drop last partial item in a capped or interrupted scan: claims may span pages.
    if rows and not complete:
        last=value(rows[-1],"item")
        rows=[r for r in rows if value(r,"item")!=last]
    out,invalid=parse(rows)
    return {"route":route,"genre_qid":ROUTES[route],"pages":pages,"complete":complete,
            "http":statuses,"raw":len(rows),"invalid":invalid,"rows":out}

def summarize(routes,artists,recordings):
    totals=defaultdict(set); overlap=defaultdict(set); rows=[]; source_pairs=defaultdict(set)
    for route in routes:
        scopes=defaultdict(Counter)
        for r in route["rows"]:
            kind=r["entity"]; c=scopes[kind]
            c[r["status"]]+=1
            r["route"]=route["route"]
            if r["status"]!="scoped_claim_candidate":continue
            if r["mb"]:
                gid=r["mb"][0];totals[kind].add(gid);c["mb_candidates"]+=1
                universe=artists if kind=="artist" else recordings if kind=="recording" else None
                if universe is not None:
                    r["shard_membership"]="present" if gid in universe else "absent"
                    c["shard_"+r["shard_membership"]]+=1
                    if gid in universe:overlap[kind].add(gid)
            else:c["apple_only_hints"]+=1
            if r["apple"]:c["apple_hints"]+=1
            if len(r["aoty"])==1:
                c["aoty_claims"]+=1;source_pairs["album_of_the_year"].add((kind,r["qid"],r["aoty"][0]))
            if len(r["allmusic"])==1:
                c["allmusic_claims"]+=1;source_pairs["allmusic"].add((kind,r["qid"],r["allmusic"][0]))
        rows.append({"route":route["route"],"complete":route["complete"],"pages":route["pages"],"http":route["http"],
                     "by_entity":{k:dict(v) for k,v in scopes.items()}})
    return {"routes":rows,"distinct_mbid_candidates":{k:len(v) for k,v in totals.items()},
            "distinct_shard_overlap":{k:len(v) for k,v in overlap.items()},
            "distinct_shard_absent":{k:len(v-overlap[k]) for k,v in totals.items() if k in {"artist","recording"}},
            "source_claim_pairs":{k:len(v) for k,v in source_pairs.items()}}

def source_id(url,source,kind):
    try:
        p=urlsplit(url)
        if p.scheme not in {"http","https"} or p.username or p.password or p.port:return None
        host=(p.hostname or "").removeprefix("www.")
        if source=="aoty" and host=="albumoftheyear.org":
            path="artist" if kind=="artist" else "album" if kind=="release_group" else ""
            m=re.fullmatch(r"/"+path+r"/([1-9][0-9]*)(?:-[^/]+)?(?:[.]php)?/?",p.path) if path else None
            return m.group(1) if m else None
        if source=="allmusic" and host=="allmusic.com":
            path="artist" if kind=="artist" else "album" if kind=="release_group" else "song"
            pattern="mn" if kind=="artist" else "mw" if kind=="release_group" else "mt"
            m=re.fullmatch(r"/"+path+r"/(?:[^/]+-)?("+pattern+r"[0-9]+)/?",p.path)
            return m.group(1) if m else None
    except (ValueError,TypeError):pass
    return None

def verify_sources(routes,client):
    groups=defaultdict(list)
    for r in routes:
        for item in r["rows"]:
            if item["status"]!="scoped_claim_candidate" or len(item["mb"])!=1:continue
            for source in ("aoty","allmusic"):
                if len(item[source])==1:
                    groups[(source,r["route"])].append(item)
    # Probe 24 identities per provider with priority V-pop, then fair per genre.
    out=[]; seen=set()
    for source in ("aoty","allmusic"):
        queues={k[1]:sorted(v,key=lambda r:hashlib.sha256((source+"|"+r["mb"][0]).encode()).digest()) for k,v in groups.items() if k[0]==source}
        order=sorted(queues,key=lambda r:(r!="v-pop",r))
        count=0
        while count<24 and any(queues.values()):
            for route in order:
                if count>=24:break
                queue=queues[route]
                while queue and (source,queue[0]["entity"],queue[0]["mb"][0]) in seen:queue.pop(0)
                if not queue:continue
                item=queue.pop(0);kind=item["entity"];gid=item["mb"][0];ext=item[source][0]
                seen.add((source,kind,gid));count+=1
                http,remote,_=client.get(f"{kind.replace('_','-')}/{gid}?fmt=json&inc=url-rels",retries=1)
                status="mb_unavailable_or_conflict";direct=reciprocal=False
                if remote and remote.get("id")==gid:
                    urls=linked_urls(remote)
                    ids={x for x in (source_id(u,source,kind) for u in urls) if x}
                    direct=ext in ids;reciprocal=any(wd_link(u,item["qid"]) for u in urls)
                    status="source_id_conflict" if ids-{ext} else "corroborated" if direct or reciprocal else "not_corroborated"
                out.append({"source":source,"route":route,"entity":kind,"mbid":gid,"source_id":ext,"qid":item["qid"],
                            "status":status,"direct":direct,"reciprocal":reciprocal,"http":http})
    return out

def references(client,facts):
    out=[]
    for f in facts:
        entity=f["entity"].replace("_","-")
        q=("releasegroup" if entity=="release-group" else "recording")+':"'+f["title"]+'" AND artist:"'+f["artist"]+'"'
        status,body,_=client.get(entity+"?"+urlencode({"query":q,"fmt":"json","limit":30}),retries=1)
        hits={}
        for r in (body or {}).get("release-groups" if entity=="release-group" else "recordings",[]):
            if not canonical(r.get("id")) or fold(r.get("title"))!=fold(f["title"]):continue
            credit="".join((x.get("name") or (x.get("artist") or {}).get("name") or "")+(x.get("joinphrase") or "") for x in r.get("artist-credit",[]))
            if fold(credit)!=fold(f["artist"]):continue
            if entity=="release-group" and (r.get("primary-type")!="Album" or not str(r.get("first-release-date") or "").startswith(str(f["year"]))):continue
            if entity=="recording" and r.get("video") is not False:continue
            hits[r["id"]]=r
        # Album source fact + title/credit/year exact allows release-group candidate;
        # chart title/credit does not distinguish recording editions, even if unique.
        verdict=("corroborated_release_group_fact" if len(hits)==1 and entity=="release-group" and (body or {}).get("count",0)<=30
                 else "title_credit_candidate_only" if len(hits)==1 and entity=="recording" else "ambiguous_or_unconfirmed")
        out.append({"source":f["source"],"url":f["url"],"entity":f["entity"],"http":status,"verdict":verdict,"mbids":sorted(hits)})
    return out

def main():
    p=argparse.ArgumentParser()
    for f in ("registry","facts","bundle","trusted-key","cache","output"):
        p.add_argument("--"+f,type=Path,required=True)
    a=p.parse_args();registry=json.loads(a.registry.read_text())
    if len(validate_registry(registry))!=92:raise ValueError("registry expansion mismatch")
    with tempfile.TemporaryDirectory() as td:
        dst=Path(td)/"verified";now=int(time.time())
        stage(a.bundle,a.trusted_key,dst,now=now,allow_aged=True)
        baseline,artists,_,recordings=read_index(dst/"musicbrainz-index",now)
    routes=[]
    for route in ROUTES:
        report=fetch_route(route);routes.append(report)
        print("POP_ROUTE_QUERY",route,json.dumps({k:v for k,v in report.items() if k!="rows"},sort_keys=True),flush=True)
        time.sleep(1.2)
    summary=summarize(routes,artists,recordings)
    client=MusicBrainzClient(a.cache)
    checked=verify_sources(routes,client)
    facts=references(client,json.loads(a.facts.read_text()))
    print("POP_REGION_SUMMARY",json.dumps(summary,sort_keys=True))
    print("POP_SOURCE_CHECKS",json.dumps({s:dict(Counter(x["status"] for x in checked if x["source"]==s)) for s in ("aoty","allmusic")},sort_keys=True))
    print("POP_FACT_CHECKS",json.dumps({s:dict(Counter(x["verdict"] for x in facts if x["source"]==s)) for s in {r["source"] for r in facts}},sort_keys=True))
    result={"scope":"off_device_candidate_claims_only_not_content_or_genre_admission","registry_sources":92,
            "baseline":baseline,"summary":summary,"routes":routes,"source_checks":checked,"factual_references":facts}
    a.output.write_text(json.dumps(result,indent=2)+"\n")

if __name__=="__main__":main()
