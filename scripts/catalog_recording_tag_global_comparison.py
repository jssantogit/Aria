#!/usr/bin/env python3
"""Compare observed sample vote strength with the eligible snapshot benchmark.

No recording identifiers are used. These are score comparisons, not identity
recall, semantic precision, or a proof that a live sample is a snapshot subset.
"""
import argparse
import json
from pathlib import Path
from catalog_recording_tag_global_eligibility import TAGS

TARGET = 12
ARMS = {"standard": (50,100,200,300), "audio_filter": (50,100)}
FIELDS = set("tag arm budget status error pages raw total decoded unique exact eligible selected baseline_votes ranked_votes ranked_multi ranked_artists baseline_artists cutoff invariant".split())
STATES = {"observed","source_exhausted","partial","invalid_selection"}

def integer(value, field):
    if type(value) is not int or value < 0:
        raise ValueError("invalid integer: " + field)
    return value

def benchmark(report):
    if report.get("scope") != "complete_fixed_corpus_recording_tag_join_to_core_snapshot" or report.get("target") != TARGET:
        raise ValueError("wrong global benchmark scope")
    if not report.get("snapshot"):
        raise ValueError("missing snapshot")
    scenarios = report["scenarios"]
    if len(scenarios) != len(TAGS) or {s["tag"] for s in scenarios} != set(TAGS):
        raise ValueError("invalid global scenarios")
    hist = {tag: {} for tag in TAGS}
    for bucket in report["histogram"]:
        tag = bucket["tag_name"]
        if tag not in hist:
            raise ValueError("unknown global tag")
        if bucket["eligibility"] != "eligible_official_nonvideo":
            continue
        votes = bucket["net_votes"]
        if type(votes) is not int:
            raise ValueError("invalid vote tier")
        if votes <= 0:
            continue
        count = integer(bucket["recording_tag_rows"],"bucket count")
        if count == 0 or votes in hist[tag]:
            raise ValueError("empty or duplicate global tier")
        hist[tag][votes] = count
    result = {}
    for s in scenarios:
        tag = s["tag"]
        tiers = hist[tag]
        count = sum(tiers.values())
        if count != integer(s["eligible_positive"],"eligible_positive"):
            raise ValueError("global eligibility accounting mismatch")
        if sum(n for v,n in tiers.items() if v >= 2) != integer(s["eligible_two_or_more"],"eligible_two_or_more"):
            raise ValueError("global multivote accounting mismatch")
        selected = 0
        vote_sum = 0
        cutoff = None
        above = tied = None
        for votes, n in sorted(tiers.items(),reverse=True):
            take = min(TARGET-selected,n)
            vote_sum += take*votes
            if selected+take == TARGET:
                cutoff,above,tied = votes,selected,n
                break
            selected += take
        if cutoff != s["cutoff_12"] or above != s["strictly_above_cutoff"] or tied != s["tied_at_cutoff"]:
            raise ValueError("global cutoff mismatch")
        result[tag] = {"global_eligible":count,"global_top12_votes":vote_sum if cutoff is not None else None,
                       "global_cutoff":cutoff,"global_above_cutoff":above,"global_tied_at_cutoff":tied}
    return result

def read_samples(path):
    rows = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.startswith("MB_DEPTH|"):
            raise ValueError("unexpected sample row")
        items = [entry.split("=",1) for entry in line.split("|")[1:]]
        if any(len(item)!=2 for item in items):
            raise ValueError("malformed sample row")
        row = dict(items)
        if len(items)!=len(row) or set(row)!=FIELDS:
            raise ValueError("wrong or duplicate sample fields")
        for k in FIELDS - {"tag","arm","status","error","invariant"}:
            try:
                row[k] = int(row[k])
            except ValueError:
                raise ValueError("invalid sample number: "+k) from None
            if k == "total" and row[k] == -1:
                continue
            integer(row[k],k)
        key = row["tag"],row["arm"],row["budget"]
        if key in rows or row["tag"] not in TAGS or row["budget"] not in ARMS.get(row["arm"],()):
            raise ValueError("unexpected or duplicate sample key")
        if row["status"] not in STATES or row["invariant"] not in ("true","false"):
            raise ValueError("unknown sample state")
        if not (row["pages"]*50 >= row["raw"] >= row["decoded"] >= row["unique"] >= row["exact"] >= row["eligible"] >= row["selected"] == min(TARGET,row["eligible"])):
            raise ValueError("sample accounting mismatch")
        if row["raw"] > row["budget"] or row["pages"]*50 > row["budget"] or row["ranked_multi"] > row["selected"]:
            raise ValueError("sample budget or multivote mismatch")
        if row["selected"] == 0 and (row["cutoff"] or row["ranked_votes"]):
            raise ValueError("empty selection has vote evidence")
        if row["selected"] > 0 and (row["cutoff"] <= 0 or row["ranked_votes"] < row["selected"]*row["cutoff"]):
            raise ValueError("invalid selected vote totals")
        rows[key] = row
    expected = {(tag,arm,n) for tag in TAGS for arm,budgets in ARMS.items() for n in budgets}
    if set(rows) != expected:
        raise ValueError("incomplete sample grid")
    return rows

def compare(global_report, samples):
    global_rows = benchmark(global_report)
    result = []
    for key,row in samples.items():
        base = global_rows[key[0]]
        usable = (row["status"] in ("observed","source_exhausted") and
                  row["error"] == "none" and row["invariant"] == "true" and
                  row["selected"] == TARGET and row["ranked_votes"] >= row["baseline_votes"] and
                  base["global_top12_votes"] is not None)
        status = "comparable_observations" if usable else "not_comparable"
        # A negative gap means the API has a greater vote sum than the older
        # snapshot, potentially from changes or different eligibility evidence.
        # It is NOT clamped and it is never interpreted as >100% identity recall.
        gap = base["global_top12_votes"] - row["ranked_votes"] if usable else None
        cutoff_gap = base["global_cutoff"] - row["cutoff"] if usable else None
        result.append({"tag":key[0],"arm":key[1],"budget":key[2],"status":status,
                       "source_status":row["status"],"selected":row["selected"],"sample_raw":row["raw"],
                       "sample_eligible":row["eligible"],"sample_votes":row["ranked_votes"],
                       "sample_cutoff":row["cutoff"],"sample_distinct_artists":row["ranked_artists"],
                       **base,"vote_sum_gap":gap,"cutoff_gap":cutoff_gap,
                       "sample_exceeds_snapshot":gap < 0 if gap is not None else None})
    return {"scope":"aggregate_vote_strength_comparison_not_identity_recall",
            "snapshot":global_report["snapshot"],
            "source_license":global_report.get("source_license"),
            "source_url":global_report.get("source_url"),
            "limitations":["different observation times","SQL and API evidence may differ",
                           "no shared recording IDs","ties do not define a unique global top 12",
                           "no independent semantic precision assessment"],"scenarios":result}

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("global_report",type=Path)
    p.add_argument("sample_report",type=Path)
    p.add_argument("--output",type=Path,required=True)
    a=p.parse_args()
    report=compare(json.loads(a.global_report.read_text(encoding="utf-8")),read_samples(a.sample_report))
    with a.output.open("x",encoding="utf-8") as out:
        json.dump(report,out,indent=2,allow_nan=False)
        out.write("\n")

if __name__ == "__main__":
    main()
