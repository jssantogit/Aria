#!/usr/bin/env python3
"""Bounded evidence from exact census candidates, with no genre propagation or playback.
Uses the authenticated signed baseline and MusicBrainz public metadata only.
"""
import argparse, hashlib, json, tempfile, time
from collections import Counter, defaultdict
from pathlib import Path
from aria_index_specialist_index_overlap import require
from aria_index_specialist_census_overlap import read_index, canonical
from aria_index_catalog_mb_client import MusicBrainzClient
from aria_index_catalog_mb_evidence import evidence_from_ws
from aria_index_specialist_metadata_pilot import linked_urls
from aria_index_specialist_prepare_ams import apple_ids
from aria_index_specialist_recording_evidence import positive, official_groups, confirm_genres
from catalog_musicbrainz_editorial_inventory import read_categories, read_label_crosswalk
from stage_musicbrainz_index_assets import stage

BROWSE={"metal_archives","progarchives","metal_music_archives","spirit_metal","resident_advisor",
        "jazz_music_archives","vgmdb","generasia","maniadb","mainly_norfolk"}
REC_INC="artist-credits+releases+release-groups+url-rels+tags+genres+work-rels+isrcs"

def lead(rec):
    credit=rec.get("artist-credit") or []
    return (credit[0].get("artist") or {}).get("id") if credit else None

def negative(item):
    return {r.get("name","").strip().lower() for r in item.get("tags",[]) if int(r.get("count") or 0)<0}

def record_evidence(client,gid,sources,required_leads,known,already):
    state,rec,_=client.get(f"recording/{gid}?fmt=json&inc={REC_INC}",retries=1)
    row={"mbid":gid,"sources":sorted(sources),"http":state,"origin_lead_ids":sorted(required_leads)}
    if not rec or rec.get("id")!=gid:
        return {**row,"status":"mb_unavailable_or_conflict"},None
    if rec.get("video") is not False or not canonical(lead(rec)):
        return {**row,"status":"video_or_credit_unconfirmed"},None
    if required_leads and lead(rec) not in required_leads:
        return {**row,"status":"artist_lead_conflict"},None
    row.update({"lead_mbid":lead(rec),"indexed":gid in already})
    evidence=evidence_from_ws(gid,rec)
    if not evidence: return {**row,"status":"identity_metadata_incomplete"},None
    groups=[]
    group_outcomes=[]
    for group_id in official_groups(rec)[:2]:
        status,g,_=client.get(f"release-group/{group_id}?fmt=json&inc=genres+tags",retries=1)
        group_outcomes.append(status)
        if g and g.get("id")==group_id and g.get("primary-type") in {"Album","EP","Single"}:
            groups.append(g)
    joint,direct,group_routes=confirm_genres(rec,groups,known)
    joint=sorted(set(joint)-negative(rec))
    row.update({"status":"exact_identity","official_groups_verified":len(groups),"group_http":group_outcomes,
                "direct_genres":direct,"group_genres":group_routes,"joint_genres":joint,
                "has_isrc":bool(evidence["isrcs"]),"has_explicit_apple_link":bool(evidence["linked_song_ids"])})
    if gid not in already and joint and (evidence["isrcs"] or evidence["linked_song_ids"]):
        evidence["mb_http"]=state
        return row,evidence
    return row,None

def audit(doc,base,artist_index,recording_index,client,root):
    require(doc["signed_baseline"]==base,"signed baseline changed")
    labels=read_label_crosswalk(root)
    tags={labels.get(r["route"],r["route"]):r["route"] for r in read_categories(root)}
    by_record=defaultdict(set); by_artist=defaultdict(set)
    for r in doc["candidate_selection"]:
        gid=r["mbid"];source=r["source"];entity=r["entity"]
        require(canonical(gid) and r["status"]=="candidate_missing_from_signed_shards","candidate identity")
        require(entity in {"artist","recording"} and gid not in (artist_index if entity=="artist" else recording_index),"candidate already indexed")
        (by_artist if entity=="artist" else by_record)[gid].add(source)
    require(len(by_artist)<=167 and len(by_record)<=62,"sample cap")
    artists=[]; recs=[]; ams=[]; resolved={}; path_counts=Counter(); artist_candidates=[]
    required_leads=defaultdict(set)
    # Independently selected recording seeds always take priority over artist-derived candidates.
    direct=set(by_record)
    for gid,sources in sorted(by_artist.items()):
        state,a,_=client.get(f"artist/{gid}?fmt=json&inc=url-rels+genres+tags",retries=1)
        base_row={"mbid":gid,"sources":sorted(sources),"http":state}
        if not a or a.get("id")!=gid:
            artists.append({**base_row,"status":"mb_unavailable_or_conflict"});continue
        apple=apple_ids(linked_urls(a))
        row={**base_row,"status":"exact_artist_identity","type":a.get("type"),"artist_genres":sorted(positive(a,"genres")),"exact_apple_id_count":len(apple)}
        artists.append(row)
        if a.get("type") not in {"Person","Group","Orchestra","Choir"}: continue
        if len(apple)==1 and a.get("name"):
            artist_candidates.append({"mbid":gid,"sources":sorted(sources),"apple_id":next(iter(apple)),"name":a["name"],"proof":"musicbrainz_apple_link"})
        eligible=sorted(s for s in sources & BROWSE if path_counts[s]<2)
        if not eligible: continue
        for s in eligible: path_counts[s]+=1
        status,body,_=client.get(f"recording?artist={gid}&fmt=json&limit=25&inc=artist-credits",retries=1)
        row["browse_http"]=status
        pool={r["id"] for r in (body or {}).get("recordings",[]) if canonical(r.get("id")) and lead(r)==gid and
              r.get("video") is False and r["id"] not in recording_index}
        picks=sorted(pool,key=lambda ident:hashlib.sha256((gid+"|"+ident).encode()).digest())[:2]
        row["browse_candidates"]=len(picks)
        for ident in picks:
            by_record[ident].update(eligible)
            if ident not in direct: required_leads[ident].add(gid)
    require(len(by_record)<=102,"recording expansion cap")
    for gid,sources in sorted(by_record.items()):
        row,evidence=record_evidence(client,gid,sources,required_leads[gid],set(tags),recording_index)
        row["origin"]="exact_source_recording" if gid in direct else "artist_lead_candidate"
        recs.append(row)
        if evidence:
            # One deterministic route per exact MBID for bounded AMS metadata lookup;
            # all corroborated genre labels remain in the result, not inferred from source.
            route=tags[row["joint_genres"][0]]
            sid=hashlib.sha256(("specialist|"+gid).encode()).hexdigest()[:16]
            ams.append({"sample_id":sid,"mbid":gid,"route":route,"tier":"A"})
            resolved[gid]=evidence
    unique=Counter(r["apple_id"] for r in artist_candidates)
    artist_candidates=[r for r in artist_candidates if unique[r["apple_id"]]==1]
    return {"scope":"candidate_evidence_not_production","baseline":base,"artists":artists,"recordings":recs,
            "artist_ams_hints":artist_candidates,"ams_sample":{"snapshot":"20261216-002810","sample":ams},
            "ams_evidence":{"resolved":resolved},"summary":{"artist_candidates":len(artists),
            "artist_outcomes":dict(Counter(r["status"] for r in artists)),"artist_ams_hints":len(artist_candidates),
            "recording_candidates":len(recs),"recording_outcomes":dict(Counter(r["status"] for r in recs)),
            "recordings_with_joint_genre":sum(bool(r.get("joint_genres")) for r in recs),
            "ams_ready":len(ams),"artist_browse_by_source":dict(path_counts),
            "genre_pairs":dict(Counter(g for r in recs for g in r.get("joint_genres",[])))}}

def main():
    p=argparse.ArgumentParser()
    for f in ("bundle","trusted-key","overlap","cache","output"):
        p.add_argument("--"+f,type=Path,required=True)
    a=p.parse_args()
    with tempfile.TemporaryDirectory() as tmp:
        dst=Path(tmp)/"verified";now=int(time.time())
        stage(a.bundle,a.trusted_key,dst,now=now,allow_aged=True)
        baseline,artist_index,_,recording_index=read_index(dst/"musicbrainz-index",now)
        result=audit(json.loads(a.overlap.read_text()),baseline,artist_index,recording_index,MusicBrainzClient(a.cache),Path("."))
    a.output.mkdir(parents=True,exist_ok=True)
    for path,item in [("report.json",result),("sample.json",result["ams_sample"]),("mb-evidence.json",result["ams_evidence"])]:
        (a.output/path).write_text(json.dumps(item,indent=2)+"\n")
    print("SPECIALIST_CANDIDATE_EVIDENCE",json.dumps(result["summary"],sort_keys=True))

if __name__=="__main__": main()
