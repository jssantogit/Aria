#!/usr/bin/env python3
"""Audit V-pop AMS observations and rejoin exact ISRCs to MusicBrainz.
No playback, source media, genre inheritance or production admission.
"""
import argparse,json,tempfile,time
from collections import Counter,defaultdict
from pathlib import Path
from aria_index_catalog_matching import fold,normalized_isrc
from aria_index_catalog_mb_client import MusicBrainzClient
from aria_index_specialist_census_overlap import canonical,read_index
from aria_index_specialist_index_overlap import require
from aria_index_specialist_recording_evidence import positive,official_groups,confirm_genres
from stage_musicbrainz_index_assets import stage

PASS={"exact_id_and_name","exact_id_title_credit"}

def credit(record):
    return "".join((c.get("name") or (c.get("artist") or {}).get("name") or "")+(c.get("joinphrase") or "") for c in record.get("artist-credit",[])).strip()

def same_recording(meta,rec):
    code=normalized_isrc(meta.get("isrc"))
    if not code or code not in {normalized_isrc(x) for x in rec.get("isrcs",[])} or rec.get("video") is not False:return False
    if fold(meta.get("title"))!=fold(rec.get("title")) or not fold(meta.get("title")):return False
    if fold(meta.get("credit"))!=fold(credit(rec)) or not fold(meta.get("credit")):return False
    a,b=meta.get("duration_ms"),rec.get("length")
    return isinstance(a,int) and isinstance(b,int) and min(a,b)>0 and abs(a-b)<=3000

def lookup(client,code,meta):
    state,body,_=client.get("isrc/"+code+"?fmt=json",retries=1)
    ids={r["id"] for r in (body or {}).get("recordings",[]) if canonical(r.get("id"))}
    if not body:return None,"isrc_not_found" if state=="http404" else "mb_unavailable",state
    if len(ids)!=1:return None,"ambiguous_or_no_isrc_identity",state
    gid=next(iter(ids))
    state,rec,_=client.get(f"recording/{gid}?fmt=json&inc=artist-credits+releases+release-groups+tags+genres+isrcs",retries=1)
    if not rec or rec.get("id")!=gid:return None,"recording_unavailable_or_conflict",state
    if not same_recording(meta,rec):return None,"recording_metadata_conflict",state
    return rec,"exact_isrc_title_credit_duration",state

def audit(prep,observed,client,recording_index):
    seeds={(r["entity"],r["apple_id"]):r for r in prep["seeds"]}
    seen=set();by_seed=defaultdict(list);track_pool=defaultdict(list)
    for o in observed["observations"]:
        key=(o["entity"],o["apple_id"]);s=seeds[key];store=o["storefront"]
        require(o["qid"]==s["qid"] and store in {"vn","br","us"} and (key,store) not in seen,"AMS observation scope")
        seen.add((key,store));by_seed[key].append(o)
        if o["status"] in PASS:
            m=o["metadata"];require(m["apple_id"]==key[1] and m["storefront"]==store,"metadata scope")
            if key[0]=="recording":
                isrc=normalized_isrc(m.get("isrc"))
                if isrc:track_pool[isrc].append({"metadata":m,"origin":"direct_wikidata_track","mbid_hint":s["mbid_hint"],"qid":s["qid"]})
    require(all((k,store) in seen for k in seeds for store in ("br","vn")),"incomplete country observations")
    seed_summary=defaultdict(Counter);confirmed=[]
    for k,s in seeds.items():
        good=[r for r in by_seed[k] if r["status"] in PASS]
        c=seed_summary[k[0]]
        c["tested"]+=1
        c["confirmed_any"]+=bool(good)
        c["apple_only_tested"]+=s["apple_only"]
        c["apple_only_confirmed"]+=bool(good) and s["apple_only"]
        for r in good:c["confirmed_"+r["storefront"]]+=1
        if good:confirmed.append({"entity":k[0],"apple_id":k[1],"qid":s["qid"],"apple_only":s["apple_only"],"storefronts":sorted(r["storefront"] for r in good)})
    releases=set();top=set();disc_ok=0
    for d in observed["discographies"]:
        k=("artist",d["apple_id"])
        require(k in seeds and any(x["status"]=="exact_id_and_name" and x["storefront"]==d["storefront"] for x in by_seed[k]),"discography source identity")
        if not d["identity_verified"]:continue
        disc_ok+=1;s=seeds[k]
        releases.update(x["apple_id"] for x in d["releases"])
        top.update(x["apple_id"] for x in d["top_tracks"])
        picks=0
        for m in d["top_tracks"]:
            require(m["storefront"]==d["storefront"],"discography storefront")
            # An artist shelf includes collaborative tracks. Require exact lead identity
            # or exact credited artist name; this still does not establish genre.
            if m.get("artist_id") and m["artist_id"]!=d["apple_id"]:continue
            if not m.get("artist_id") and fold(m.get("credit")) not in {fold(x) for x in s["names"]}:continue
            code=normalized_isrc(m.get("isrc"))
            if not code:continue
            track_pool[code].append({"metadata":m,"origin":"artist_editorial_candidate","mbid_hint":None,"qid":s["qid"]})
            picks+=1
            if picks==2:break
    require(len(track_pool)<=120,"track candidate cap")
    outcomes=[]
    for code,bucket in sorted(track_pool.items()):
        # Distinct ISRC claim may identify multiple incompatible provider recordings.
        meta=bucket[0]["metadata"];names={(fold(x["metadata"].get("title")),fold(x["metadata"].get("credit"))) for x in bucket}
        hints={x["mbid_hint"] for x in bucket if x["mbid_hint"]}
        base={"isrc":code,"origins":sorted({x["origin"] for x in bucket}),"storefronts":sorted({x["metadata"]["storefront"] for x in bucket})}
        durations=[x["metadata"].get("duration_ms") for x in bucket]
        if len(names)!=1 or len(hints)>1 or not all(isinstance(x,int) and x>0 for x in durations) or max(durations)-min(durations)>3000:
            outcomes.append({**base,"status":"ams_isrc_observation_conflict"});continue
        rec,status,http=lookup(client,code,meta)
        if not rec:
            outcomes.append({**base,"status":status,"http":http});continue
        if hints and rec["id"] not in hints:
            outcomes.append({**base,"status":"prior_mbid_conflict","http":http});continue
        groups=[]
        for gid in official_groups(rec)[:2]:
            st,g,_=client.get(f"release-group/{gid}?fmt=json&inc=tags+genres",retries=1)
            if g and g.get("id")==gid and g.get("primary-type") in {"Album","EP","Single"}:groups.append(g)
        joint,direct,group=confirm_genres(rec,groups,{"v-pop"})
        neg={t.get("name","").strip().lower() for t in rec.get("tags",[]) if int(t.get("count") or 0)<0}
        joint=sorted(set(joint)-neg)
        outcomes.append({**base,"status":status,"mbid":rec["id"],"indexed":rec["id"] in recording_index,
                         "prior_mbid_present":bool(hints),"direct_vpop":bool(direct),"group_vpop":bool(group),
                         "joint_vpop":bool(joint),"official_groups_verified":len(groups)})
    summary={"typed_ids":{k:dict(v) for k,v in seed_summary.items()},"discographies_identity_verified":disc_ok,
             "distinct_editorial_release_ids":len(releases),"distinct_editorial_top_tracks":len(top),
             "isrc_candidates":len(track_pool),"isrc_outcomes":dict(Counter(r["status"] for r in outcomes)),
             "distinct_exact_mb_recordings":len({r["mbid"] for r in outcomes if r.get("mbid")}),
             "distinct_joint_vpop_missing_recordings":len({r["mbid"] for r in outcomes if r.get("joint_vpop") and not r.get("indexed")}),
             "joint_vpop_missing_distinct_br":len({r["mbid"] for r in outcomes if r.get("joint_vpop") and not r.get("indexed") and "br" in r["storefronts"]}),
             "direct_track_observations_apple_only":sum(x["entity"]=="recording" and x["apple_only"] for x in confirmed)}
    return {"scope":"metadata_only_no_genre_promotion","summary":summary,"confirmed":confirmed,"recordings":outcomes}

def main():
    p=argparse.ArgumentParser()
    for f in ("prep","observed","prior","bundle","trusted-key","cache","output"):
        p.add_argument("--"+f,type=Path,required=True)
    a=p.parse_args()
    with tempfile.TemporaryDirectory() as tmp:
        dst=Path(tmp)/"verified";now=int(time.time())
        stage(a.bundle,a.trusted_key,dst,now=now,allow_aged=True)
        baseline,_,_,rec=read_index(dst/"musicbrainz-index",now)
    require(json.loads(a.prior.read_text())["baseline"]==baseline,"signed baseline changed")
    r=audit(json.loads(a.prep.read_text()),json.loads(a.observed.read_text()),MusicBrainzClient(a.cache),rec)
    r["baseline"]=baseline
    a.output.write_text(json.dumps(r,indent=2)+"\n")
    print("VPOP_REGIONAL_DEPTH",json.dumps(r["summary"],sort_keys=True))

if __name__=="__main__":main()
