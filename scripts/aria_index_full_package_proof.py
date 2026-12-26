#!/usr/bin/env python3
"""Prove an authenticated ten-component logical index with real entity queries.

The previous nine-component receipt is retained and re-bound to the exact inner
database/manifest hashes. No new media, provider calls or production deployment.
"""
import argparse,hashlib,json,collections
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,read,require
from aria_index_query_bank import start,stable_json,COMPONENTS,ALL_COMPONENTS
from aria_index_entity_query import page_entity,representative_edition,acoustic_evidence
from aria_index_source_evidence_query import source_inventory,page_source_evidence,page_native_source_genre
from aria_index_taxonomy_facets import FACETS,NONMUSIC,native_inventory,native_parent_claims,page_facet_recordings,facet_key

def uid(blob):return str(UUID(bytes=blob))
def raw(s):return UUID(s).bytes
def scalar(db,sql,params=()):return db.execute(sql,params).fetchone()[0]
def subject(ns,blob):return dict(namespace=ns,id=uid(blob))
def full_pages(fetch,expected,n=10):
    cursor=None;seen=set();rows=[];pages=0
    while True:
        p=fetch(n,cursor);pages+=1
        require(len(p["rows"])<=n,"page size")
        for row in p["rows"]:
            k=stable_json(row["identity"]);require(k not in seen,"duplicate entity or occurrence")
            seen.add(k);rows.append(row)
        old=cursor;cursor=p["next"]
        require(cursor is None or old!=cursor,"nonadvancing cursor")
        require(len(rows)<=expected,"more rows than expected")
        if cursor is None:break
    require(len(rows)==expected,"truncated entity query")
    return rows,{"rows":len(rows),"pages":pages,"exhausted":True}

def prove_artist(db,m):
    candidates=db.execute("""SELECT a.mbid,a.name FROM bank.route_artist x JOIN base.disc_artist a ON a.id=x.artist
      WHERE x.route='progressive metal' AND lower(a.name) IN ('haken','opeth','dream theater')
      ORDER BY CASE lower(a.name) WHEN 'haken' THEN 0 WHEN 'opeth' THEN 1 ELSE 2 END,x.direct_votes DESC,a.id""").fetchall()
    q={
      "artist_recordings":"""SELECT COUNT(DISTINCT r.id) FROM base.disc_artist a JOIN base.disc_credit_artist ca ON ca.artist=a.id
        JOIN base.disc_recording r ON r.credit_id=ca.credit WHERE a.mbid=? AND r.is_video=0""",
      "artist_release_groups":"""SELECT COUNT(DISTINCT g.id) FROM base.disc_artist a JOIN base.disc_credit_artist ca ON ca.artist=a.id
        JOIN base.disc_group g ON g.credit_id=ca.credit WHERE a.mbid=?""",
    }
    a=next((x for x in candidates if all(scalar(db,sql,(x["mbid"],))>10 for sql in q.values())),None)
    require(a is not None,"no real artist control with multiple pages")
    sub=subject("musicbrainz_artist",a["mbid"]);params=(a["mbid"],)
    counts={}
    for section,sql in q.items():
        n=scalar(db,sql,params);require(n>10,"insufficient artist control")
        _,check=full_pages(lambda limit,cursor:page_entity(db,m,sub,section,limit,cursor),n)
        counts[section]=check
    return dict(artist_name=a["name"],subject=sub,checks=counts)

def prove_editions(db,m):
    # Select a genuine multi-disc official release with enough positions to
    # exhaust several pages. Group linkage is by exact MBID, not integer ID.
    group=db.execute("""SELECT g.mbid,g.title,eg.id AS edition_group,r.edition,n.n
       FROM bank.route_release_group x JOIN base.disc_group g ON g.id=x.release_group
       JOIN editions.edition_group_identity eg ON eg.mbid=g.mbid
       JOIN editions.representative_edition r ON r.release_group=eg.id
       JOIN editions.edition_track_count n ON n.edition=r.edition
       WHERE x.route='progressive metal' AND n.n BETWEEN 21 AND 80
         AND EXISTS(SELECT 1 FROM editions.edition_medium d WHERE d.edition=r.edition AND d.position>1)
       ORDER BY x.release_group LIMIT 1""").fetchone()
    require(group is not None,"multi-disc edition control absent")
    g=subject("musicbrainz_release_group",group["mbid"])
    rep=representative_edition(db,m,g["id"]);require(rep is not None and rep["track_count"]==group["n"],"representative receipt")
    edition_count=scalar(db,"SELECT COUNT(*) FROM editions.edition WHERE release_group=?",(group["edition_group"],))
    es,ec=full_pages(lambda n,c:page_entity(db,m,g,"group_editions",n,c),edition_count)
    require(sum(x["representative_method"] is not None for x in es)==1,"representative count")
    tracks,tc=full_pages(lambda n,c:page_entity(db,m,rep["identity"],"edition_tracks",n,c),rep["track_count"])
    positions=[(r["disc_position"],r["track_position"],int(r["identity"]["track_id"])) for r in tracks]
    require(positions==sorted(positions) and len({r["disc_position"] for r in tracks})>1,"edition order")
    true_ids=[uid(r[0]) for r in db.execute("""SELECT r.mbid FROM editions.edition_track t JOIN editions.edition_recording_identity r ON r.id=t.recording
       WHERE t.edition=? ORDER BY disc_position,track_position,track_id""",(group["edition"],))]
    require([r["recording_mbid"] for r in tracks]==true_ids,"edition recording sequence")
    return dict(group=g,title=group["title"],representative=rep,editions=ec,tracklist=tc,discs=len({r["disc_position"] for r in tracks}),
       repeated_recording_occurrences=len(tracks)-len(set(true_ids)),base_exact_uuid_present=sum(r["base_recording_mbid"] is not None for r in tracks))

def prove_recording_evidence(db,m):
    checks={}
    for section,sql,count_sql in (
      ("recording_aliases","SELECT r.mbid FROM aliases.mb_explicit_alias a JOIN base.disc_recording r ON r.id=a.entity_id WHERE a.kind='recording' LIMIT 1",
       "SELECT COUNT(*) FROM aliases.mb_explicit_alias a JOIN base.disc_recording r ON r.id=a.entity_id WHERE a.kind='recording' AND r.mbid=?"),
      ("recording_edition_titles","SELECT r.mbid FROM aliases.mb_recording_edition_title a JOIN base.disc_recording r ON r.id=a.recording LIMIT 1",
       "SELECT COUNT(*) FROM aliases.mb_recording_edition_title a JOIN base.disc_recording r ON r.id=a.recording WHERE r.mbid=?"),
      ("recording_isrcs","SELECT r.mbid FROM plan.ams_source_unique_isrc_preferred p JOIN base.disc_recording r ON r.id=p.recording LIMIT 1",
       "SELECT COUNT(*) FROM base.disc_isrc i JOIN base.disc_recording r ON r.id=i.recording WHERE r.mbid=?")):
        v=db.execute(sql).fetchone();require(v is not None,"identity control")
        sub=subject("musicbrainz_recording",v[0]);expected=scalar(db,count_sql,(v[0],))
        require(expected>0,"empty identity control")
        _,p=full_pages(lambda n,c:page_entity(db,m,sub,section,n,c),expected)
        checks[section]=dict(p,subject=sub)
    ac=db.execute("""SELECT a.mbid FROM acoustic.ab_model_rollup a JOIN base.disc_recording r ON r.mbid=a.mbid WHERE a.usable>0
       AND NOT EXISTS(SELECT 1 FROM acoustic.ab_crosspart_quarantine q WHERE q.mbid=a.mbid) LIMIT 1""").fetchone()
    require(ac is not None,"acoustic control")
    ae=acoustic_evidence(db,m,uid(ac[0]));require(ae["state"]=="model_evidence" and ae["usable"]>0,"exact acoustic evidence")
    checks["acoustic"]=dict(subject=subject("musicbrainz_recording",ac[0]),state=ae["state"],usable=ae["usable"])
    return checks

def prove_specialists(db,m):
    inventory=source_inventory(db)
    counts=dict(registry_sources=len(inventory),sources_with_usable_identity=sum(x["usable_identity_edges"]>0 for x in inventory),
       usable_identity_edges=sum(x["usable_identity_edges"] for x in inventory),unresolved_claims=sum(x["unresolved_claims"] for x in inventory),
       native_genre_pairs=sum(x["native_genre_pairs"] for x in inventory),
       apple_historical_identity_pairs=scalar(db,"SELECT COUNT(*) FROM base.verified_provider"),
       apple_artwork_identity_hints=scalar(db,"SELECT COUNT(*) FROM base.artwork_identity"))
    require(counts["registry_sources"]>=92 and counts["sources_with_usable_identity"]>=65 and counts["usable_identity_edges"]>3000000,"lost specialist coverage")
    require(counts["apple_historical_identity_pairs"]>0 and counts["apple_artwork_identity_hints"]>=40448,"lost historical provider data")
    e=db.execute("""SELECT e.mbid FROM base.usable_edge e JOIN base.disc_recording r ON r.mbid=e.mbid WHERE e.kind='recording' LIMIT 1""").fetchone()
    require(e is not None,"specialist link control")
    sub=subject("musicbrainz_recording",e[0]);n=scalar(db,"SELECT COUNT(*) FROM base.usable_edge WHERE kind='recording' AND mbid=?",(e[0],))
    _,links=full_pages(lambda l,c:page_source_evidence(db,m,sub,"specialist_identity",l,c),n)
    v=db.execute("""SELECT p.mbid FROM base.verified_provider p JOIN base.disc_recording r ON r.mbid=p.mbid WHERE p.kind='recording' LIMIT 1""").fetchone()
    require(v is not None,"provider control")
    psub=subject("musicbrainz_recording",v[0]);pn=scalar(db,"SELECT COUNT(*) FROM base.verified_provider WHERE kind='recording' AND mbid=?",(v[0],))
    _,provider=full_pages(lambda l,c:page_source_evidence(db,m,psub,"apple_historical_identity",l,c),pn)
    tag=scalar(db,"SELECT tag FROM base.native_source_genre WHERE source='vocadb' GROUP BY tag ORDER BY COUNT(*) DESC,tag LIMIT 1")
    expected=scalar(db,"SELECT COUNT(*) FROM base.native_source_genre WHERE source='vocadb' AND tag=?",(tag,))
    _,native=full_pages(lambda l,c:page_native_source_genre(db,m,"vocadb",tag,l,c),expected)
    return dict(counts=counts,inventory=inventory,specialist_control=dict(links,subject=sub),
      provider_control=dict(provider,subject=psub),native_control=dict(native,source="vocadb",tag=tag))

def prove_facets(db,m):
    catalog=native_inventory(db)
    roles=dict(collections.Counter(x["role"] for x in catalog))
    require(len(catalog)==1942 and roles.get("excluded_nonmusic")==2,"native vocabulary coverage")
    checks=[]
    for facet in FACETS:
        genre,mid,label,kind=facet_key(db,facet)
        n=scalar(db,"""SELECT COUNT(*) FROM base.global_direct_genre g JOIN base.disc_recording r ON r.id=g.entity_id
          WHERE g.entity='recording' AND g.genre=? AND g.votes>0 AND r.is_video=0
          AND NOT EXISTS(SELECT 1 FROM base.full_genre_quarantine q WHERE q.recording=r.id AND q.genre=g.genre)
          AND NOT EXISTS(SELECT 1 FROM base.global_direct_genre ng JOIN base.full_genre f ON f.id=ng.genre
              WHERE ng.entity='recording' AND ng.entity_id=r.id AND ng.votes>0 AND f.mbid IN (?,?))""",
          (genre,*[raw(x) for x in NONMUSIC]))
        require(n>0,"empty reviewed facet")
        if facet=="symphony":
            _,c=full_pages(lambda n,c:page_facet_recordings(db,m,facet,n,c),n,100)
        else:
            p=page_facet_recordings(db,m,facet,100)
            q=page_facet_recordings(db,m,facet,100,p["next"]) if p["next"] else {"rows":[],"next":None}
            rows=p["rows"]+q["rows"];ids={r["identity"]["id"] for r in rows}
            require(len(rows)==len(ids) and len(rows)<=n and (q["next"] is not None or len(rows)==n),"facet page duplicate or truncation")
            c=dict(rows=len(rows),pages=2 if p["next"] else 1,exhausted=q["next"] is None)
        checks.append(dict(facet=facet,source_label=label,facet_kind=kind,total_eligible=n,check=c,parent_claims=native_parent_claims(db,mid)))
    return dict(native_labels=len(catalog),roles=roles,facets=checks)

def validate_anchored(db,m,report_path,anchors_path):
    report=read(report_path);anchors=read(anchors_path)
    require(report["scope"]=="bounded_anchored_upc_and_alias_evidence_not_production_identity" and
      anchors["scope"]=="bounded_ams_anchored_upc_metadata_only" and
      report["anchor_sha256"]==digest(anchors_path) and report["source_snapshot"]==m["snapshot"] and
      report["plan_sha256"]==m["components"]["plan"]["database_sha256"] and report["alias_sha256"]==m["components"]["aliases"]["database_sha256"],
      "anchored evidence lineage")
    source={a["album_id"]:a for a in anchors["rows"]}
    rows=[];quarantine=[]
    for t in report["tracks"]:
        if t["status"]!="unique_isrc_and_anchored_edition":continue
        a=source[t["album_id"]]
        require(a["status"]=="complete_anchored_tracklist","anchor incomplete")
        obs=[x for x in a["tracks"] if x["disc"]==t["disc"] and x["pos"]==t["position"] and x["apple_id"]==t["apple_id"]]
        require(len(obs)==1,"missing anchored observation")
        recording=raw(t["recording_mbid"]);edition=raw(t["edition_mbid"])
        matches=scalar(db,"""SELECT COUNT(*) FROM plan.ams_source_edition e
          JOIN plan.ams_source_edition_track tr ON tr.edition_id=e.id
          JOIN base.disc_recording r ON r.id=tr.recording
          JOIN plan.ams_source_unique_isrc u ON u.recording=r.id
          WHERE e.mbid=? AND r.mbid=? AND tr.disc_position=? AND tr.track_position=? AND u.isrc=?""",
          (edition,recording,t["disc"],t["position"],obs[0]["isrc"]))
        require(matches==1,"anchor replay failed exact old edition/ISRC identity")
        competing={uid(r[0]) for r in db.execute("SELECT DISTINCT mbid FROM base.verified_provider WHERE kind='recording' AND apple_id=?",(t["apple_id"],))}
        item=dict(recording_mbid=t["recording_mbid"],apple_id=t["apple_id"],edition_mbid=t["edition_mbid"],isrc=obs[0]["isrc"],
          album_id=t["album_id"],title_evidence=t["title_evidence"],status="historical_unique_isrc_and_anchored_edition_not_live_availability")
        if competing-{t["recording_mbid"]}:quarantine.append(dict(item,competing_mbids=sorted(competing)))
        else:rows.append(item)
    require(len(rows)+len(quarantine)==report["counts"]["track_statuses"].get("unique_isrc_and_anchored_edition",0),"anchor accounting")
    return dict(scope="historical_anchored_ams_evidence_not_playback_grants",anchor_sha256=digest(anchors_path),report_sha256=digest(report_path),
      accepted=rows,quarantine=quarantine)

def main():
    p=argparse.ArgumentParser()
    for arg in ("root","pins","prior-proof","anchor-report","anchors","report"):p.add_argument("--"+arg,type=Path,required=True)
    a=p.parse_args()
    db,m=start(a.root,complete=True)
    try:
        pins=read(a.pins);prior=read(a.prior_proof)
        require(set(pins)==set(ALL_COMPONENTS)==set(m["components"]),"incomplete full package")
        nine={k:m["components"][k] for k in COMPONENTS}
        require(prior["scope"]=="nine_component_logical_source_package_proof_not_deployed" and prior["components"]==nine and
          prior["generation"]==hashlib.sha256(stable_json(nine)).hexdigest() and prior["artifact_pins"]=={k:pins[k] for k in COMPONENTS},
          "previous nine-component proof not for this generation")
        edition_manifest=read(a.root/"editions"/"manifest.json")
        counts=edition_manifest["counts"]
        require(counts["official_editions"]>0 and counts["nondata_track_occurrences"]>0 and counts["base_recordings_matched_uuid"]>0 and counts["base_groups_matched_uuid"]>0,
          "edition coverage")
        artist=prove_artist(db,m);print("ARIA_FULL_ARTIST",json.dumps(artist,ensure_ascii=False,sort_keys=True),flush=True)
        edition=prove_editions(db,m);print("ARIA_FULL_EDITION",json.dumps(edition,ensure_ascii=False,sort_keys=True),flush=True)
        recording=prove_recording_evidence(db,m);print("ARIA_FULL_RECORDING_EVIDENCE",json.dumps(recording,sort_keys=True),flush=True)
        specialists=prove_specialists(db,m);print("ARIA_FULL_SPECIALIST_COUNTS",json.dumps(specialists["counts"],sort_keys=True),flush=True)
        facets=prove_facets(db,m);print("ARIA_FULL_TAXONOMY_FACETS",json.dumps(facets,sort_keys=True),flush=True)
        anchor=validate_anchored(db,m,a.anchor_report,a.anchors)
        print("ARIA_FULL_AMS_ANCHORS",json.dumps(dict(accepted=len(anchor["accepted"]),quarantine=len(anchor["quarantine"])),sort_keys=True),flush=True)
        doc=dict(m,scope="ten_component_logical_source_package_proof_not_deployed",artifact_pins=pins,prior_proof_sha256=digest(a.prior_proof),
          inherited_counts=prior["counts"],edition_counts=counts,checks=dict(artist=artist,edition=edition,recording=recording,specialists=specialists,taxonomy_facets=facets),
          anchored_ams_evidence=anchor,pending=["Production server and Android consumer","Unlicensed or unverified source studies not admitted"])
        a.report.write_text(json.dumps(doc,ensure_ascii=False,sort_keys=True)+"\n")
        print("ARIA_FULL_PACKAGE_PROOF",json.dumps(dict(generation=m["generation"],edition_counts=counts,source_counts=specialists["counts"],anchor_accepted=len(anchor["accepted"]),anchor_quarantine=len(anchor["quarantine"])),sort_keys=True),flush=True)
    finally:db.close()
if __name__=="__main__":main()
