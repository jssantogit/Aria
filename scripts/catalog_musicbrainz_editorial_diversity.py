#!/usr/bin/env python3
"""Measure distinct artist identities in complete MusicBrainz vote tiers.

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

def evaluate(db, inventory):
    result=[]
    for row in inventory["categories"]:
        item={"route":row["route"],"evidence_status":row["evidence_status"],
              "publication_status":"review_required","complete_tier":None,"multi_vote_pool":None}
        if row["mbid"] is not None:
            cap=row["capacity"]
            label=row["mb_query_candidate"]
            item["capacity_status"]=cap["status"]
            item["complete_tier"]=diversity(db,label,cap["cutoff_votes"] or 1,
                                            cap["complete_tier_candidates"])
            item["multi_vote_pool"]=diversity(db,label,2,row["eligible_two_or_more"])
            # A measurable shortfall, not an automatic rejection or proof of quality.
            item["artist_floor_8_possible"]=item["complete_tier"]["distinct_artists"]>=8
            item["multi_vote_artist_floor_8_possible"]=item["multi_vote_pool"]["distinct_artists"]>=8
        result.append(item)
    return {"scope":"editorial_artist_diversity_planning_only","snapshot":inventory["snapshot"],
            "categories":result,"shards_approved":0,"attribution":"MusicBrainz contributors",
            "report_license":"CC BY-NC-SA 3.0",
            "limitations":["complete vote tiers are not curated shelves",
                           "artist counts use distinct credited MBIDs; joint credits may overlap",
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
        result=evaluate(db,plan)
    with a.output.open("x",encoding="utf-8") as out:
        json.dump(result,out,ensure_ascii=False,indent=2,allow_nan=False)
        out.write("\n")
    for row in result["categories"]:
        print("MB_EDITORIAL_DIVERSITY "+json.dumps(row,ensure_ascii=False),flush=True)

if __name__=="__main__":
    main()
