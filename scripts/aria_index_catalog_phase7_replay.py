#!/usr/bin/env python3
"""Replay digest-pinned phase7 artifacts without querying the network."""
import argparse
import json
from collections import Counter, defaultdict
from pathlib import Path
from aria_index_catalog_reconciliation import reconcile, improved_row, markdown
from aria_index_catalog_matching import STRONG


def indexed(rows):
    result={r["sample_id"]:r for r in rows}
    if len(result)!=len(rows):
        raise ValueError("duplicate sample id")
    return result


def audit(sample, prior, evidence, live, original, semantic):
    require=lambda condition: None if condition else (_ for _ in ()).throw(ValueError("phase7 evidence mismatch"))
    require(sample["snapshot"] == prior["snapshot"] == live["snapshot"] == semantic["snapshot"] == "20261216-002810")
    require(len(prior["sample"])==203 and len(sample["sample"])==48 and semantic["complete"] is True)
    frozen=indexed(sample["sample"]); raw=indexed(live["samples"]); review=indexed(semantic["samples"])
    require(set(frozen)==set(raw)==set(review))
    require(not {r["mbid"] for r in frozen.values()} & {r["mbid"] for r in prior["sample"]})
    require(set(evidence["resolved"]) == {r["mbid"] for r in frozen.values()})
    replay = reconcile(live)
    require(replay==original)
    counts=defaultdict(Counter)
    for sid, f in frozen.items():
        row,sem=raw[sid],review[sid]
        require(row["mbid"]==f["mbid"] and f["tier"]==row["tier"]==sem["tier"]=="A" and
                f["route"]==row["route"]==sem["route"])
        require(row["search_complete"] is True)
        exact=improved_row(row)
        br_row={**row,"candidates":[r for r in row["candidates"] if r.get("storefront")=="br"],
                         "linked_rows":[r for r in row["linked_rows"] if r.get("storefront")=="br"]}
        br=improved_row(br_row)
        c=counts[f["route"]]
        c["sample"]+=1
        c[exact["identity_status"]]+=1
        c["semantic_"+sem["verdict"]]+=1
        if exact.get("strong"): c["strong"]+=1
        if br.get("strong"): c["strong_br"]+=1
        if exact.get("strong") and sem["verdict"]=="YES": c["joint"]+=1
        if br.get("strong") and sem["verdict"]=="YES": c["joint_br"]+=1
        if br.get("strong") and sem["verdict"]=="YES" and any(s in sem.get("independent_source","").split(",") for s in ("mb_release_group","mb_work","wikidata")):
            c["joint_br_nonrecording_corroboration"]+=1
        if exact.get("strong") and not br.get("strong"): c["foreign_only"]+=1
    for info in sample["summary"]:
        require(info["sample"]==info["distinct_lead_artists"]==info["distinct_release_groups"]==counts[info["route"]]["sample"]==12)
    require(set(counts)=={"djent","thrash metal","progressive metal","folk"})
    return {"snapshot":sample["snapshot"],"replay_identical":True,"sample":48,
            "summary":sample["summary"],"per_route":{k:dict(v) for k,v in sorted(counts.items())},
            "total":dict(sum(counts.values(),Counter())),"table":markdown(replay)}


def main():
    arg=argparse.ArgumentParser()
    for name in ("sample","prior","evidence","live","original","semantic","output"):
        arg.add_argument("--"+name,type=Path,required=True)
    a=arg.parse_args()
    load=lambda p:json.loads(p.read_text())
    report=audit(*(load(getattr(a,key)) for key in ("sample","prior","evidence","live","original","semantic")))
    a.output.write_text(json.dumps(report,indent=2)+"\n")
    print(report["table"])
    print("PHASE7_REPLAY",json.dumps({k:v for k,v in report.items() if k!="table"},sort_keys=True))


if __name__=="__main__":
    main()
