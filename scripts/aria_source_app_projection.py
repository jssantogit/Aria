#!/usr/bin/env python3
"""Project the verified offline source index to compact, explicitly licensed app assets.
Source identity and positive genre are independent: never promote artist context into recording tags.
"""
import argparse,json,re,unicodedata
from collections import defaultdict,Counter
from pathlib import Path
from aria_source_index import read,require,guid,safe_text,digest
from catalog_musicbrainz_editorial_inventory import read_categories,read_label_crosswalk
from aria_index_catalog_matching import normalized_isrc

def key(s):
    return " ".join(unicodedata.normalize("NFKC",s).strip().lower().split()) if isinstance(s,str) else ""
def numeric(s):return isinstance(s,str) and bool(re.fullmatch("[1-9][0-9]{0,11}",s))
def strong(seed,obs):
    if obs.get("storefront")!="br" or not numeric(obs.get("apple_id")):return False
    aid=obs["apple_id"];code=normalized_isrc(obs.get("isrc"))
    ids=seed["linked_song_ids"];codes=seed["isrcs"]
    direct=aid in ids
    if codes and code and code not in codes:return False
    if not direct and (not code or code not in codes):return False
    if obs.get("proof")!=("direct_link_and_metadata" if direct else "isrc_and_metadata"):return False
    return bool(key(seed["title"])) and key(seed["title"])==key(obs.get("title")) and bool(key(seed["credit"])) and key(seed["credit"])==key(obs.get("credit")) and type(seed["duration_ms"]) is int and type(obs.get("duration_ms")) is int and min(seed["duration_ms"],obs["duration_ms"])>0 and abs(seed["duration_ms"]-obs["duration_ms"])<=3000
def select_diverse(rows,cap):
    rows=sorted(rows,key=lambda r:(-r["votes"],r["proof"]!="direct_link_and_metadata",r["id"]))
    out=[];seen=set();seen_id=set();leads=Counter()
    for max_per in (1,2,3):
        for r in rows:
            if r["mbid"] in seen or r["id"] in seen_id or leads[r["_lead"]]>=max_per:continue
            out.append({k:v for k,v in r.items() if k!="_lead"})
            seen.add(r["mbid"]);seen_id.add(r["id"]);leads[r["_lead"]]+=1
            if len(out)>=cap:return out
    return out
def project(hints,verified,old,root,prov):
    require(hints["scope"]=="typed_offline_provider_identity_hints_not_availability" and verified["scope"]=="br_metadata_identity_only_no_playback" and hints["snapshot"]==verified["snapshot"]=="20261216-002810","scope")
    require(hints["source_index_sha256"]==verified["source_index_sha256"] and hints["queue_sha256"]==verified["queue_sha256"],"provenance mismatch")
    require(old["schema"]==1 and old["purpose"]=="bounded_editorial_hints_not_genre_admission","prior projection scope")
    categories=read_categories(root);labels=read_label_crosswalk(root);route_by_label={labels.get(r["route"],r["route"]):r["route"] for r in categories}
    require(len(route_by_label)==len(categories),"ambiguous taxonomy alias")
    seeds={r["mbid"]:r for r in hints["recordings"]};artist_seeds={r["mbid"]:r for r in hints["artists"]}
    require(len(seeds)==len(hints["recordings"]) and len(artist_seeds)==len(hints["artists"]),"duplicate hints")
    verified_rows=verified["recordings"]
    require(all(r["mbid"] in seeds and strong(seeds[r["mbid"]],r) for r in verified_rows),"unverified recording in provider report")
    id_to_mb=defaultdict(set)
    for r in verified_rows:id_to_mb[r["apple_id"]].add(r["mbid"])
    require(all(len(v)==1 for v in id_to_mb.values()),"provider identity collision")
    require(len({(r["mbid"],r["apple_id"]) for r in verified_rows})==len(verified_rows),"duplicate provider pairs")
    # Pick one equivalent exact provider identity per MB recording, direct link wins.
    matched={}
    for r in sorted(verified_rows,key=lambda x:(x["proof"]!="direct_link_and_metadata",x["apple_id"])):
        matched.setdefault(r["mbid"],r)
    tracks=defaultdict(list)
    for gid,r in matched.items():
        s=seeds[gid]
        for evidence in s["routes"]:
            route=route_by_label.get(evidence["route"])
            if not route:continue
            require(guid(gid) and type(evidence["votes"]) is int and evidence["votes"]>0 and bool(evidence["sources"]),"joint proof missing")
            if not safe_text(s["title"],300) or not safe_text(s["credit"],500):continue
            tracks[route].append({"route":route,"id":r["apple_id"],"mbid":gid,"title":s["title"],"credit":s["credit"],
                "duration_ms":s["duration_ms"],"isrc":normalized_isrc(r.get("isrc")) or "","storefront":"br",
                "tier":"joint_mb_genre_verified_br_metadata","proof":r["proof"],"votes":evidence["votes"],"_lead":s["lead_mbid"]})
    track_rows=[r for route in sorted(tracks) for r in select_diverse(tracks[route],16)]
    existing=old["artists"];seen={(r["route"],r["storefront"],r["id"]) for r in existing};artist_by_route=defaultdict(list)
    for r in verified["artists"]:
        s=artist_seeds.get(r["mbid"])
        require(s and guid(r["mbid"]) and r["apple_id"]==s["apple_id"] and numeric(r["apple_id"]) and r["storefront"]=="br" and key(s["name"])==key(r["name"]),"unverified artist")
        for label in s["routes"]:
            route=route_by_label.get(label)
            if not route or (route,"br",r["apple_id"]) in seen:continue
            artist_by_route[route].append({"route":route,"id":r["apple_id"],"name":s["name"],"mbid":r["mbid"],"storefront":"br",
                "tier":"artist_context_review","proof":"direct_artist_link_and_metadata","artwork_declared":bool(r["artwork_declared"])})
    additions=[]
    for route,rows in sorted(artist_by_route.items()):
        for r in sorted(rows,key=lambda x:(not x["artwork_declared"],key(x["name"]),x["id"])):
            k=(route,"br",r["id"])
            if k in seen:continue
            if sum(x["route"]==route for x in additions)>=12:break
            additions.append(r);seen.add(k)
    # Keep original confirmed V-pop rows byte-logically intact.
    artists=existing+additions
    require(len(artists)<=4096 and len(track_rows)<=8192,"asset count cap")
    license={"data_license":"CC BY-NC-SA 3.0","source":"MusicBrainz contributors; core CC0; supplementary genre metadata CC BY-NC-SA 3.0; Apple catalog identifiers verified in BR; Wikidata CC0 for existing artist hints","license_url":"https://creativecommons.org/licenses/by-nc-sa/3.0/","modification":"exact ID/ISRC and joint genre review; bounded editorial projection, not a playback grant"}
    source={"snapshot":hints["snapshot"],"source_index_sha256":hints["source_index_sha256"],"queue_sha256":hints["queue_sha256"],"inputs":prov,**license}
    artist_asset={**old,"artists":artists,"source_projection":source}
    track_asset={"schema":1,"purpose":"verified_br_source_recording_metadata_not_playback","source_projection":source,"recordings":track_rows}
    summary={"canonical_routes":len(categories),"provider_verified_recordings":len(matched),"provider_verified_artists":len(verified["artists"]),
             "projected_tracks_distinct":len({r["mbid"] for r in track_rows}),"projected_track_rows":len(track_rows),"track_routes":len({r["route"] for r in track_rows}),
             "artist_rows":len(artists),"new_artist_rows":len(additions),"artist_routes":len({r["route"] for r in artists}),"artist_distinct":len({r["id"] for r in artists})}
    return artist_asset,track_asset,summary
def main():
    p=argparse.ArgumentParser()
    for field in ("hints","verified","old-artists","root","provenance","output"):p.add_argument("--"+field,type=Path,required=True)
    a=p.parse_args()
    artists,tracks,summary=project(read(a.hints),read(a.verified),read(a.old_artists),a.root,read(a.provenance))
    a.output.mkdir(parents=True,exist_ok=True)
    for name,obj,cap in (("aria-source-artists-v1.json",artists,1500000),("aria-source-tracks-v1.json",tracks,4000000)):
        p=a.output/name;p.write_text(json.dumps(obj,ensure_ascii=False,separators=(",",":"))+"\n")
        require(p.stat().st_size<=cap,"asset size")
    print("ARIA_SOURCE_APP_PROJECTION",json.dumps(summary,sort_keys=True))
    (a.output/"projection-summary.json").write_text(json.dumps(summary,indent=2)+"\n")
if __name__=="__main__":main()
