#!/usr/bin/env python3
"""Build an unsigned adaptive editorial MusicBrainz proof bundle from a verified scratch workspace.

The candidate pool target is selected per route by the diversity report. This
script does not sign, publish, or approve any shard.
"""
import argparse
from collections import Counter
from contextlib import closing
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import sqlite3
from uuid import UUID

from catalog_musicbrainz_compact_shard import TARGETS
from catalog_musicbrainz_editorial_inventory import read_verified_workspace
from catalog_musicbrainz_fast_projection import from_materialized
from catalog_musicbrainz_roundtrip_bundle import write_bundle

from catalog_musicbrainz_editorial_diversity import CAP, EXPANDED_CAP, choose_target, overflow_recovery_tiers
# Must match MusicBrainzDurableBundleStore.MAX_PAYLOAD_BYTES in Android.
MAX_TOTAL_PAYLOAD_BYTES = 32_000_000

def _snapshot_epoch(snapshot):
    return int(datetime.strptime(snapshot,"%Y%m%d-%H%M%S")
               .replace(tzinfo=timezone.utc).timestamp())

def _load_tiers(db, tag):
    return dict(db.execute("SELECT votes,n FROM workspace_tier WHERE tag=?",(tag,)))

def build_bundle(workspace, inventory, diversity, output, report_path, snapshot, generation=1):
    if output.exists() or report_path.exists():
        raise ValueError("bundle and report destinations must be new")
    if output == report_path or output in report_path.parents or report_path in output.parents:
        raise ValueError("bundle and report destinations must not overlap")
    if type(generation) is not int or generation < 1:
        raise ValueError("invalid bundle generation")
    output.parent.mkdir(parents=True,exist_ok=True)
    report_path.parent.mkdir(parents=True,exist_ok=True)
    if inventory.get("scope") != "aria_editorial_index_planning_only":
        raise ValueError("inventory scope mismatch")
    if diversity.get("scope") != "editorial_artist_and_release_group_diversity_planning_only":
        raise ValueError("diversity scope mismatch")
    if (inventory.get("snapshot") != snapshot or diversity.get("snapshot") != snapshot
            or inventory.get("shards_approved") != 0 or diversity.get("shards_approved") != 0):
        raise ValueError("snapshot or approval state mismatch")
    inventory_rows=inventory.get("categories")
    diversity_rows=diversity.get("categories")
    if not isinstance(inventory_rows,list) or not isinstance(diversity_rows,list):
        raise ValueError("missing category rows")
    if (len(inventory_rows) != inventory.get("editorial_categories")
            or len(diversity_rows) != len(inventory_rows)):
        raise ValueError("editorial category accounting mismatch")
    inv_by_route={row["route"]:row for row in inventory_rows}
    div_by_route={row["route"]:row for row in diversity_rows}
    if len(inv_by_route)!=len(inventory_rows) or set(inv_by_route)!=set(div_by_route):
        raise ValueError("duplicate or mismatched editorial route set")
    matched_inventory=sum(row.get("mbid") is not None for row in inventory_rows)
    if (matched_inventory!=inventory.get("matched")
            or len(inventory_rows)-matched_inventory!=inventory.get("unmatched")):
        raise ValueError("inventory matched/unmatched accounting mismatch")
    official,_=read_verified_workspace(workspace,snapshot)
    projection=workspace/"projection.sqlite"
    db=sqlite3.connect(projection.resolve().as_uri()+"?mode=ro&immutable=1",uri=True)
    results=[]
    status_counts=Counter()
    target_counts=Counter()
    reasons=Counter()
    total_candidate_rows=0
    total_payload_bytes=0
    max_shard_bytes=0
    floor_reached=0
    best_effort=0
    skipped=0
    try:
        for route in sorted(inv_by_route):
            inv=inv_by_route[route]
            row=div_by_route[route]
            inventory_matched=inv.get("mbid") is not None
            if row.get("matched") is not inventory_matched:
                raise ValueError("inventory/diversity match status differs: "+route)
            if row.get("evidence_status") != inv.get("evidence_status"):
                raise ValueError("inventory/diversity evidence status differs: "+route)
            if not inventory_matched:
                if row.get("recommended_target") is not None:
                    raise ValueError("unmatched route received a target")
                continue
            target=row.get("recommended_target")
            reason=row.get("recommendation_reason")
            if target is None:
                if reason not in ("no_candidates","tie_overflow_all_targets"):
                    raise ValueError("invalid skipped recommendation reason: "+route)
                reasons[reason]+=1
                if (row.get("recommended_candidate_rows")!=0
                        or row.get("recommended_distinct_artists")!=0
                        or row.get("recommended_artist_floor_reached") is not False
                        or row.get("recommended_release_group_diversity") is not None):
                    raise ValueError("skipped recommendation carries candidate metrics: "+route)
                skipped+=1
                continue
            if type(target) is not int or target not in TARGETS:
                raise ValueError("unsupported adaptive target: "+route)
            if reason not in ("artist_floor","best_effort_largest_pool"):
                raise ValueError("invalid selected recommendation reason: "+route)
            reasons[reason]+=1
            genre_text=inv.get("mbid")
            tag=inv.get("mb_query_candidate")
            if not isinstance(genre_text,str) or not isinstance(tag,str) or not tag:
                raise ValueError("matched route missing exact official identity: "+route)
            genre=UUID(genre_text)
            official_row=official.get(tag)
            if official_row is None or official_row[1] != str(genre):
                raise ValueError("editorial route disagrees with verified workspace identity: "+route)
            workspace_gid=db.execute("SELECT gid FROM workspace_genre WHERE tag=?",(tag,)).fetchone()
            if workspace_gid is None or workspace_gid[0] != str(genre):
                raise ValueError("workspace genre identity mismatch: "+route)
            tier=row.get("tiers",{}).get(str(target))
            cap=row.get("recommended_cap",CAP)
            if cap==EXPANDED_CAP:
                recovery=overflow_recovery_tiers(route,row.get("tiers",{}))
                if recovery is None or choose_target(recovery)!=(target,reason):
                    raise ValueError("unapproved overflow recovery: "+route)
                tier=recovery[str(target)]
            elif cap!=CAP:
                raise ValueError("unsupported adaptive row cap: "+route)
            if not isinstance(tier,dict) or tier.get("cap")!=cap:
                raise ValueError("recommended target has no compatible measured tier: "+route)
            group_metrics=row.get("recommended_release_group_diversity")
            if not isinstance(group_metrics,dict) or group_metrics!=tier.get("release_group_diversity"):
                raise ValueError("recommendation release-group evidence differs from selected tier: "+route)
            group_count=group_metrics.get("distinct_release_groups")
            album_count=group_metrics.get("distinct_album_groups")
            memberships=group_metrics.get("release_group_memberships")
            if (group_metrics.get("recordings")!=tier.get("complete_tier_candidates")
                    or type(group_count) is not int or group_count<1
                    or type(album_count) is not int or not 0<=album_count<=group_count
                    or type(memberships) is not int or memberships<group_count):
                raise ValueError("recommended release-group metrics are inconsistent: "+route)
            if (row.get("recommended_candidate_rows")!=tier.get("complete_tier_candidates")
                    or row.get("recommended_distinct_artists")!=tier.get("diversity",{}).get("distinct_artists")
                    or row.get("recommended_artist_floor_reached")!=tier.get("artist_floor_8_possible")
                    or row.get("recommended_release_group_diversity")!=tier.get("release_group_diversity")
                    or row.get("recommended_artist_floor_reached") is not (reason=="artist_floor")):
                raise ValueError("recommendation summary differs from selected tier: "+route)
            expected_tiers=_load_tiers(db,tag)
            if not expected_tiers:
                raise ValueError("recommended route has no vote tiers: "+route)
            result=from_materialized(db,genre,tag,_snapshot_epoch(snapshot),target,
                                     expected_tiers,cap=cap)
            for field,actual in (
                ("status",result.status),
                ("eligible_pool",result.eligible),
                ("complete_tier_candidates",result.complete_rows),
                ("cutoff_votes",result.cutoff),
                ("strictly_above_cutoff",result.above),
                ("tied_at_cutoff",result.tied),
            ):
                expected=tier.get(field)
                if field in ("strictly_above_cutoff","tied_at_cutoff") and expected is None:
                    expected=0
                if actual != expected:
                    raise ValueError("adaptive tier differs from verified report: "+route+" "+field)
            if result.status == "tie_overflow":
                raise ValueError("adaptive planner selected an overflowing tier: "+route)
            if result.payload is None or result.complete_rows <= 0:
                raise ValueError("adaptive planner selected an empty shard: "+route)
            if hashlib.sha256(result.payload).hexdigest()!=result.sha256:
                raise ValueError("encoded shard digest mismatch: "+route)
            results.append((genre,tag,target,result))
            status_counts[result.status]+=1
            target_counts[str(target)]+=1
            total_candidate_rows+=result.complete_rows
            total_payload_bytes+=len(result.payload)
            max_shard_bytes=max(max_shard_bytes,len(result.payload))
            if row.get("recommended_artist_floor_reached"):
                floor_reached+=1
            else:
                best_effort+=1
    finally:
        db.close()
    if len(results)+skipped != matched_inventory:
        raise ValueError("adaptive recommendation accounting differs from matched inventory")
    recommendation_summary=diversity.get("recommendation_summary")
    recommended_rows=[row for row in diversity_rows if row.get("recommended_target") is not None]
    release_group_floor_8=sum(
        row["recommended_release_group_diversity"]["distinct_release_groups"]>=8
        for row in recommended_rows
    )
    album_group_floor_8=sum(
        row["recommended_release_group_diversity"]["distinct_album_groups"]>=8
        for row in recommended_rows
    )
    expected_distribution=dict(target_counts)
    if skipped:
        expected_distribution["skip"]=skipped
    if not isinstance(recommendation_summary,dict) or any((
        recommendation_summary.get("matched_categories")!=matched_inventory,
        recommendation_summary.get("target_distribution")!=expected_distribution,
        recommendation_summary.get("artist_floor_reached")!=floor_reached,
        recommendation_summary.get("recommended_at_least_8_release_groups")!=release_group_floor_8,
        recommendation_summary.get("recommended_at_least_8_album_groups")!=album_group_floor_8,
        recommendation_summary.get("best_effort_without_floor")!=best_effort,
        recommendation_summary.get("skipped")!=skipped,
        recommendation_summary.get("candidate_rows")!=total_candidate_rows,
    )):
        raise ValueError("top-level diversity recommendation summary mismatch")
    if not results:
        raise ValueError("adaptive policy selected no usable shards")
    if total_payload_bytes > MAX_TOTAL_PAYLOAD_BYTES:
        raise ValueError("adaptive bundle exceeds durable installation payload limit")
    count=write_bundle(output,_snapshot_epoch(snapshot),results,generation=generation)
    if count!=len(results):
        raise ValueError("bundle entry count differs from adaptive selection")
    properties=dict(line.split("=",1) for line in (output/"expected.properties").read_text(encoding="utf-8").splitlines())
    if int(properties.get("entries","-1"))!=count:
        raise ValueError("bundle expected-properties count mismatch")
    ordered=sorted(results,key=lambda item:(item[0].bytes,item[2]))
    for index,(_,tag,target,result) in enumerate(ordered):
        prefix=f"entry.{index}."
        expected_values={
            "tag":tag,"target":str(target),"eligible":str(result.eligible),
            "rows":str(result.complete_rows),"cutoff":str(result.cutoff or 0),
            "above":str(result.above),"tied":str(result.tied),"bytes":str(len(result.payload)),
        }
        if any(properties.get(prefix+key)!=value for key,value in expected_values.items()):
            raise ValueError("written bundle descriptor differs from selected result")
        data=(output/f"shard-{index}.bin").read_bytes()
        if len(data)!=len(result.payload) or hashlib.sha256(data).hexdigest()!=result.sha256:
            raise ValueError("written bundle shard digest mismatch")
    report={
        "scope":"unsigned_adaptive_editorial_bundle",
        "snapshot":snapshot,
        "editorial_categories":len(inventory_rows),
        "matched_categories":inventory.get("matched"),
        "unmatched_categories":inventory.get("unmatched"),
        "recommended_categories":len(results)+skipped,
        "bundle_entries":count,
        "target_distribution":dict(target_counts),
        "status_counts":dict(status_counts),
        "recommendation_reasons":dict(reasons),
        "artist_floor_reached":floor_reached,
        "release_group_floor_8":release_group_floor_8,
        "album_group_floor_8":album_group_floor_8,
        "best_effort_without_artist_floor":best_effort,
        "skipped_recommendations":skipped,
        "candidate_rows":total_candidate_rows,
        "payload_bytes":total_payload_bytes,
        "payload_budget_bytes":MAX_TOTAL_PAYLOAD_BYTES,
        "remaining_payload_budget_bytes":MAX_TOTAL_PAYLOAD_BYTES-total_payload_bytes,
        "max_shard_bytes":max_shard_bytes,
        "shards_approved":0,
        "limitations":["unsigned scratch bundle only","no live provider revalidation",
                       "release-group metrics are offline membership evidence only",
                       "no live release-group diversity floor, storefront availability or artwork proof",
                       "not approved for publication"],
    }
    with report_path.open("x",encoding="utf-8") as out:
        json.dump(report,out,indent=2,allow_nan=False)
        out.write("\n")
    print("MB_EDITORIAL_ADAPTIVE_BUNDLE "+json.dumps(report,sort_keys=True),flush=True)
    return report

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    for name in ("workspace","inventory","diversity","output","report"):
        parser.add_argument("--"+name,type=Path,required=True)
    parser.add_argument("--snapshot",required=True)
    parser.add_argument("--generation",type=int,default=1)
    args=parser.parse_args()
    build_bundle(args.workspace,
        json.loads(args.inventory.read_text(encoding="utf-8")),
        json.loads(args.diversity.read_text(encoding="utf-8")),
        args.output,args.report,args.snapshot,args.generation)

if __name__=="__main__":
    main()
