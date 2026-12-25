#!/usr/bin/env python3
"""Strict per-storefront metadata proof for specialist recording candidates."""
import argparse,json
from collections import Counter
from pathlib import Path
from aria_index_catalog_matching import fold, normalized_isrc
from aria_index_specialist_index_overlap import require

def strong(row,hit):
    code=normalized_isrc(hit.get("isrc"))
    expected={normalized_isrc(x) for x in row.get("isrcs",[]) if normalized_isrc(x)}
    linked=str(hit.get("id")) in set(row.get("linked_song_ids",[]))
    # Never resolve mismatched known ISRC via a coincidental linked ID.
    if expected and code and code not in expected: return False
    if not (code in expected or linked): return False
    if not fold(row.get("title")) or fold(row.get("title"))!=fold(hit.get("title")):return False
    if not fold(row.get("credit")) or fold(row.get("credit"))!=fold(hit.get("artist")):return False
    a,b=row.get("duration_ms"),hit.get("duration_ms")
    return isinstance(a,int) and isinstance(b,int) and min(a,b)>0 and abs(a-b)<=3000

def compare(prepared,live):
    samples={r["sample_id"]:r for r in prepared["ams_sample"]["sample"]}
    observed={r["sample_id"]:r for r in live["samples"]}
    require(len(observed)==len(live["samples"]) and set(observed)<=set(samples),"sample mismatch")
    recs={r["mbid"]:r for r in prepared["recordings"]}
    out=[]
    for sid,seed in samples.items():
        row=observed.get(sid)
        rec=recs[seed["mbid"]]
        require(rec["joint_genres"] and not rec["indexed"],"invalid candidate")
        base={"sample_id":sid,"mbid":seed["mbid"],"sources":rec["sources"],"joint_genres":rec["joint_genres"]}
        if not row:out.append({**base,"status":"not_observed","storefronts":[]});continue
        require(row["mbid"]==seed["mbid"] and row["route"]==seed["route"],"candidate identity mismatch")
        hits={}
        for hit in row.get("candidates",[])+row.get("linked_rows",[]):
            if strong(row,hit) and hit.get("storefront"):
                hits.setdefault(hit["storefront"],set()).add(str(hit["id"]))
        status="br_verified" if "br" in hits else "foreign_verified_br_unconfirmed" if hits else "search_incomplete" if not row["search_complete"] else "no_strict_proof"
        out.append({**base,"status":status,"storefronts":sorted(hits),"apple_ids_by_store":{k:sorted(v) for k,v in hits.items()}})
    return {"scope":"strict_metadata_only_no_playback_or_production","sample":len(samples),"observed":len(observed),
            "outcomes":dict(Counter(r["status"] for r in out)),"distinct_br_verified":sum(r["status"]=="br_verified" for r in out),
            "rows":out}

def main():
    p=argparse.ArgumentParser()
    for f in ("prepared","live","output"):p.add_argument("--"+f,type=Path,required=True)
    a=p.parse_args()
    r=compare(json.loads(a.prepared.read_text()),json.loads(a.live.read_text()))
    a.output.write_text(json.dumps(r,indent=2)+"\n")
    print("SPECIALIST_STRICT_AMS",json.dumps({k:v for k,v in r.items() if k!="rows"},sort_keys=True))

if __name__=="__main__": main()
