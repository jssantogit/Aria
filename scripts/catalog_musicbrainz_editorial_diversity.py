#!/usr/bin/env python3
"""Measure artist diversity across complete MusicBrainz vote tiers.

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
                    "artist_floor_8_possible":measured["distinct_artists"]>=ARTIST_FLOOR,
                }
            item["tiers"]=tiers
            item["capacity_status"]=tiers["12"]["status"]
            item["multi_vote_pool"]=diversity(db,label,2,row["eligible_two_or_more"])
            item["multi_vote_artist_floor_8_possible"]=item["multi_vote_pool"]["distinct_artists"]>=ARTIST_FLOOR
            # Keep compatibility with the original target-12 report fields.
            item["complete_tier"]=tiers["12"]["diversity"]
            item["artist_floor_8_possible"]=tiers["12"]["artist_floor_8_possible"]
        result.append(item)
    summary_by_target=summarize(result)
    return {"scope":"editorial_artist_diversity_planning_only","snapshot":inventory["snapshot"],
            "categories":result,"summary_by_target":summary_by_target,
            "shards_approved":0,"attribution":"MusicBrainz contributors",
            "report_license":"CC BY-NC-SA 3.0",
            "limitations":["complete vote tiers are candidate pools, not curated shelves",
                           "artist counts use distinct credited MBIDs; joint credits may overlap",
                           "multi-vote pool is a feasibility ceiling, not the bounded export selection",
                           "no album or release-group diversity in compact workspace",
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
