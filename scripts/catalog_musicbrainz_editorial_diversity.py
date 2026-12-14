#!/usr/bin/env python3
"""Measure artist and official release-group diversity across MusicBrainz vote tiers.

Read-only trusted scratch workspace. No recording or artist identifiers leave
the aggregate report. This is planning, not authorization to publish shards.
"""
import argparse
from collections import Counter
from contextlib import closing
import json
from pathlib import Path
import sqlite3
from catalog_musicbrainz_editorial_inventory import (
    read_verified_workspace, read_categories, read_label_crosswalk, join_inventory,
)

TARGETS = (12, 24, 48, 96)
CAP = 1024
from catalog_musicbrainz_compact_shard import MAX_ROWS as EXPANDED_CAP
# Explicit scope of the ten previously excluded complete vote tiers.
OVERFLOW_RECOVERY_ROUTES = frozenset({
    "tango", "hardstyle", "dub techno", "hard techno", "gypsy jazz",
    "technical death metal", "brutal death metal", "old school death metal",
    "melodic hardcore", "neofolk",
})
ARTIST_FLOOR = 8

def diversity(db, label, minimum_votes, expected):
    rows = db.execute("""
        SELECT f.recording, a.gid
        FROM tag t JOIN fast_association f ON f.tag=t.id
        JOIN artist_credit_name n ON n.artist_credit=f.artist_credit
        JOIN artist a ON a.id=n.artist
        WHERE t.name=? AND f.votes>=?
        GROUP BY f.recording,a.gid
    """, (label,minimum_votes))
    recordings=set()
    per_artist=Counter()
    for recording, artist in rows:
        recordings.add(recording)
        per_artist[artist]+=1
    if len(recordings)!=expected:
        raise ValueError("artist coverage disagrees with candidate accounting: "+label)
    largest=max(per_artist.values(),default=0)
    return {"recordings":len(recordings), "distinct_artists":len(per_artist),
            "max_recordings_per_artist":largest,
            "largest_artist_share":round(largest/expected,6) if expected else None}

def release_group_diversity(db, label, minimum_votes, expected):
    """Measure official Album/EP/Single release-group coverage without exporting IDs."""
    rows = db.execute("""
        SELECT f.recording, g.release_group, g.primary_type
        FROM tag t
        JOIN fast_association f ON f.tag=t.id
        JOIN recording_release_group g ON g.recording=f.recording
        WHERE t.name=? AND f.votes>=?
        GROUP BY f.recording,g.release_group,g.primary_type
    """, (label, minimum_votes))
    recordings = set()
    per_group = Counter()
    per_recording = Counter()
    group_types = {}
    album_recordings = set()
    memberships = 0
    for recording, group, primary_type in rows:
        previous = group_types.setdefault(group, primary_type)
        if previous != primary_type:
            raise ValueError("release-group primary type conflict: " + label)
        recordings.add(recording)
        per_group[group] += 1
        per_recording[recording] += 1
        memberships += 1
        if primary_type == "Album":
            album_recordings.add(recording)
    if len(recordings) != expected:
        raise ValueError("release-group coverage disagrees with candidate accounting: " + label)
    by_type = Counter(group_types.values())
    album_sizes = [per_group[group] for group, kind in group_types.items() if kind == "Album"]
    largest = max(per_group.values(), default=0)
    largest_album = max(album_sizes, default=0)
    return {
        "recordings": len(recordings),
        "release_group_memberships": memberships,
        "distinct_release_groups": len(per_group),
        "distinct_album_groups": by_type["Album"],
        "distinct_ep_groups": by_type["EP"],
        "distinct_single_groups": by_type["Single"],
        "recordings_with_album_group": len(album_recordings),
        "album_recording_coverage": round(len(album_recordings)/expected, 6) if expected else None,
        "mean_release_groups_per_recording": round(memberships/expected, 6) if expected else None,
        "max_release_groups_per_recording": max(per_recording.values(), default=0),
        "max_recordings_per_release_group": largest,
        "largest_release_group_share": round(largest/expected, 6) if expected else None,
        "max_recordings_per_album_group": largest_album,
        "largest_album_group_share": round(largest_album/expected, 6) if album_sizes else None,
    }


def choose_target(tiers):
    """Choose the smallest complete tier that reaches the artist floor;
    otherwise retain the largest non-overflow candidate pool as best effort.
    Equal-size underfilled pools choose the smallest target descriptor.
    """
    available=[]
    for target in TARGETS:
        row=tiers[str(target)]
        count=row["complete_tier_candidates"]
        if count>0 and row["status"]!="tie_overflow":
            available.append((target,row))
    if not available:
        reason="no_candidates" if all(tiers[str(t)]["complete_tier_candidates"]==0 for t in TARGETS) else "tie_overflow_all_targets"
        return None,reason
    floor=[(target,row) for target,row in available
           if row["diversity"]["distinct_artists"]>=ARTIST_FLOOR]
    if floor:
        return min(target for target,_ in floor),"artist_floor"
    max_rows=max(row["complete_tier_candidates"] for _,row in available)
    target=min(target for target,row in available if row["complete_tier_candidates"]==max_rows)
    return target,"best_effort_largest_pool"

def overflow_recovery_tiers(route, tiers):
    """Only recover an otherwise completely overflowing route; never change
    a baseline recommendation or truncate a vote tier. Preserve measured metrics."""
    if route not in OVERFLOW_RECOVERY_ROUTES or choose_target(tiers)!=(None,"tie_overflow_all_targets"):
        return None
    return {key: dict(row,cap=EXPANDED_CAP,status="fits")
            if row["status"]=="tie_overflow" and CAP<row["complete_tier_candidates"]<=EXPANDED_CAP
            else dict(row,cap=EXPANDED_CAP)
            for key,row in tiers.items()}

def summarize(categories):
    matched=[r for r in categories if r.get("matched") is True]
    result={}
    multi={r["route"] for r in matched if r["multi_vote_pool"]["distinct_artists"]>=ARTIST_FLOOR}
    for target in TARGETS:
        rows=[r["tiers"][str(target)] for r in matched]
        complete={r["route"] for r in matched if r["tiers"][str(target)]["diversity"]["distinct_artists"]>=ARTIST_FLOOR}
        status=Counter(r["status"] for r in rows)
        result[str(target)]={
            "target":target,"cap":CAP,"matched_categories":len(matched),
            "fits":status["fits"],"underfilled":status["underfilled"],
            "tie_overflow":status["tie_overflow"],
            "complete_tier_artist_floor_8":len(complete),
            "multi_vote_artist_floor_8":len(multi),
            "both_pools_artist_floor_8":len(complete & multi),
            "complete_tier_only_artist_floor_8":len(complete - multi),
            "multi_vote_only_artist_floor_8":len(multi - complete),
            "either_pool_artist_floor_8":len(complete | multi),
            "neither_pool_artist_floor_8":len(set(r["route"] for r in matched) - (complete | multi)),
            "complete_tier_candidates":sum(r["complete_tier_candidates"] for r in rows),
            "max_complete_tier_candidates":max((r["complete_tier_candidates"] for r in rows),default=0),
            "overflow_candidates":sum(r["complete_tier_candidates"] for r in rows if r["status"]=="tie_overflow"),
            "at_least_8_release_groups":sum(
                r["tiers"][str(target)]["release_group_diversity"]["distinct_release_groups"]>=8
                for r in matched),
            "at_least_8_album_groups":sum(
                r["tiers"][str(target)]["release_group_diversity"]["distinct_album_groups"]>=8
                for r in matched),
        }
    return result

def evaluate(db, inventory, capacity_report):
    matched_labels={r["mb_query_candidate"] for r in inventory["categories"] if r["mbid"] is not None}
    capacity_rows=[r for r in capacity_report.get("capacity",[])
                   if r.get("cap")==CAP and r.get("target") in TARGETS
                   and r.get("tag") in matched_labels]
    capacity={(r["tag"],r["target"]):r for r in capacity_rows}
    if len(capacity)!=len(capacity_rows):
        raise ValueError("duplicate target/cap capacity row")
    if len(capacity)!=len(matched_labels)*len(TARGETS):
        raise ValueError("missing target/cap capacity rows for official genres")
    result=[]
    for row in inventory["categories"]:
        item={"route":row["route"],"matched":row.get("mbid") is not None,
              "evidence_status":row["evidence_status"],
              "publication_status":"review_required","tiers":None,"multi_vote_pool":None}
        if row["mbid"] is not None:
            label=row["mb_query_candidate"]
            tiers={}
            for target in TARGETS:
                cap=capacity[(label,target)]
                measured=diversity(db,label,cap["cutoff_votes"] or 1,
                                   cap["complete_tier_candidates"])
                tiers[str(target)]={
                    "status":cap["status"],"target":target,"cap":CAP,
                    "eligible_pool":cap["eligible_pool"],
                    "complete_tier_candidates":cap["complete_tier_candidates"],
                    "cutoff_votes":cap["cutoff_votes"],
                    "strictly_above_cutoff":cap["strictly_above_cutoff"],
                    "tied_at_cutoff":cap["tied_at_cutoff"],
                    "diversity":measured,
                    "release_group_diversity":release_group_diversity(
                        db,label,cap["cutoff_votes"] or 1,cap["complete_tier_candidates"]),
                    "artist_floor_8_possible":measured["distinct_artists"]>=ARTIST_FLOOR,
                }
            item["tiers"]=tiers
            item["capacity_status"]=tiers["12"]["status"]
            item["multi_vote_pool"]=diversity(db,label,2,row["eligible_two_or_more"])
            item["multi_vote_release_group_diversity"]=release_group_diversity(
                db,label,2,row["eligible_two_or_more"])
            item["multi_vote_artist_floor_8_possible"]=item["multi_vote_pool"]["distinct_artists"]>=ARTIST_FLOOR
            # Keep compatibility with the original target-12 report fields.
            item["complete_tier"]=tiers["12"]["diversity"]
            item["artist_floor_8_possible"]=tiers["12"]["artist_floor_8_possible"]
            item["recommended_target"],item["recommendation_reason"]=choose_target(tiers)
            recovery=overflow_recovery_tiers(row["route"],tiers)
            selection=tiers
            if recovery is not None:
                target,reason=choose_target(recovery)
                if target is not None:
                    item["recommended_target"],item["recommendation_reason"]=target,reason
                    selection=recovery
            if item["recommended_target"] is not None:
                recommended=selection[str(item["recommended_target"])]
                item["recommended_cap"]=recommended["cap"]
                item["recommended_candidate_rows"]=recommended["complete_tier_candidates"]
                item["recommended_distinct_artists"]=recommended["diversity"]["distinct_artists"]
                item["recommended_artist_floor_reached"]=recommended["artist_floor_8_possible"]
                item["recommended_release_group_diversity"]=recommended["release_group_diversity"]
            else:
                item["recommended_candidate_rows"]=0
                item["recommended_distinct_artists"]=0
                item["recommended_artist_floor_reached"]=False
                item["recommended_release_group_diversity"]=None
        result.append(item)
    summary_by_target=summarize(result)
    matched=[r for r in result if r["matched"]]
    recommendation_counts=Counter(str(r["recommended_target"]) if r["recommended_target"] is not None else "skip"
                                   for r in matched)
    recommendation_summary={
        "matched_categories":len(matched),
        "target_distribution":dict(recommendation_counts),
        "artist_floor_reached":sum(r["recommended_artist_floor_reached"] for r in matched),
        "best_effort_without_floor":sum(r["recommended_target"] is not None and
                                        not r["recommended_artist_floor_reached"] for r in matched),
        "skipped":sum(r["recommended_target"] is None for r in matched),
        "candidate_rows":sum(r["recommended_candidate_rows"] for r in matched),
        "recommended_at_least_8_release_groups":sum(
            r["recommended_release_group_diversity"]["distinct_release_groups"]>=8
            for r in matched if r["recommended_release_group_diversity"] is not None),
        "recommended_at_least_8_album_groups":sum(
            r["recommended_release_group_diversity"]["distinct_album_groups"]>=8
            for r in matched if r["recommended_release_group_diversity"] is not None),
    }
    return {"scope":"editorial_artist_and_release_group_diversity_planning_only","snapshot":inventory["snapshot"],
            "categories":result,"summary_by_target":summary_by_target,
            "recommendation_summary":recommendation_summary,
            "shards_approved":0,"attribution":"MusicBrainz contributors",
            "report_license":"CC BY-NC-SA 3.0",
            "limitations":["complete vote tiers are candidate pools, not curated shelves",
                           "artist counts use distinct credited MBIDs; joint credits may overlap",
                           "multi-vote pool is a feasibility ceiling, not the bounded export selection",
                           "release-group counts are snapshot membership evidence, not proof of storefront availability or artwork",
                            "a recording may belong to multiple official release groups; memberships are not unique recordings",
                           "no live playback, relevance, or storefront proof"]}

def main():
    p=argparse.ArgumentParser(description=__doc__)
    for name in ("workspace","root","output"):
        p.add_argument("--"+name,type=Path,required=True)
    p.add_argument("--snapshot",required=True)
    a=p.parse_args()
    if a.output.exists():
        raise ValueError("output must be new")
    official,capacity=read_verified_workspace(a.workspace,a.snapshot)
    categories=read_categories(a.root)
    labels=read_label_crosswalk(a.root)
    if not set(labels)<={r["route"] for r in categories}:
        raise ValueError("crosswalk references unknown route")
    plan=join_inventory(categories,official,capacity,a.snapshot,labels)
    with closing(sqlite3.connect((a.workspace/"projection.sqlite").resolve().as_uri()
                                 +"?mode=ro&immutable=1",uri=True)) as db:
        result=evaluate(db,plan,capacity)
    with a.output.open("x",encoding="utf-8") as out:
        json.dump(result,out,ensure_ascii=False,indent=2,allow_nan=False)
        out.write("\n")
    for target,summary in result["summary_by_target"].items():
        print("MB_EDITORIAL_DIVERSITY_SUMMARY "+json.dumps(summary,ensure_ascii=False),flush=True)
    for row in result["categories"]:
        print("MB_EDITORIAL_DIVERSITY "+json.dumps(row,ensure_ascii=False),flush=True)

if __name__=="__main__":
    main()
