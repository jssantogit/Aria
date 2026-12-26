#!/usr/bin/env python3
"""Cross-check bounded AMS album anchor observations against authenticated MB
GTIN editions and identity-scoped aliases. No provider calls or genre grants."""
import argparse,collections,json,sqlite3,unicodedata,uuid
from pathlib import Path
from aria_source_index import digest,read,require
from aria_index_ams_global_identity_plan import gtin

def key(s):
    return " ".join(unicodedata.normalize("NFKC",s).casefold().split()) if isinstance(s,str) else ""
def same(a,b):return bool(key(a)) and key(a)==key(b)
def uid(blob):return str(uuid.UUID(bytes=blob))
def credit(db,id):
    name,n=db.execute("SELECT name,expected_artists FROM mb.disc_credit WHERE id=?",(id,)).fetchone()
    ids=[uid(x[0]) for x in db.execute("SELECT a.mbid FROM mb.disc_credit_artist c JOIN mb.disc_artist a ON a.id=c.artist WHERE c.credit=? ORDER BY c.position",(id,))]
    require(len(ids)==n,"source credit incomplete")
    return name,ids
def credit_evidence(expected_name,expected_ids,actual_name,native_ids,verified_ids):
    if len(native_ids)!=len(expected_ids) or len(verified_ids)!=len(native_ids) or len(set(native_ids))!=len(native_ids):return None
    known=[x for x in verified_ids if x]
    if any(x not in expected_ids for x in known):return None
    if len(known)==len(expected_ids) and collections.Counter(known)==collections.Counter(expected_ids):return "verified_native_credits"
    return "exact_display_and_credit_count" if same(expected_name,actual_name) else None
def aliases(db,kind,id):
    # Search hints and historical aliases never establish title equivalence.
    return db.execute("""SELECT DISTINCT a.name,t.name FROM al.mb_explicit_alias a
        LEFT JOIN al.mb_alias_type t ON t.kind=a.kind AND t.id=a.alias_type
        WHERE a.kind=? AND a.entity_id=? AND a.ended=0
          AND (a.alias_type IS NULL OR t.name IN('Recording name','Release group name'))""",(kind,id)).fetchall()
def title_evidence(observed,primary,canonical,variants,explicit):
    if same(observed,primary):return "printed_title"
    if same(observed,canonical):return "canonical_title"
    if any(same(observed,v) for v in variants):return "official_edition_title_variant"
    hits=[t for name,t in explicit if same(observed,name)]
    if any(t in ("Recording name","Release group name") for t in hits):return "typed_identity_alias"
    if None in hits:return "untyped_identity_alias_context"
    return None
def compare(db,anchor,edition):
    eid,mbid,group,title,cid=edition;gn=db.execute("SELECT title FROM mb.disc_group WHERE id=?",(group,)).fetchone()[0]
    name,ids=credit(db,cid)
    if ids!=[anchor["owner_mbid"]]:return None,"owner_mbid_mismatch"
    album_title=title_evidence(anchor["title"],title,gn,(),aliases(db,"release_group",group))
    if album_title is None:return None,"album_title_mismatch"
    tracks=db.execute("""SELECT t.disc_position,t.track_position,t.title,t.credit_id,t.duration_ms,r.id,r.mbid,r.title,r.is_video
        FROM ams_source_edition_track t JOIN mb.disc_recording r ON r.id=t.recording WHERE t.edition_id=? ORDER BY t.disc_position,t.track_position""",(eid,)).fetchall()
    provider={(t["disc"],t["pos"]):t for t in anchor["tracks"]}
    if len(tracks)!=len(anchor["tracks"]) or len(provider)!=len(tracks) or len({(t[0],t[1]) for t in tracks})!=len(tracks):return None,"track_count_or_positions_mismatch"
    strict=same(title,anchor["title"]) and same(name,anchor["credit"])
    matches=[]
    for disc,pos,title,cid,duration,rid,recording,canonical,video in tracks:
        obs=provider.get((disc,pos))
        if obs is None or video:return None,"track_position_or_kind_mismatch"
        if not duration or not isinstance(obs["duration"],int) or abs(duration-obs["duration"])>2000:return None,"track_duration_mismatch"
        expected_name,expected_ids=credit(db,cid)
        cd=credit_evidence(expected_name,expected_ids,obs["credit"],obs["native_artist_ids"],obs["verified_artist_mbids"])
        if cd is None:return None,"track_credit_mismatch"
        variants=[r[0] for r in db.execute("SELECT title FROM al.mb_recording_edition_title WHERE recording=? AND track_credit=?",(rid,cid))]
        td=title_evidence(obs["title"],title,canonical,variants,aliases(db,"recording",rid))
        if td is None:return None,"track_title_mismatch"
        strict=strict and same(expected_name,obs["credit"]) and td in ("printed_title","canonical_title")
        unique={r[0] for r in db.execute("SELECT isrc FROM ams_source_unique_isrc WHERE recording=?",(rid,))}
        all_codes={r[0] for r in db.execute("SELECT isrc FROM mb.disc_isrc WHERE recording=?",(rid,))}
        if unique and obs["isrc"] not in unique:return None,"track_unique_isrc_mismatch"
        if not unique and all_codes and obs["isrc"] not in all_codes:return None,"track_source_isrc_mismatch"
        matches.append({"recording_mbid":uid(recording),"apple_id":obs["apple_id"],"disc":disc,"position":pos,"title_evidence":td,"credit_evidence":cd,"status":"unique_isrc_and_anchored_edition" if unique else "anchored_edition_context_without_unique_isrc"})
    return {"edition_mbid":uid(mbid),"album_title_evidence":album_title,"strict_baseline_would_match":strict,"tracks":matches},None
def audit(db,anchors):
    events=[];failures=collections.Counter();tracks=[];titles=collections.Counter()
    for a in anchors:
        row={"album_id":a["album_id"],"status":a["status"]}
        if a["status"]!="complete_anchored_tracklist":events.append(row);continue
        require(gtin(a["gtin"])==a["gtin"] and 1<=len(a["tracks"])<=30 and a["track_count"]==len(a["tracks"]),"invalid anchor")
        candidates=db.execute("SELECT id,mbid,release_group,title,credit_id FROM ams_source_edition WHERE gtin=? ORDER BY id",(a["gtin"],)).fetchall()
        row["source_editions"]=len(candidates)
        if not candidates:row["status"]="gtin_not_in_source";events.append(row);continue
        if len(candidates)>40:row["status"]="gtin_too_ambiguous";events.append(row);continue
        accepted=[];rejected=collections.Counter()
        for e in candidates:
            match,why=compare(db,a,e)
            if match is not None:accepted.append(match)
            else:rejected[why]+=1
        row["candidate_rejections"]=dict(rejected);failures.update(rejected)
        if len(accepted)!=1:
            row["status"]="multiple_edition_matches" if accepted else "no_corroborated_edition"
            events.append(row);continue
        hit=accepted[0];row.update(status="unique_anchored_edition_context",edition_mbid=hit["edition_mbid"],album_title_evidence=hit["album_title_evidence"],strict_baseline_would_match=hit["strict_baseline_would_match"])
        for t in hit["tracks"]:tracks.append(dict(t,album_id=a["album_id"],edition_mbid=hit["edition_mbid"]));titles[t["title_evidence"]]+=1
        events.append(row)
    # A single native Apple recording ID must not nominate conflicting MBIDs.
    by_id=collections.defaultdict(set)
    for t in tracks:by_id[t["apple_id"]].add(t["recording_mbid"])
    conflicts={id for id,m in by_id.items() if len(m)>1}
    for t in tracks:
        if t["apple_id"] in conflicts:t["status"]="conflicting_recording_candidates_quarantined"
    return {"scope":"bounded_anchored_upc_and_alias_evidence_not_production_identity","counts":{"album_statuses":dict(collections.Counter(e["status"] for e in events)),"candidate_rejection_fields":dict(failures),"track_statuses":dict(collections.Counter(t["status"] for t in tracks)),"track_title_evidence":dict(titles),"strict_baseline_editions":sum(e.get("strict_baseline_would_match",False) for e in events),"conflicting_apple_ids":len(conflicts),"distinct_context_recording_mbids":len({t["recording_mbid"] for t in tracks if t["status"]!="conflicting_recording_candidates_quarantined"})},"albums":events,"tracks":tracks}
def main():
    p=argparse.ArgumentParser()
    for k in ("plan","plan-manifest","mb","mb-manifest","alias","alias-manifest","anchors","output"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args();m=read(a.mb_manifest);pm=read(a.plan_manifest);al=read(a.alias_manifest);data=read(a.anchors)
    require(m["scope"]=="global_musicbrainz_unified_candidate_not_production" and digest(a.mb)==m["database_sha256"],"MB provenance")
    require(pm["scope"]=="global_musicbrainz_edition_and_unique_isrc_plan_not_provider_verified" and pm["source_database_sha256"]==m["database_sha256"] and digest(a.plan)==pm["database_sha256"],"plan provenance")
    require(al["scope"]=="musicbrainz_identity_scoped_aliases_not_cross_recording_equivalence" and al["source_database_sha256"]==m["database_sha256"] and digest(a.alias)==al["database_sha256"],"alias provenance")
    require(data["scope"]=="bounded_ams_anchored_upc_metadata_only" and data["calls"]<=90 and len(data["rows"])<=24 and isinstance(data["snapshot"],str) and data["snapshot"],"anchor scope or snapshot")
    with sqlite3.connect(a.plan.resolve().as_uri()+"?mode=ro&immutable=1",uri=True) as db:
        db.execute("ATTACH DATABASE ? AS mb",(a.mb.resolve().as_uri()+"?mode=ro&immutable=1",));db.execute("ATTACH DATABASE ? AS al",(a.alias.resolve().as_uri()+"?mode=ro&immutable=1",))
        result=audit(db,data["rows"])
    result["anchor_snapshot"]=data["snapshot"];result["source_snapshot"]=m["snapshot"];result["anchor_sha256"]=digest(a.anchors);result["plan_sha256"]=pm["database_sha256"];result["alias_sha256"]=al["database_sha256"]
    a.output.write_text(json.dumps(result,ensure_ascii=False,sort_keys=True)+"\n")
    print("ARIA_ANCHORED_UPC_COUNTS",json.dumps(result["counts"],sort_keys=True),flush=True)
if __name__=="__main__":main()
