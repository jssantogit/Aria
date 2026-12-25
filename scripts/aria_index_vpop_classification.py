#!/usr/bin/env python3
"""Offline V-pop catalogue/evidence projection and bounded metadata reconciliation.
Separate artist/album contextual discovery from recording-genre admission.
No source media, app fan-out or publication.
"""
import argparse, hashlib, json, tempfile, time
from collections import Counter, defaultdict
from pathlib import Path
from urllib.parse import urlencode
from aria_index_catalog_mb_client import MusicBrainzClient
from aria_index_catalog_matching import fold, normalized_isrc
from aria_index_catalog_mb_evidence import parse_apple_links
from aria_index_pop_regional_depth_audit import credit, same_recording, PASS
from aria_index_specialist_recording_evidence import official_groups, positive
from aria_index_specialist_census_overlap import canonical,read_index
from stage_musicbrainz_index_assets import stage

GENRE="v-pop"
INC="artist-credits+releases+release-groups+url-rels+tags+genres+isrcs"
def require(ok, msg):
    if not ok: raise ValueError(msg)
class Client(MusicBrainzClient):
    def _path(self,key):
        return self.cache_dir/(hashlib.sha256(key.encode()).hexdigest()+".json")
def tags_negative(item):
    return {r.get("name","").strip().lower() for r in item.get("tags",[]) if int(r.get("count") or 0)<0}
def identity(meta,rec):
    if rec.get("video") is not False or not canonical(rec.get("id")):return None
    if not fold(meta.get("title")) or fold(meta.get("title"))!=fold(rec.get("title")):return None
    if not fold(meta.get("credit")) or fold(meta.get("credit"))!=fold(credit(rec)):return None
    a,b=meta.get("duration_ms"),rec.get("length")
    if not isinstance(a,int) or not isinstance(b,int) or min(a,b)<=0 or abs(a-b)>3000:return None
    code=normalized_isrc(meta.get("isrc"))
    known={v for x in rec.get("isrcs",[]) if (v:=normalized_isrc(x))}
    if code and known and code not in known:return None
    if same_recording(meta,rec):return "exact_isrc_title_credit_duration"
    if meta.get("apple_id") in {x["id"] for x in parse_apple_links(rec)}:
        return "explicit_recording_apple_link_title_credit_duration"
    return None

def record(client,gid):
    state,body,_=client.get(f"recording/{gid}?fmt=json&inc={INC}",retries=1)
    return (body if body and body.get("id")==gid and body.get("video") is False else None),state

def escaped(s):
    return '"'+str(s).replace('\\','\\\\').replace('"','\\"')+'"'

def lookup(client,meta,hints,artist_hints,old):
    """A prior MBID is not identity proof; conflicts are terminal. No title-only admission."""
    if len(hints)>1:return None,"conflicting_direct_mbids",[]
    history=[]
    if hints:
        gid=next(iter(hints));rec,state=record(client,gid)
        history.append(["typed_mbid",state])
        if rec and identity(meta,rec):return rec,identity(meta,rec),history
        return None,"typed_mbid_unavailable_or_conflict",history
    code=normalized_isrc(meta.get("isrc"))
    if old and old.get("status")=="exact_isrc_title_credit_duration" and canonical(old.get("mbid")):
        rec,state=record(client,old["mbid"]);history.append(["prior_exact_mbid",state])
        if rec and identity(meta,rec):return rec,identity(meta,rec),history
        return None,"prior_identity_unavailable_or_conflict",history
    if code and not (old and old.get("status")=="isrc_not_found"):
        state,body,_=client.get("isrc/"+code+"?fmt=json",retries=1)
        history.append(["isrc",state])
        ids={r["id"] for r in (body or {}).get("recordings",[]) if canonical(r.get("id"))}
        if len(ids)>1:return None,"ambiguous_isrc",history
        if ids:
            rec,state=record(client,next(iter(ids)));history.append(["recording",state])
            if rec and identity(meta,rec):return rec,identity(meta,rec),history
            return None,"isrc_identity_unavailable_or_conflict",history
        if state not in {"http404","http200","cache"}:return None,"isrc_infra_unavailable",history
    elif code:history.append(["prior_isrc","http404"])
    # Search merely discovers candidates. Exact verified artist MBID is required;
    # acceptance still requires ISRC or non-ended direct Apple recording link.
    if len(artist_hints)!=1 or not fold(meta.get("title")):return None,"no_exact_identifier",history
    aid=next(iter(artist_hints))
    query="recording:"+escaped(meta["title"])+" AND arid:"+aid
    state,body,_=client.get("recording/?"+urlencode({"query":query,"fmt":"json","limit":10}),retries=1)
    history.append(["artist_title_search",state])
    if not body:return None,"search_unavailable",history
    plausible={r["id"] for r in body.get("recordings",[]) if canonical(r.get("id")) and fold(r.get("title"))==fold(meta.get("title")) and fold(credit(r))==fold(meta.get("credit")) and (r.get("artist-credit") or [{}])[0].get("artist",{}).get("id")==aid}
    if len(plausible)>3 or int(body.get("count",0))>10:return None,"search_scope_ambiguous",history
    hits=[]
    for gid in sorted(plausible):
        r,state=record(client,gid);history.append(["search_recording",state])
        if r and identity(meta,r):hits.append(r)
        elif not r and state not in {"http404","http200","cache"}:return None,"search_recording_unavailable",history
    if len(hits)==1:return hits[0],identity(meta,hits[0]),history
    return None,"ambiguous_search_identity" if hits else "search_no_exact_identifier",history

def classify(rec,groups,wd_direct):
    direct=GENRE in positive(rec,"genres")
    tag=GENRE in positive(rec,"tags")
    rg=any(GENRE in positive(g,"genres") for g in groups)
    veto=GENRE in tags_negative(rec) or any(GENRE in tags_negative(g) for g in groups)
    tier=("negative_veto" if veto else "joint_mb_recording_group" if direct and rg
          else "direct_wikidata_and_mb" if wd_direct and direct
          else "direct_wikidata_recording" if wd_direct
          else "direct_mb_recording_only" if direct
          else "direct_mb_tag_only" if tag
          else "release_group_context_only" if rg else "unclassified")
    return {"tier":tier,"direct_mb_genre":direct,"direct_mb_tag":tag,"official_group_genre":rg,
            "direct_wikidata":wd_direct,"negative_veto":veto,"strict_joint":direct and rg and not veto}

def evidence(client,rec,wd_direct):
    groups=[];states=[]
    ids=official_groups(rec)
    for gid in ids[:3]:
        state,g,_=client.get(f"release-group/{gid}?fmt=json&inc=genres+tags",retries=1)
        states.append([gid,state])
        if g and g.get("id")==gid and g.get("primary-type") in {"Album","EP","Single"}:groups.append(g)
    return {**classify(rec,groups,wd_direct),"recording_mbid":rec["id"],"groups_checked":states,
            "official_group_count":len(ids),"official_group_query_truncated":len(ids)>3,
            "mb_recording_genres":sorted(positive(rec,"genres")),"official_groups_verified":len(groups)}

def assemble(prep,obs):
    seeds={(s["entity"],s["apple_id"]):s for s in prep["seeds"]}
    rows=defaultdict(list);seen=set();pool=defaultdict(list)
    for o in obs["observations"]:
        k=(o["entity"],o["apple_id"]);s=seeds[k]
        require(o["qid"]==s["qid"] and o["storefront"] in {"vn","br","us"} and (k,o["storefront"]) not in seen,"scope mismatch")
        seen.add((k,o["storefront"]));rows[k].append(o)
        if o["status"] in PASS:
            m=o["metadata"];require(m["apple_id"]==k[1] and m["storefront"]==o["storefront"],"identity metadata scope")
            if k[0]=="recording":pool[k[1]].append({"metadata":m,"direct_mbid":s.get("mbid_hint"),"direct_qid":s["qid"],"artist_mbid":None,"origin":"direct_recording_claim"})
    require(all((k,c) in seen for k in seeds for c in ("vn","br")),"missing country observation")
    artists=[];releases={};contexts=[];diagnostics=Counter()
    for k,s in seeds.items():
        good=[o for o in rows[k] if o["status"] in PASS]
        if k[0]=="artist" and good:
            artists.append({"qid":s["qid"],"apple_id":k[1],"mbid_hint":s.get("mbid_hint"),
                "mb_identity_observed":s["mb_verified"],"genre_scope":"artist_only",
                "observations":[o["metadata"] for o in good]})
        if k[0] in {"recording","release_group"}:
            for o in rows[k]:diagnostics[k[0]+":"+o["storefront"]+":"+o["status"]]+=1
    for d in obs["discographies"]:
        k=("artist",d["apple_id"]);s=seeds[k]
        require(d["qid"]==s["qid"] and any(o["status"]=="exact_id_and_name" and o["storefront"]==d["storefront"] for o in rows[k]),"discography scope")
        if not d["identity_verified"]:continue
        for r in d["releases"]:
            require(r["storefront"]==d["storefront"],"release storefront")
            releases[(r["apple_id"],r["storefront"])]=r
        for m in d["top_tracks"]:
            require(m["storefront"]==d["storefront"],"track storefront")
            match=(m.get("artist_id")==d["apple_id"] if m.get("artist_id") else fold(m.get("credit")) in {fold(x) for x in s["names"]})
            contexts.append({"artist_apple_id":d["apple_id"],"track":m,"credit_consistent":match,"genre_scope":"editorial_context_only"})
            if match:pool[m["apple_id"]].append({"metadata":m,"direct_mbid":None,"direct_qid":None,"artist_mbid":s["mbid_hint"] if s["mb_verified"] else None,"origin":"verified_artist_editorial"})
    require(len(pool)<=200,"recording study cap")
    return artists,list(releases.values()),contexts,pool,dict(diagnostics)
def queue(graph):
    result={}
    for route in graph["routes"]:
        require(route["complete"],"route incomplete")
        for r in route["rows"]:
            if r["status"]!="scoped_claim_candidate":continue
            for gid in r["mb"]:
                if not canonical(gid):continue
                k=(r["entity"],gid)
                entry=result.setdefault(k,{"entity":k[0],"mbid":gid,"claims":[]})
                entry["claims"].append({"route":route["route"],"qid":r["qid"],"scope":"direct_typed_wikidata_hint"})
    return list(result.values())

def analyze(prep,obs,previous,graph,client,recordings):
    artists,releases,contexts,pool,diagnostics=assemble(prep,obs)
    old={r["isrc"]:r for r in previous["recordings"]}
    q=queue(graph)
    direct_ids={r["mbid"] for r in q if r["entity"]=="recording" and any(c["route"]==GENRE for c in r["claims"])}
    # Frozen prior graph identity claims are candidates, not genre grants.
    outcomes=[]
    for apple_id,bucket in sorted(pool.items()):
        m=bucket[0]["metadata"];storefronts=sorted({x["metadata"]["storefront"] for x in bucket})
        keys={(fold(x["metadata"].get("title")),fold(x["metadata"].get("credit"))) for x in bucket}
        codes={normalized_isrc(x["metadata"].get("isrc")) for x in bucket}-{None,""}
        lengths=[x["metadata"].get("duration_ms") for x in bucket]
        row={"apple_id":apple_id,"storefronts":storefronts,"origins":sorted({x["origin"] for x in bucket})}
        if len(keys)!=1 or len(codes)>1 or not all(isinstance(x,int) and x>0 for x in lengths) or max(lengths)-min(lengths)>3000:
            outcomes.append({**row,"status":"observation_conflict"});continue
        hints={x["direct_mbid"] for x in bucket if x["direct_mbid"]}
        artist_ids={x["artist_mbid"] for x in bucket if x["artist_mbid"]}
        code=normalized_isrc(m.get("isrc"))
        rec,status,history=lookup(client,m,hints,artist_ids,old.get(code))
        if not rec:outcomes.append({**row,"status":status,"history":history});continue
        # A WD claim may refer to a recording only if the exact recording MBID
        # from the typed claim is identical. Artist/group claims never count.
        wd=rec["id"] in direct_ids
        record_row=evidence(client,rec,wd)
        outcomes.append({**row,"status":status,"history":history,**record_row,"indexed":rec["id"] in recordings})
    # Record the direct candidates which did not surface in Apple editorial data.
    recovered={r["recording_mbid"] for r in outcomes if r.get("recording_mbid")}
    direct_rows=[]
    for gid in sorted(direct_ids-recovered):
        rec,state=record(client,gid)
        if rec:direct_rows.append({"status":"mb_metadata_only",**evidence(client,rec,True),"indexed":gid in recordings})
        else:direct_rows.append({"recording_mbid":gid,"status":"mb_unavailable_or_conflict","http":state,"indexed":gid in recordings})
    strict={r["recording_mbid"] for r in outcomes if r.get("strict_joint") and not r.get("indexed")}
    review={r["recording_mbid"] for r in outcomes if r.get("tier") in {"direct_wikidata_and_mb","direct_wikidata_recording","direct_mb_recording_only","direct_mb_tag_only"} and not r.get("indexed")}
    summary={"artists_identity_confirmed":len(artists),"artist_artwork_declared":sum(any(m["artwork_declared"] for m in a["observations"]) for a in artists),
        "editorial_releases":len({r["apple_id"] for r in releases}),"editorial_tracks":len({x["track"]["apple_id"] for x in contexts}),
        "lead_or_direct_track_ids_audited":len(pool),"track_status":dict(Counter(r["status"] for r in outcomes)),
        "distinct_recordings_exact":len(recovered),"recording_evidence_tiers":dict(Counter(r.get("tier","no_identity") for r in outcomes)),
        "strict_joint_absent":len(strict),"strict_joint_absent_br_observed":len({r["recording_mbid"] for r in outcomes if r.get("recording_mbid") in strict and "br" in r["storefronts"]}),
        "direct_only_review_absent":len(review-strict),"direct_vpop_mbid_candidates":len(direct_ids),
        "mb_only_direct_candidates":len(direct_rows),"mb_only_status":dict(Counter(r["status"] for r in direct_rows)),
        "typed_observation_diagnostics":diagnostics,"all_19_route_queue":dict(Counter(r["entity"] for r in q))}
    return {"scope":"factual_metadata_study_not_production","summary":summary,"artists":artists,"editorial_releases":releases,
            "editorial_track_context":contexts,"recordings":outcomes,"mb_only_direct_recordings":direct_rows,"pop_route_queue":q}

def main():
    p=argparse.ArgumentParser()
    for x in ("prep","observed","previous","graph","bundle","trusted-key","cache","output"):p.add_argument("--"+x,type=Path,required=True)
    a=p.parse_args();read=lambda path:json.loads(path.read_text());graph=read(a.graph);prev=read(a.previous)
    with tempfile.TemporaryDirectory() as tmp:
        dst=Path(tmp)/"verified";now=int(time.time());stage(a.bundle,a.trusted_key,dst,now=now,allow_aged=True)
        baseline,_,_,recordings=read_index(dst/"musicbrainz-index",now)
    require(graph["baseline"]==prev["baseline"]==baseline,"signed generation mismatch")
    report=analyze(read(a.prep),read(a.observed),prev,graph,Client(a.cache),recordings)
    report["baseline"]=baseline;a.output.write_text(json.dumps(report,ensure_ascii=False,indent=2)+"\n")
    print("VPOP_CLASSIFICATION",json.dumps(report["summary"],sort_keys=True))
if __name__=="__main__":main()
