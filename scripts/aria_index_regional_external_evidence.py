#!/usr/bin/env python3
"""Scoped independent editorial/source-reference audit, factual metadata only."""
import argparse,json,re,tempfile,time
from collections import Counter,defaultdict
from pathlib import Path
from urllib.parse import urlparse
from aria_index_vpop_classification import Client,lookup,evidence,queue,require
from aria_index_pop_regional_depth_prepare import entities,active,items
from aria_index_specialist_prepare_ams import claim_values
from aria_index_pop_regional_depth_audit import PASS
from aria_index_catalog_matching import fold,normalized_isrc
from aria_index_specialist_census_overlap import read_index,canonical
from stage_musicbrainz_index_assets import stage

def seeds(doc):
    out=[]
    for f in doc["facts"]:
        require(f["genre"]=="v-pop" and f["refs"] and f["apple_identity_url"]=="https://music.apple.com/us/song/"+f["apple_id"],"invalid fact")
        out.append({"qid":"fact:"+f["id"],"entity":"recording","apple_id":f["apple_id"],"names":[f["title"]],
          "credit_names":f["credits"],"credit_apple_ids":[],"isrcs":[],"duration_ms":None,"mb_verified":False,"apple_only":True})
    require(len(out)<=20 and len({x["apple_id"] for x in out})==len(out),"fact cap/duplicate")
    return {"scope":"manual_fact_metadata_not_wikidata","seeds":out}

def reference_summary(graph):
    claims=[]
    for route in graph["routes"]:
        require(route["complete"],"truncated route")
        for r in route["rows"]:
            if r["entity"]=="recording" and r["status"]=="scoped_claim_candidate" and len(r["mb"])==1:
                claims.append({"qid":r["qid"],"mbid":r["mb"][0],"route":route["route"],"genre_qid":route["genre_qid"]})
    require(len({r["qid"] for r in claims})<=350,"reference cap")
    current,http=entities(r["qid"] for r in claims)
    out=[]
    for r in claims:
        item=current.get(r["qid"],{})
        if not item:
            out.append({**r,"status":"entity_unavailable"});continue
        if claim_values(item,"P4404")!={r["mbid"]} or any(claim_values(item,p) for p in ("P434","P436")):
            out.append({**r,"status":"typed_id_changed_or_mixed"});continue
        statements=[s for s in active(item,"P136") if ((s.get("mainsnak",{}).get("datavalue") or {}).get("value") or {}).get("id")==r["genre_qid"]]
        if not statements:
            out.append({**r,"status":"genre_changed"});continue
        refs=[];hosts=set();stated=set();imports=set()
        for s in statements:
            for ref in s.get("references",[]):
                snaks=ref.get("snaks",{});urls=[]
                for snak in snaks.get("P854",[]):
                    v=(snak.get("datavalue") or {}).get("value")
                    if isinstance(v,str) and len(v)<=1024:
                        p=urlparse(v)
                        if p.scheme in {"https","http"} and p.hostname and not p.username and not p.password:
                            hosts.add(p.hostname.lower());urls.append(v)
                for prop,target in (("P248",stated),("P143",imports)):
                    for snak in snaks.get(prop,[]):
                        v=(snak.get("datavalue") or {}).get("value")
                        if isinstance(v,dict) and re.fullmatch(r"Q[1-9][0-9]*",v.get("id","")):target.add(v["id"])
                refs.append({"reference_hash":ref.get("hash"),"urls":sorted(set(urls))})
        status="reference_url_present_unverified" if hosts else "stated_in_only_unverified" if stated else "import_only" if imports else "no_external_reference"
        out.append({**r,"status":status,"hosts":sorted(hosts),"stated_in":sorted(stated),"imported_from":sorted(imports),"references":refs})
    summary={"scoped_claims":len(claims),"distinct_recording_mbids":len({r["mbid"] for r in claims}),"distinct_qids":len(current),
             "outcomes":dict(Counter(r["status"] for r in out)),"http":http,
             "referenced_hosts":dict(Counter(h for r in out for h in r.get("hosts",[]))),
             "vpop":dict(Counter(r["status"] for r in out if r["route"]=="v-pop"))}
    return {"scope":"reference_inventory_not_verified_independent_truth","summary":summary,"claims":out}

def album_matches(f,m):
    return not f["album_id"] or m.get("album_id")==f["album_id"] or f["album_id"] in m.get("album_ids",[])

def fact_tier(f,good,rec=None,mb=None):
    if f["scope"]=="negative_version_control":return "negative_control_rejected" if not good else "negative_control_conflict"
    if not good:return "identity_unconfirmed"
    album_matched=bool(f["album_id"]) and any(album_matches(f,x) for x in good)
    if f["album_id"] and not album_matched:return "edition_unconfirmed_or_conflict"
    if f["scope"]=="specialist_single_release_genre":return "release_scope_review"
    if f["scope"]=="provider_editorial_title_credit_context":return "provider_editorial_review"
    if mb and mb.get("negative_veto"):return "mb_negative_veto"
    if mb and mb.get("strict_joint"):return "existing_strict_mb_and_press"
    return "press_track_exact_mb_review" if rec else "press_track_native_id_review"

def audit(facts,obs,old,client,recordings):
    fs={f["apple_id"]:f for f in facts["facts"]};buckets=defaultdict(list);seen=set()
    old_by_id={r["apple_id"]:r for r in old["recordings"]}
    prior_artists={a["apple_id"]:a["mbid_hint"] for a in old["artists"] if a["mb_identity_observed"] and canonical(a["mbid_hint"])}
    old_apple={x["track"]["apple_id"] for x in old["editorial_track_context"]}|set(old_by_id)
    for o in obs["observations"]:
        aid=o["apple_id"];store=o["storefront"];f=fs[aid]
        require(o["qid"]=="fact:"+f["id"] and o["entity"]=="recording" and store in {"vn","br","us"} and (aid,store) not in seen,"observation scope")
        seen.add((aid,store));buckets[aid].append(o)
    require(all((aid,s) in seen for aid in fs for s in ("vn","br")),"incomplete region observations")
    out=[]
    for aid,f in fs.items():
        rows=buckets[aid];good=[o["metadata"] for o in rows if o["status"] in PASS]
        require(all(m["apple_id"]==aid and m["storefront"] in {"vn","br","us"} for m in good),"metadata scope")
        if f["scope"]=="negative_version_control":
            require(not good,"wrong version admitted")
            rejected=any(o.get("metadata") and o["status"] in {"name_conflict","credit_conflict","scope_conflict"} for o in rows)
            out.append({"fact_id":f["id"],"tier":"negative_control_rejected" if rejected else "negative_control_unobserved","statuses":{o["storefront"]:o["status"] for o in rows}});continue
        base={"fact_id":f["id"],"apple_id":aid,"source_scope":f["scope"],"sources":f["refs"],"apple_identity_url":f["apple_identity_url"],
              "storefronts":sorted(m["storefront"] for m in good),"already_in_prior_apple_pool":aid in old_apple,
              "statuses":{o["storefront"]:o["status"] for o in rows}}
        if not good:
            out.append({**base,"tier":"identity_unconfirmed"});continue
        keys={(fold(m.get("title")),fold(m.get("credit"))) for m in good}
        isrcs={normalized_isrc(m.get("isrc")) for m in good}-{None}
        lengths=[m.get("duration_ms") for m in good]
        if len(keys)!=1 or len(isrcs)>1 or not all(isinstance(x,int) and x>0 for x in lengths) or max(lengths)-min(lengths)>3000:
            out.append({**base,"tier":"regional_metadata_conflict"});continue
        matched=[m for m in good if album_matches(f,m)]
        if not matched:
            out.append({**base,"tier":"edition_unconfirmed_or_conflict","metadata":good});continue
        base["verified_metadata_storefronts"]=sorted(m["storefront"] for m in matched)
        m=matched[0]
        prior=old_by_id.get(aid,{})
        hints={prior["recording_mbid"]} if canonical(prior.get("recording_mbid")) else set()
        ah={prior_artists[v] for x in matched if (v:=x.get("artist_id")) in prior_artists}
        rec,status,history=lookup(client,m,hints,ah,None)
        ev=evidence(client,rec,False) if rec else None
        tier=fact_tier(f,matched,rec,ev)
        out.append({**base,"tier":tier,"metadata":matched,"mb_status":status,"mb_history":history,
                    "provider_explicit_vpop":any({g.strip().lower() for g in x.get("genre_names",[])} & {"v-pop","vietnamese pop"} for x in matched),
                    "mb_evidence":ev,"mbid":rec["id"] if rec else None,"indexed":rec["id"] in recordings if rec else None})
    valid=[r for r in out if r.get("verified_metadata_storefronts")]
    summary={"factual_candidates":len(fs)-2,"negative_controls":sum(r["tier"]=="negative_control_rejected" for r in out),
       "tier_counts":dict(Counter(r["tier"] for r in out)),"exact_apple_id_candidates":len(valid),"explicit_album_link_candidates":sum(bool(fs[r["apple_id"]]["album_id"]) for r in valid),
       "exact_apple_br":sum("br" in r["verified_metadata_storefronts"] for r in valid),
       "exact_apple_vn":sum("vn" in r["verified_metadata_storefronts"] for r in valid),
       "new_apple_ids_br":sum("br" in r["verified_metadata_storefronts"] and not r["already_in_prior_apple_pool"] for r in valid),
       "explicit_provider_vpop":sum(r.get("provider_explicit_vpop",False) for r in valid),
       "exact_mbids":len({r["mbid"] for r in valid if r.get("mbid")}),
       "exact_mbids_absent":len({r["mbid"] for r in valid if r.get("mbid") and not r["indexed"]}),
       "strict_joint_absent":len({r["mbid"] for r in valid if r.get("mb_evidence",{}) and r["mb_evidence"].get("strict_joint") and not r["indexed"]}),
       "press_native_review_br":sum(r["tier"]=="press_track_native_id_review" and "br" in r["verified_metadata_storefronts"] for r in valid),
       "independent_press_track_review_br":sum(r["tier"] in {"press_track_exact_mb_review","press_track_native_id_review"} and "br" in r["verified_metadata_storefronts"] for r in valid)}
    return {"scope":"candidate_study_no_production_admission","summary":summary,"rows":out}

def main():
    p=argparse.ArgumentParser()
    p.add_argument("--mode",choices=["prepare","references","audit"],required=True)
    for n in ("facts","graph","observed","previous","bundle","trusted-key","cache","output"):p.add_argument("--"+n,type=Path)
    a=p.parse_args();read=lambda x:json.loads(x.read_text())
    if a.mode=="prepare":r=seeds(read(a.facts))
    elif a.mode=="references":
        r=reference_summary(read(a.graph));print("POP_REFERENCE_CENSUS",json.dumps(r["summary"],sort_keys=True))
    else:
        previous=read(a.previous)
        with tempfile.TemporaryDirectory() as tmp:
            dst=Path(tmp)/"verified";now=int(time.time());stage(a.bundle,a.trusted_key,dst,now=now,allow_aged=True)
            baseline,_,_,recordings=read_index(dst/"musicbrainz-index",now)
        require(previous["baseline"]==baseline,"signed generation mismatch")
        r=audit(read(a.facts),read(a.observed),previous,Client(a.cache),recordings);r["baseline"]=baseline
        print("VPOP_EXTERNAL_EVIDENCE",json.dumps(r["summary"],sort_keys=True))
    a.output.write_text(json.dumps(r,ensure_ascii=False,indent=2)+"\n")
if __name__=="__main__":main()
