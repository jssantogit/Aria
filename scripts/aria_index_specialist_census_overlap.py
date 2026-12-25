#!/usr/bin/env python3
"""Exact read-only replay of the specialist census against signed index shards.
Distinct source membership is not genre, playable availability, or promotion.
"""
import argparse
import gzip
import hashlib
import heapq
import json
import re
import tempfile
import time
from collections import Counter, defaultdict
from pathlib import Path
from uuid import UUID

from aria_index_specialist_index_overlap import shard_rows, require
from aria_index_specialist_dump_crosslinks import file_sha256
from aria_index_specialist_registry import validate_registry
from stage_musicbrainz_index_assets import stage, decode_manifest, read_bounded
import struct

TYPES={"artist","recording","release","release_group","work"}
HASH=re.compile(r"[0-9a-f]{64}")
SAMPLE={"artist":4,"recording":8}


def read_index(bundle,now):
    manifest=read_bounded(bundle/"manifest.bin",4_000_000)
    entries=decode_manifest(manifest,now,allow_aged=True)
    _,_,generation,snapshot,_=struct.unpack_from(">8sHqqH",manifest)
    credits={}
    for i,e in enumerate(entries):
        for rec,artists,_ in shard_rows(read_bounded(bundle/f"shard-{i}.bin",e.size),e,snapshot):
            require(credits.setdefault(rec,artists)==artists,"recording credit mismatch")
    artists={str(a) for c in credits.values() for a in c}
    leads={str(c[0]) for c in credits.values()}
    recordings={str(r) for r in credits}
    return {"generation":generation,"snapshot":snapshot,"manifest_sha256":hashlib.sha256(manifest).hexdigest(),
            "shards":len(entries),"artists":len(artists),"recordings":len(recordings)}, artists,leads,recordings


def canonical(value):
    try:
        return UUID(value).int!=0 and str(UUID(value))==value
    except (ValueError,TypeError,AttributeError):
        return False


def offer(heap,source,entity,gid):
    # Fixed deterministic sample, independent of source's record order.
    score=int.from_bytes(hashlib.sha256((source+"|"+entity+"|"+gid).encode()).digest(),"big")
    item=(-score,gid)
    if len(heap)<SAMPLE[entity]:
        heapq.heappush(heap,item)
    elif item>heap[0]:
        heapq.heapreplace(heap,item)


def scan(path,expected,registry,artists,leads,recordings,pilot):
    sources={s["id"]:s for s in validate_registry(registry)}
    require(expected["registry_sources"]==len(sources),"registry cardinality")
    require(file_sha256(path)==expected["edge_sha256"],"census gzip digest")
    prior_claims={}
    prior_nodes=[]
    for node in pilot["nodes"]:
        gid=node["mbid"]
        require(canonical(gid),"prior MBID")
        for edge in node["edges"]:
            source,ext=edge["source"],edge["source_id"]
            require(source in sources and node["mbid"]==edge["mbid"] and edge["status"]=="corroborated"
                    and (edge["source_backlink"] or edge["wikidata_backlink"]),"prior evidence")
            key=(source,ext)
            require(prior_claims.setdefault(key,gid)==gid,"prior collision")
            prior_nodes.append((source,"artist",gid,ext))
    for row in pilot.get("release_group_hints",[]):
        require(row["source"] in sources and canonical(row["release_group_mbid"]) and
                row["proof"]=="prior_official_label_catalog_title_credit","prior jazz evidence")
        prior_nodes.append((row["source"],"release_group",row["release_group_mbid"],None))
    prior_keys={x[:3] for x in prior_nodes}
    seen_prior=set()
    bad_claims=set()
    counts=defaultdict(Counter)
    heaps=defaultdict(list)
    matched_artists, matched_recordings, matched_leads=set(),set(),set()
    prev=None
    n=0
    with gzip.open(path,"rt",encoding="utf-8") as fh:
        for line in fh:
            row=json.loads(line)
            source,entity,gid=row["source"],row["entity"],row["mbid"]
            ext=row["external_id"]
            require(source in sources and entity in TYPES and entity in sources[source]["scope"] and
                    canonical(gid) and HASH.fullmatch(row["url_sha256"]) and
                    row["evidence"]=="mb_core_equivalence_link" and
                    (row["relationship"]=="other databases" or row["relationship"]==source and source in {"discogs","vgmdb"}),
                    "unrecognized census edge")
            key=(source,entity,gid)
            require(prev is None or key>=prev,"census order")
            n+=1
            counts[source][entity+"_edges"]+=1
            if entity=="artist" and ext is not None and (source,ext) in prior_claims and prior_claims[(source,ext)]!=gid:
                bad_claims.add((source,ext))
            if key==prev:
                continue
            prev=key
            counts[source][entity+"_distinct"]+=1
            if key in prior_keys:
                seen_prior.add(key)
            if entity=="artist":
                status="lead" if gid in leads else "other_credit" if gid in artists else "absent"
                if gid in artists: matched_artists.add(gid)
                if gid in leads: matched_leads.add(gid)
            elif entity=="recording":
                status="present" if gid in recordings else "absent"
                if gid in recordings: matched_recordings.add(gid)
            else:
                continue # signed compact shards expose no release, group or work MBIDs
            counts[source][entity+"_"+status]+=1
            # General databases would dominate; explicit authority-only IDs are not performers.
            if status=="absent" and sources[source]["family"]!="general_taxonomy" and not sources[source].get("role","").endswith("only"):
                offer(heaps[(source,entity)],source,entity,gid)
    require(n==expected["identity_edges"] and len(counts)==expected["sources_with_edges"],"census row total")
    for source,c in counts.items():
        require({k:v for k,v in c.items() if k.endswith(("_edges","_distinct"))}==expected["by_source"][source],
                "per-source census mismatch "+source)
    supplemental=[{"source":s,"entity":e,"mbid":gid,"source_id":ext,"evidence":"prior_independent_pilot",
                   "shard_status":("lead" if gid in leads else "other_credit" if gid in artists else "absent") if e=="artist" else "not_comparable"}
                  for s,e,gid,ext in sorted(set(prior_nodes),key=lambda x:x[:3]) if (s,e,gid) not in seen_prior and (s,ext) not in bad_claims]
    present_sources=set(counts)|{r["source"] for r in supplemental}
    coverage=[]
    for s in sources.values():
        coverage.append({"source":s["id"],"family":s["family"],"mode":s["mode"],"evidence_url":s["evidence_url"],
                         "census":s["id"] in counts,"prior_pilot_only":s["id"] not in counts and s["id"] in present_sources,
                         "remaining_gap":s["id"] not in present_sources})
    selections=[{"source":s,"entity":e,"mbid":gid,"status":"candidate_missing_from_signed_shards",
                 "genre_evidence":"not_evaluated","availability":"not_evaluated"}
                for (s,e),heap in sorted(heaps.items()) for _,gid in sorted(heap,reverse=True)]
    return {"scope":"exact_identity_overlap_only_no_catalog_or_genre_promotion",
            "census_edges":n,"census_sources":len(counts),"combined_source_coverage":len(present_sources),
            "census_distinct_by_entity":expected["distinct_by_entity"],
            "artist_overlap":len(matched_artists),"artist_lead_overlap":len(matched_leads),
            "artist_absent":expected["distinct_by_entity"]["artist"]-len(matched_artists),
            "recording_overlap":len(matched_recordings),
            "recording_absent":expected["distinct_by_entity"]["recording"]-len(matched_recordings),
            "non_comparable_types":["release","release_group","work"],
            "by_source":{k:dict(v) for k,v in sorted(counts.items())},
            "prior_pairs_in_census":len(seen_prior),"prior_source_id_conflicts":len(bad_claims),
            "supplemental_pairs":supplemental,"source_coverage":coverage,"candidate_selection":selections}


def main():
    p=argparse.ArgumentParser(description=__doc__)
    for f in ("bundle","trusted-key","census","census-report","registry","pilot","output"):
        p.add_argument("--"+f,type=Path,required=True)
    a=p.parse_args()
    with tempfile.TemporaryDirectory() as tmp:
        dst=Path(tmp)/"verified"
        now=int(time.time())
        stage(a.bundle,a.trusted_key,dst,now=now,allow_aged=True)
        baseline,artists,leads,recordings=read_index(dst/"musicbrainz-index",now)
        result=scan(a.census,json.loads(a.census_report.read_text()),json.loads(a.registry.read_text()),
                    artists,leads,recordings,json.loads(a.pilot.read_text()))
    result["signed_baseline"]=baseline
    a.output.write_text(json.dumps(result,indent=2)+"\n")
    print("SPECIALIST_FULL_OVERLAP",json.dumps({k:v for k,v in result.items() if k not in {"by_source","supplemental_pairs","source_coverage","candidate_selection"}},sort_keys=True))
    for s,v in result["by_source"].items(): print("SPECIALIST_SOURCE_OVERLAP",s,json.dumps(v,sort_keys=True))
    print("SPECIALIST_SUPPLEMENTAL",json.dumps(Counter(r["source"] for r in result["supplemental_pairs"]),sort_keys=True))
    print("SPECIALIST_GAPS",json.dumps([r["source"] for r in result["source_coverage"] if r["remaining_gap"]]))
    print("SPECIALIST_SELECTION",json.dumps(Counter(r["entity"] for r in result["candidate_selection"]),sort_keys=True))


if __name__=="__main__":
    main()
