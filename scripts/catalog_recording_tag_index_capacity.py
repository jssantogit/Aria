#!/usr/bin/env python3
"""Estimate a tie-complete compact candidate index from aggregate data only.

No recording MBIDs, names, or database rows are exported. Not a runtime index.
"""
import argparse
import json
from pathlib import Path
from catalog_recording_tag_global_eligibility import TAGS

TARGETS = (12, 24, 48, 96)
CAPS = (128, 256, 512, 1024)

def integer(v, label):
    if type(v) is not int or v < 0:
        raise ValueError("invalid " + label)
    return v

def tier_plan(tiers, target, cap):
    if type(target) is not int or type(cap) is not int or target < 1 or cap < target:
        raise ValueError("invalid target/cap")
    total = 0
    cutoff = None
    above = None
    tied = None
    for vote,count in sorted(tiers.items(), reverse=True):
        if type(vote) is not int or vote <= 0 or integer(count,"tier count") == 0:
            raise ValueError("invalid positive tier")
        previous = total
        total += count
        if total >= target:
            cutoff,above,tied = vote,previous,count
            break
    if cutoff is None:
        status = "underfilled"
    elif total > cap:
        status = "tie_overflow"
    else:
        status = "fits"
    return {"target":target,"cap":cap,"status":status,"eligible_pool":sum(tiers.values()),
            "complete_tier_candidates":total,"cutoff_votes":cutoff,
            "strictly_above_cutoff":above,"tied_at_cutoff":tied,
            "fits_cap":total <= cap,"requires_arbitrary_truncation":total > cap}

def audit(report):
    if report.get("scope") != "complete_fixed_corpus_recording_tag_join_to_core_snapshot" or report.get("target") != 12 or not report.get("snapshot"):
        raise ValueError("wrong aggregate scope")
    scenarios=report["scenarios"]
    if len(scenarios)!=len(TAGS) or {r["tag"] for r in scenarios}!=set(TAGS):
        raise ValueError("incomplete fixed corpus")
    tiers={tag:{} for tag in TAGS}
    for row in report["histogram"]:
        tag=row["tag_name"]
        if tag not in tiers:
            raise ValueError("unexpected tag")
        if row["eligibility"] != "eligible_official_nonvideo":
            continue
        vote=row["net_votes"]
        if type(vote) is not int:
            raise ValueError("invalid votes")
        if vote <= 0:
            continue
        count=integer(row["recording_tag_rows"],"recording_tag_rows")
        if count==0 or vote in tiers[tag]:
            raise ValueError("empty or duplicate tier")
        tiers[tag][vote]=count
    rows=[]
    for s in scenarios:
        tag=s["tag"]
        values=tiers[tag]
        if sum(values.values()) != integer(s["eligible_positive"],"eligible_positive"):
            raise ValueError("global count mismatch")
        if sum(n for v,n in values.items() if v>=2)!=integer(s["eligible_two_or_more"],"eligible_two_or_more"):
            raise ValueError("global multivote mismatch")
        top=tier_plan(values,12,128)
        if (top["cutoff_votes"],top["strictly_above_cutoff"],top["tied_at_cutoff"]) != (
                s["cutoff_12"],s["strictly_above_cutoff"],s["tied_at_cutoff"]):
            raise ValueError("global cutoff mismatch")
        for target in TARGETS:
            for cap in CAPS:
                rows.append({"tag":tag,**tier_plan(values,target,cap)})
    summary=[]
    for target in TARGETS:
        for cap in CAPS:
            subset=[r for r in rows if r["target"]==target and r["cap"]==cap]
            entries=sum(r["complete_tier_candidates"] for r in subset)
            summary.append({"target":target,"cap":cap,
                "fits":sum(r["status"]=="fits" for r in subset),
                "underfilled":sum(r["status"]=="underfilled" for r in subset),
                "tie_overflow":sum(r["status"]=="tie_overflow" for r in subset),
                "complete_tier_candidate_associations":entries,
                # One binary recording UUID (16 bytes), vote int32 (4),
                # primary artist UUID (16); not actual SQLite/JSON size.
                "minimal_fixed_fields_bytes_estimate":entries*36})
    return {"scope":"aggregate_tie_complete_capacity_estimate_not_runtime_index",
            "snapshot":report["snapshot"],"attribution":"MusicBrainz contributors",
            "source_url":report.get("source_url"),
            "source_license":report.get("source_license"),
            "report_license":"CC BY-NC-SA 3.0",
            "report_license_url":"https://creativecommons.org/licenses/by-nc-sa/3.0/",
            "modifications":"Counts of eligible positive-vote recording associations grouped into complete score tiers.",
            "limitations":["fixed 12-tag research corpus, not the complete genre taxonomy",
                "not an export of actual identities","no artist diversity estimate across tiers",
                "byte estimate excludes full ordered credits, container/index overhead and manifest",
                "tie overflow must not be silently truncated",
                "no runtime or distribution authorization"],"summary":summary,"scenarios":rows}

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("report",type=Path)
    p.add_argument("--output",type=Path,required=True)
    a=p.parse_args()
    result=audit(json.loads(a.report.read_text(encoding="utf-8")))
    with a.output.open("x",encoding="utf-8") as f:
        json.dump(result,f,indent=2,allow_nan=False)
        f.write("\n")
    for row in result["summary"]:
        print("MB_INDEX_CAPACITY",json.dumps(row,sort_keys=True))
    for row in result["scenarios"]:
        if row["cap"]==256:
            print("MB_INDEX_TAG",json.dumps(row,sort_keys=True))

if __name__=="__main__":
    main()
