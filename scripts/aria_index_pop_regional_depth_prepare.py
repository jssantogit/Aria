#!/usr/bin/env python3
"""Replay previous pop graph, complete J-pop and prepare V-pop Apple metadata proof."""
import argparse,json,re,tempfile,time
from collections import Counter,defaultdict
from pathlib import Path
from urllib.parse import urlencode
from aria_index_specialist_metadata_pilot import get_json, linked_urls
from aria_index_specialist_prepare_ams import apple_ids, claim_values
from aria_index_catalog_mb_client import MusicBrainzClient
from aria_index_catalog_mb_evidence import parse_apple_links
from aria_index_catalog_matching import normalized_isrc
from aria_index_specialist_census_overlap import read_index,canonical
from stage_musicbrainz_index_assets import stage
import aria_index_pop_regional_claims as regional

GENRE="Q5398894"
PROPS={"artist":("P434","P2850"),"recording":("P4404","P10110"),"release_group":("P436","P2281")}
NUM=re.compile(r"[1-9][0-9]{0,19}")

def active(item,prop):
    rows=[r for r in item.get("claims",{}).get(prop,[]) if r.get("rank")!="deprecated"]
    return [r for r in rows if r.get("rank")=="preferred"] or rows

def items(item,prop):
    return {v["id"] for r in active(item,prop) if isinstance(v:=(r.get("mainsnak",{}).get("datavalue") or {}).get("value"),dict) and isinstance(v.get("id"),str)}

def names(item):
    out={v.get("value","") for v in item.get("labels",{}).values()}
    for group in item.get("aliases",{}).values():out.update(v.get("value","") for v in group)
    for r in active(item,"P1476"):
        v=(r.get("mainsnak",{}).get("datavalue") or {}).get("value")
        if isinstance(v,dict):out.add(v.get("text",""))
    return sorted(x for x in out if isinstance(x,str) and 0<len(x)<=200)

def entities(qids):
    result={};statuses=[]
    qids=sorted(set(qids))
    for start in range(0,len(qids),15):
        batch=qids[start:start+15]
        status,body=get_json("https://www.wikidata.org/w/api.php?"+urlencode(
            {"action":"wbgetentities","ids":"|".join(batch),"props":"labels|aliases|claims","languages":"vi|en|mul","format":"json"}))
        statuses.append(status)
        if body:
            result.update({k:v for k,v in body.get("entities",{}).items() if k in batch and v.get("id")==k})
        time.sleep(1.2)
    return result,statuses

def credit_name(rec):
    return "".join((x.get("name") or (x.get("artist") or {}).get("name") or "")+(x.get("joinphrase") or "") for x in rec.get("artist-credit",[])).strip()

def prep(doc,client):
    v=next(r for r in doc["routes"] if r["route"]=="v-pop")
    if not v["complete"] or v["genre_qid"]!=GENRE:raise ValueError("V-pop inventory incomplete")
    rows=[r for r in v["rows"] if r["status"]=="scoped_claim_candidate"]
    current,http=entities(r["qid"] for r in rows)
    performers={x for r in rows for x in items(current.get(r["qid"],{}),"P175")}
    people,people_http=entities(performers)
    verified=[];outcomes=[]
    for r in rows:
        qid,kind=r["qid"],r["entity"];item=current.get(qid,{})
        mp,ap=PROPS[kind]
        wd_mb=claim_values(item,mp);wd_apple=claim_values(item,ap)
        log={"qid":qid,"entity":kind,"mbid_hint":r["mb"][0] if r["mb"] else None,"apple_only":not r["mb"]}
        if not item or GENRE not in items(item,"P136"):
            outcomes.append({**log,"status":"current_genre_unavailable_or_changed"});continue
        if wd_mb!=set(r["mb"]) or wd_apple!=set(r["apple"]):
            outcomes.append({**log,"status":"claim_changed_or_ambiguous"});continue
        if any(claim_values(item,other[0]) or claim_values(item,other[1]) for e,other in PROPS.items() if e!=kind):
            outcomes.append({**log,"status":"mixed_entity_scope"});continue
        titles=set(names(item));credits=set();credit_ids=set();expected_isrc=set()
        pids=items(item,"P175")
        if len(pids)==1:
            person=people.get(next(iter(pids)),{})
            credits.update(names(person));credit_ids.update(x for x in claim_values(person,"P2850") if NUM.fullmatch(x))
        # Only use explicit work/recording identity; no group->track inheritance.
        gid=log["mbid_hint"];mb_verified=False;direct=set();duration=None
        if gid:
            inc="url-rels" if kind=="artist" else "url-rels+artist-credits+genres+tags" if kind=="release_group" else "url-rels+artist-credits+genres+tags+isrcs"
            state,remote,_=client.get(f"{kind.replace('_','-')}/{gid}?fmt=json&inc={inc}",retries=1)
            log["mb_http"]=state
            if remote and remote.get("id")==gid and (kind!="recording" or remote.get("video") is False):
                mb_verified=True
                titles.add(remote.get("name" if kind=="artist" else "title",""))
                if kind=="artist":direct=apple_ids(linked_urls(remote))
                elif kind=="recording":direct={x["id"] for x in parse_apple_links(remote)}
                if kind!="artist":credits.add(credit_name(remote))
                if kind=="recording":
                    expected_isrc.update(x for x in (normalized_isrc(c) for c in remote.get("isrcs",[])) if x)
                    duration=remote.get("length")
            elif remote and remote.get("id")!=gid:
                outcomes.append({**log,"status":"mb_redirect_conflict"});continue
            elif remote and kind=="recording" and remote.get("video") is not False:
                outcomes.append({**log,"status":"mb_recording_video_unconfirmed"});continue
        if kind=="recording":
            expected_isrc.update(x for x in (normalized_isrc(c) for c in claim_values(item,"P1243")) if x)
        if direct and wd_apple and direct!=wd_apple:
            outcomes.append({**log,"status":"apple_id_conflict"});continue
        chosen=wd_apple or direct
        if not chosen:
            outcomes.append({**log,"status":"no_exact_apple_identifier"});continue
        if any(not NUM.fullmatch(x) for x in chosen) or (kind!="release_group" and len(chosen)!=1):
            outcomes.append({**log,"status":"ambiguous_apple_identifier"});continue
        if not any(titles):
            outcomes.append({**log,"status":"missing_current_name"});continue
        for aid in sorted(chosen):
            verified.append({**log,"apple_id":aid,"names":sorted(x for x in titles if x),
                "credit_names":sorted(x for x in credits if x),"credit_apple_ids":sorted(credit_ids),
                "isrcs":sorted(expected_isrc),"duration_ms":duration if isinstance(duration,int) and duration>0 else None,
                "mb_verified":mb_verified,"source":"wikidata_typed_P136_and_id" if wd_apple else "mb_explicit_apple_link",
                "genre_scope":"artist_or_group_context" if kind!="recording" else "wikidata_item_recording_hint_not_admission"})
        outcomes.append({**log,"status":"prepared","apple_ids":len(chosen)})
    # Native IDs are namespaced by entity type; never merge multiple QIDs.
    collisions=Counter((r["entity"],r["apple_id"]) for r in verified)
    final=[r for r in verified if collisions[(r["entity"],r["apple_id"])]==1]
    if len(final)>80:raise ValueError("V-pop metadata seed cap")
    summary={"candidate_items":len(rows),"seed_ids":len(final),"colliding_seed_ids":len(verified)-len(final),
             "by_type":dict(Counter(r["entity"] for r in final)),
             "apple_only_by_type":dict(Counter(r["entity"] for r in final if r["apple_only"])),
             "outcomes":dict(Counter(r["status"] for r in outcomes)),
             "wikidata_http":http,"performer_http":people_http}
    return {"scope":"vpop_typed_metadata_hints_only","summary":summary,"seeds":final,"outcomes":outcomes}

def complete_jpop(doc,bundle,key):
    with tempfile.TemporaryDirectory() as tmp:
        dst=Path(tmp)/"verified";now=int(time.time());stage(bundle,key,dst,now=now,allow_aged=True)
        base,artists,_,recordings=read_index(dst/"musicbrainz-index",now)
    if doc["baseline"]!=base:raise ValueError("signed baseline changed")
    old=next(x for x in doc["routes"] if x["route"]=="j-pop")
    regional.MAX_PAGES=32
    new=regional.fetch_route("j-pop")
    routes=[new if r["route"]=="j-pop" else r for r in doc["routes"]]
    report=regional.summarize(routes,artists,recordings)
    oldkeys={(r["qid"],r["entity"]) for r in old["rows"]}
    newkeys={(r["qid"],r["entity"]) for r in new["rows"]}
    print("JPOP_REPLAY",json.dumps({"complete":new["complete"],"pages":new["pages"],"http":new["http"],"raw":new["raw"],
                                  "previous_items":len(oldkeys),"current_items":len(newkeys),"old_items_not_observed":len(oldkeys-newkeys),
                                  "new_items":len(newkeys-oldkeys)},sort_keys=True))
    print("JPOP_NEW_SUMMARY",json.dumps({k:v for k,v in report.items() if k!="routes"},sort_keys=True))
    print("JPOP_ROUTE_SUMMARY",json.dumps(next(r for r in report["routes"] if r["route"]=="j-pop"),sort_keys=True))
    return {**doc,"routes":routes,"summary":report,"source_checks_scope":"prior_artifact_only","jpop_replayed_at":int(time.time())}

def main():
    p=argparse.ArgumentParser()
    p.add_argument("--mode",choices=["jpop","vpop"],required=True)
    for f in ("prior","output"):p.add_argument("--"+f,type=Path,required=True)
    for f in ("bundle","trusted-key","cache"):p.add_argument("--"+f,type=Path)
    a=p.parse_args();doc=json.loads(a.prior.read_text())
    if a.mode=="jpop":r=complete_jpop(doc,a.bundle,a.trusted_key)
    else:
        r=prep(doc,MusicBrainzClient(a.cache))
        print("VPOP_PREP",json.dumps(r["summary"],sort_keys=True))
    a.output.write_text(json.dumps(r,indent=2)+"\n")

if __name__=="__main__": main()
