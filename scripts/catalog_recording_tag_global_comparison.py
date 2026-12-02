#!/usr/bin/env python3
"""Compare live candidate vote strength with a signed global snapshot.

No recording identifiers are used. This is not identity recall, semantic
precision, popularity, or proof that the API sample is a snapshot subset.
"""
import argparse
import json
from pathlib import Path
from catalog_recording_tag_global_eligibility import TAGS

TARGET = 12
ARMS = {"standard": (50,100,200,300), "audio_filter": (50,100)}
BASE_FIELDS = set("tag arm budget status error pages raw total decoded unique exact eligible selected baseline_votes ranked_votes ranked_multi ranked_artists baseline_artists cutoff invariant".split())
OPTIONAL_NUMERIC = set("diverse_votes diverse_multi diverse_artists diverse_max_artist_count diverse_cutoff lead_diverse_votes lead_diverse_artists lead_diverse_max_artist_count".split())
DEPTH_V2_NUMERIC = set("identical_duplicate_groups duplicate_conflicts ranked_lead_artists ranked_max_lead_artist_count lead_tie_votes lead_tie_artists lead_tie_max_artist_count".split())
UNION_V2_NUMERIC = set("identical_duplicate_groups union_ranked_lead_artists union_ranked_max_lead_artist_count lead_tie_votes lead_tie_artists lead_tie_max_artist_count lead_vote_gain_vs_standard_lead lead_artist_gain_vs_standard_lead".split())
OFFSET_V2_NUMERIC = {"lead_tie_votes","lead_tie_artists"}
V2_FLAG = {"lead_tie_invariant"}
STRING_FIELDS = {"tag","arm","status","error","invariant","diverse_invariant","lead_diverse_invariant"}
OFFSET_FIELDS = set("tag offset status error total raw decoded eligible selected votes multi lead_artists max_lead_artist_count invariant".split())
UNION_FIELDS = set("tag status standard_pages filtered_pages standard_raw filtered_raw combined_raw combined_decoded merged_unique conflicts standard_error filtered_error eligible selected standard_votes filtered_votes union_votes union_artists union_max_artist_count diverse_votes diverse_artists diverse_max_artist_count lead_diverse_votes lead_diverse_artists lead_diverse_max_artist_count lead_diverse_invariant vote_gain_vs_standard artist_gain_vs_standard invariant".split())

def parse_fields(line, prefix):
    if not line.startswith(prefix):
        raise ValueError("unexpected report row")
    items = [entry.split("=",1) for entry in line.split("|")[1:]]
    if any(len(item) != 2 for item in items):
        raise ValueError("malformed report row")
    row = dict(items)
    if len(items) != len(row):
        raise ValueError("duplicate report field")
    return row

def as_int(row, field, allow_negative=False):
    try:
        value = int(row[field])
    except (KeyError, ValueError):
        raise ValueError("invalid numeric field: " + field) from None
    if not allow_negative:
        integer(value, field)
    return value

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
    for scenario in scenarios:
        tag = scenario["tag"]
        tiers = hist[tag]
        count = sum(tiers.values())
        if count != integer(scenario["eligible_positive"],"eligible_positive"):
            raise ValueError("global eligibility accounting mismatch")
        if sum(n for v,n in tiers.items() if v >= 2) != integer(scenario["eligible_two_or_more"],"eligible_two_or_more"):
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
        if cutoff != scenario["cutoff_12"] or above != scenario["strictly_above_cutoff"] or tied != scenario["tied_at_cutoff"]:
            raise ValueError("global cutoff mismatch")
        result[tag] = {"global_eligible":count,"global_top12_votes":vote_sum if cutoff is not None else None,
                       "global_cutoff":cutoff,"global_above_cutoff":above,"global_tied_at_cutoff":tied}
    return result

def read_samples(path):
    rows = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.startswith("MB_DEPTH|"):
            continue
        row = parse_fields(line,"MB_DEPTH|")
        allowed = BASE_FIELDS | OPTIONAL_NUMERIC | {"diverse_invariant","lead_diverse_invariant"} | DEPTH_V2_NUMERIC | V2_FLAG
        if not BASE_FIELDS.issubset(row) or set(row)-allowed:
            raise ValueError("wrong or missing sample fields")
        # Versioned extension fields must appear together, not selectively.
        extension = DEPTH_V2_NUMERIC | V2_FLAG
        if set(row) & extension and not extension.issubset(row):
            raise ValueError("incomplete depth extension")
        for field in (BASE_FIELDS | OPTIONAL_NUMERIC | DEPTH_V2_NUMERIC) - STRING_FIELDS:
            if field in row:
                row[field] = as_int(row,field,allow_negative=(field=="total"))
        if row["total"] < -1:
            raise ValueError("invalid source total")
        for field in ("invariant","diverse_invariant","lead_diverse_invariant","lead_tie_invariant"):
            if field in row and row[field] not in ("true","false"):
                raise ValueError("invalid selector invariant field")
            if field in row and row[field] != "true":
                raise ValueError("selector invariant failed")
        key = row["tag"],row["arm"],row["budget"]
        if key in rows or row["tag"] not in TAGS or row["budget"] not in ARMS.get(row["arm"],()):
            raise ValueError("unexpected or duplicate sample key")
        if row["status"] not in ("observed","source_exhausted","partial","budget_exhausted","unavailable"):
            raise ValueError("unknown sample state")
        if not (row["pages"]*50 >= row["raw"] >= row["decoded"] >= row["unique"] >= row["exact"] >= row["eligible"] >= row["selected"] == min(TARGET,row["eligible"])):
            raise ValueError("sample accounting mismatch")
        if row["raw"] > row["budget"] or row["pages"]*50 > row["budget"] or row["ranked_multi"] > row["selected"]:
            raise ValueError("sample budget or multivote mismatch")
        if row["selected"] == 0 and (row["cutoff"] or row["ranked_votes"]):
            raise ValueError("empty selection has vote evidence")
        if row["selected"] > 0 and (row["cutoff"] <= 0 or row["ranked_votes"] < row["selected"]*row["cutoff"]):
            raise ValueError("invalid selected vote totals")
        if "diverse_votes" in row and row["diverse_votes"] > row["ranked_votes"]:
            raise ValueError("diversity selector exceeded strict vote maximum")
        if "lead_diverse_votes" in row and row["lead_diverse_votes"] > row["ranked_votes"]:
            raise ValueError("lead diversity selector exceeded strict vote maximum")
        if "lead_tie_votes" in row and (row["lead_tie_votes"] != row["ranked_votes"] or
                row["lead_tie_artists"] > row["selected"] or row["lead_tie_max_artist_count"] > row["selected"]):
            raise ValueError("lead tie vote or artist invariant failed")
        rows[key] = row
    expected = {(tag,arm,n) for tag in TAGS for arm,budgets in ARMS.items() for n in budgets}
    if set(rows) != expected:
        raise ValueError("incomplete sample grid")
    return rows

def read_unions(path):
    rows = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.startswith("MB_DEPTH_UNION|"):
            continue
        row = parse_fields(line,"MB_DEPTH_UNION|")
        if set(row) not in (UNION_FIELDS, UNION_FIELDS | UNION_V2_NUMERIC | V2_FLAG):
            raise ValueError("wrong or missing union fields")
        numeric = set(row) - {"tag","status","standard_error","filtered_error","lead_diverse_invariant","invariant","lead_tie_invariant"}
        for field in numeric:
            row[field] = as_int(row,field,allow_negative=field in {"vote_gain_vs_standard","artist_gain_vs_standard","lead_vote_gain_vs_standard_lead","lead_artist_gain_vs_standard_lead"})
        if row["tag"] not in TAGS or row["tag"] in rows:
            raise ValueError("unexpected or duplicate union tag")
        if row["status"] not in ("observed","partial"):
            raise ValueError("unknown union status")
        if row["invariant"] != "true" or row["lead_diverse_invariant"] != "true":
            raise ValueError("union selector invariant failed")
        if row["combined_raw"] != row["standard_raw"] + row["filtered_raw"]:
            raise ValueError("union raw accounting mismatch")
        if not (row["standard_pages"]*50 >= row["standard_raw"] and
                row["filtered_pages"]*50 >= row["filtered_raw"] and
                row["combined_decoded"] <= row["combined_raw"] and
                row["merged_unique"] <= row["combined_decoded"] and
                row["eligible"] <= row["merged_unique"] and
                row["selected"] == min(TARGET,row["eligible"])):
            raise ValueError("union candidate accounting mismatch")
        if row["diverse_votes"] > row["union_votes"] or row["lead_diverse_votes"] > row["union_votes"]:
            raise ValueError("union diversity selector exceeded strict vote maximum")
        if "lead_tie_votes" in row and (row["lead_tie_invariant"] != "true" or
                row["lead_tie_votes"] != row["union_votes"] or row["lead_tie_artists"] > row["selected"] or
                row["lead_tie_max_artist_count"] > row["selected"]):
            raise ValueError("union lead tie invariant failed")
        rows[row["tag"]] = row
    if set(rows) != set(TAGS):
        raise ValueError("incomplete union corpus")
    return rows

def read_offsets(path):
    rows = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.startswith("MB_DEPTH_OFFSET|"):
            continue
        row = parse_fields(line,"MB_DEPTH_OFFSET|")
        if set(row) not in (OFFSET_FIELDS, OFFSET_FIELDS | OFFSET_V2_NUMERIC | V2_FLAG):
            raise ValueError("wrong or missing offset fields")
        numeric = set(row) - {"tag","status","error","invariant","lead_tie_invariant"}
        for field in numeric:
            row[field] = as_int(row,field,allow_negative=field=="total")
        if row["total"] < -1:
            raise ValueError("invalid offset total")
        if row["tag"] not in TAGS or row["offset"] not in (300,500,1000,2000,5000,10000):
            raise ValueError("unexpected offset probe key")
        if row["status"] not in ("observed","partial","source_exhausted"):
            raise ValueError("invalid offset probe status")
        if row["invariant"] != "true":
            raise ValueError("offset selector invariant failed")
        if not (row["raw"] <= 50 and row["decoded"] <= row["raw"] and
                row["eligible"] <= row["decoded"] and row["selected"] == min(TARGET,row["eligible"]) and
                row["multi"] <= row["selected"] and row["lead_artists"] <= row["selected"] and
                row["max_lead_artist_count"] <= row["selected"]):
            raise ValueError("offset candidate accounting mismatch")
        if "lead_tie_votes" in row and (row["lead_tie_invariant"] != "true" or
                row["lead_tie_votes"] != row["votes"] or row["lead_tie_artists"] > row["selected"]):
            raise ValueError("offset lead tie invariant failed")
        key = row["tag"],row["offset"]
        if key in rows:
            raise ValueError("duplicate offset probe")
        rows[key] = row
    expected = {(tag,offset) for tag in TAGS for offset in (500,1000,2000,5000,10000)}
    if set(rows) not in (expected, {(tag,300) for tag in TAGS}):
        raise ValueError("incomplete offset probe grid")
    return rows

def compare(global_report, samples, unions=None, offsets=None):
    global_rows = benchmark(global_report)
    result = []
    for key,row in samples.items():
        base = global_rows[key[0]]
        usable = (row["status"] in ("observed","source_exhausted") and
                  row["error"] == "none" and row["invariant"] == "true" and
                  row["selected"] == TARGET and row["ranked_votes"] >= row["baseline_votes"] and
                  base["global_top12_votes"] is not None)
        status = "comparable_observations" if usable else "not_comparable"
        gap = base["global_top12_votes"] - row["ranked_votes"] if usable else None
        cutoff_gap = base["global_cutoff"] - row["cutoff"] if usable else None
        result.append({"tag":key[0],"arm":key[1],"budget":key[2],"status":status,
                       "source_status":row["status"],"selected":row["selected"],"sample_raw":row["raw"],
                       "sample_eligible":row["eligible"],"sample_votes":row["ranked_votes"],
                       "sample_cutoff":row["cutoff"],"sample_distinct_artists":row["ranked_artists"],
                       "sample_diverse_votes":row.get("diverse_votes"),
                       "sample_diverse_artists":row.get("diverse_artists"),
                       "sample_lead_diverse_votes":row.get("lead_diverse_votes"),
                       "sample_lead_diverse_artists":row.get("lead_diverse_artists"),
                       "sample_lead_tie_votes":row.get("lead_tie_votes"),
                       "sample_lead_tie_artists":row.get("lead_tie_artists"),
                       "sample_lead_tie_max_artist_count":row.get("lead_tie_max_artist_count"),
                       **base,"vote_sum_gap":gap,"cutoff_gap":cutoff_gap,
                       "sample_exceeds_snapshot":gap < 0 if gap is not None else None})
    for tag,row in (unions or {}).items():
        base = global_rows[tag]
        usable = (row["status"] == "observed" and row["selected"] == TARGET and
                  row["invariant"] == "true" and base["global_top12_votes"] is not None)
        gap = base["global_top12_votes"] - row["union_votes"] if usable else None
        result.append({"tag":tag,"arm":"standard_plus_audio_filter_union",
                       "budget":f'{row["standard_raw"]}+{row["filtered_raw"]}',
                       "status":"comparable_observations" if usable else "not_comparable",
                       "source_status":row["status"],"selected":row["selected"],
                       "sample_raw":row["combined_raw"],"sample_eligible":row["eligible"],
                       "sample_votes":row["union_votes"],"sample_distinct_artists":row["union_artists"],
                       "sample_lead_diverse_votes":row["lead_diverse_votes"],
                       "sample_lead_diverse_artists":row["lead_diverse_artists"],
                       "sample_lead_tie_votes":row.get("lead_tie_votes"),
                       "sample_lead_tie_artists":row.get("lead_tie_artists"),
                       "sample_lead_tie_max_artist_count":row.get("lead_tie_max_artist_count"),
                       "sample_diverse_votes":row["diverse_votes"],
                       "sample_diverse_artists":row["diverse_artists"],
                       **base,"vote_sum_gap":gap,"cutoff_gap":None,
                       "sample_exceeds_snapshot":gap < 0 if gap is not None else None,
                       "vote_gain_vs_standard":row["vote_gain_vs_standard"],
                       "artist_gain_vs_standard":row["artist_gain_vs_standard"],
                       "candidate_conflicts_quarantined":row["conflicts"]})
    for key,row in (offsets or {}).items():
        base = global_rows[key[0]]
        usable = (row["status"] == "observed" and row["selected"] == TARGET and
                  row["invariant"] == "true" and base["global_top12_votes"] is not None)
        gap = base["global_top12_votes"] - row["votes"] if usable else None
        result.append({"tag":key[0],"arm":"single_deep_offset_page","budget":row["offset"],
                       "status":"comparable_observations" if usable else "not_comparable",
                       "source_status":row["status"],"selected":row["selected"],"sample_raw":row["raw"],
                       "sample_eligible":row["eligible"],"sample_votes":row["votes"],
                       "sample_distinct_lead_artists":row["lead_artists"],
                       "sample_lead_tie_votes":row.get("lead_tie_votes"),
                       "sample_lead_tie_artists":row.get("lead_tie_artists"),
                       "sample_max_lead_artist_count":row["max_lead_artist_count"],
                       **base,"vote_sum_gap":gap,"cutoff_gap":None,
                       "sample_exceeds_snapshot":gap < 0 if gap is not None else None})
    return {"scope":"aggregate_vote_strength_comparison_not_identity_recall",
            "snapshot":global_report["snapshot"],
            "attribution":"MusicBrainz contributors",
            "modifications":"Filtered to the fixed genre corpus, complete artist credits, and official non-video audio releases; aggregated by exact-tag net-vote tier.",
            "source_license":global_report.get("source_license"),
            "source_url":global_report.get("source_url"),
            "report_license":"CC BY-NC-SA 3.0",
            "report_license_url":"https://creativecommons.org/licenses/by-nc-sa/3.0/",
            "limitations":["different observation times","SQL and API evidence may differ",
                           "no shared recording IDs","ties do not define a unique global top 12",
                           "no independent semantic precision assessment"],"scenarios":result}

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("global_report",type=Path)
    p.add_argument("sample_report",type=Path)
    p.add_argument("--output",type=Path,required=True)
    a=p.parse_args()
    report=compare(json.loads(a.global_report.read_text(encoding="utf-8")),
                   read_samples(a.sample_report),read_unions(a.sample_report),read_offsets(a.sample_report))
    with a.output.open("x",encoding="utf-8") as out:
        json.dump(report,out,indent=2,allow_nan=False)
        out.write("\n")

if __name__ == "__main__":
    main()
