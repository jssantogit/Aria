#!/usr/bin/env python3
"""Phase 4 stratified sample; only bounded public recording identities leave scratch."""
import argparse, hashlib, heapq, json, sqlite3, tempfile
from collections import Counter, defaultdict
from pathlib import Path
from uuid import UUID
from aria_index_catalog_expansion_pilot import ROUTES, ARTIST_CAP, collect_tags, select_artists
from aria_index_catalog_corroboration import BITS, SCHEMA, JOIN, PHASE2_BASELINE, masks, recording_buckets, joined_evidence, load_relations
from catalog_recording_tag_global_eligibility import tables, fields, ident, boolean

PRIORITY = {"v-pop", "djent", "thrash metal"}
LIMITS = {r: 12 if r in PRIORITY else 4 for r in ROUTES}
SEED = "aria-depth-p4-20261216-v1"
PHASE3_BC = dict(zip(ROUTES, (
    (4128,2312),(3002,14235),(1252,1685),(13,2566),(4327,50612),
    (22253,46464),(7845,9180),(7632,41953),(17185,44657),
    (7470,21282),(9315,25420),
)))

def strata(candidate, bit, group_positive, group_negative):
    direct, credit, conflict = candidate
    if (conflict | group_negative) & bit:
        return None
    if direct & bit:
        return "A"
    if credit & bit:
        return "B" if group_positive & bit else "C"
    return None

def offer(heap, limit, route, tier, mbid, recording):
    rank = int.from_bytes(hashlib.sha256(f"{SEED}|{route}|{tier}|{mbid}".encode()).digest(), "big")
    item = (-rank, -recording, mbid)
    if len(heap) < limit:
        heapq.heappush(heap, item)
    elif item > heap[0]:
        heapq.heapreplace(heap, item)

def select_samples(candidates, gids, evidence):
    heaps = defaultdict(list)
    population = Counter()
    for recording, positive, negative in joined_evidence(evidence):
        candidate = candidates[recording]
        for route, bit in BITS.items():
            tier = strata(candidate, bit, positive, negative)
            if tier:
                key = (route, tier)
                population[key] += 1
                offer(heaps[key], LIMITS[route], route, tier, gids[recording], recording)
    sample = []
    for route in ROUTES:
        for tier in ("A", "B", "C"):
            key = (route,tier)
            for _, _, gid in sorted(heaps[key], reverse=True):
                sample.append({"route":route,"tier":tier,"mbid":gid})
            if len(heaps[key]) != min(LIMITS[route], population[key]):
                raise ValueError("sample size mismatch")
    return sample, population

def audit(core, derived, root, snapshot, database):
    votes = collect_tags(derived, root)
    artist_mask = defaultdict(int)
    for route in ROUTES:
        for artist in select_artists(votes["artist_tag"][route], ARTIST_CAP):
            artist_mask[artist] |= BITS[route]
    credit_mask = defaultdict(int)
    seen, official, allowed_types = set(), set(), set()
    for name, stream in tables(core, {"artist","artist_credit_name","release_status","release_group_primary_type"}):
        for p in fields(stream,name):
            if name == "artist":
                a = ident(p[0])
                if a in artist_mask: seen.add(a)
            elif name == "artist_credit_name":
                bits = artist_mask.get(ident(p[2]),0)
                if bits: credit_mask[ident(p[0])] |= bits
            elif name == "release_status" and p[1] == b"Official":
                official.add(ident(p[0]))
            elif name == "release_group_primary_type" and p[1] in (b"Album",b"EP",b"Single"):
                allowed_types.add(ident(p[0]))
    if seen != set(artist_mask) or len(official)!=1 or len(allowed_types)!=3:
        raise ValueError("snapshot control failed")
    rp,rn = masks(votes["recording_tag"])
    gp,gn = masks(votes["release_group_tag"])
    candidates, gids = {}, {}
    totals = defaultdict(Counter)
    for name, stream in tables(core, {"recording"}):
        for p in fields(stream,name):
            if boolean(p[8]) != 0: continue
            rid = ident(p[0])
            buckets = recording_buckets(rp.get(rid,0), rn.get(rid,0), credit_mask.get(ident(p[3]),0))
            if not any(buckets): continue
            gid = p[1].decode("ascii")
            if str(UUID(gid)) != gid or UUID(gid).int==0: raise ValueError("invalid MBID")
            candidates[rid], gids[rid] = buckets, gid
            for route, bit in BITS.items():
                if buckets[0] & bit: totals[route]["direct"] += 1
                if buckets[1] & bit: totals[route]["credit"] += 1
    for route in ROUTES:
        if (totals[route]["direct"],totals[route]["credit"]) != PHASE2_BASELINE[route]:
            raise ValueError("phase 2 baseline mismatch: "+route)
    print(f"PHASE4_CANDIDATES {len(candidates)}",flush=True)
    with sqlite3.connect(database) as db:
        db.execute("PRAGMA journal_mode=OFF")
        db.execute("PRAGMA synchronous=OFF")
        db.execute("PRAGMA temp_store=FILE")
        db.executescript(SCHEMA)
        load_relations(db,core,candidates,official,allowed_types,gp,gn)
        sample, population = select_samples(candidates,gids,db.execute(JOIN))
    for route in ROUTES:
        if (population[(route,"B")],population[(route,"C")]) != PHASE3_BC[route]:
            raise ValueError("phase 3 population mismatch: "+route)
    # Independent review ID and ordering must not disclose the evidence tier.
    for row in sample:
        row["sample_id"] = hashlib.sha256(f'{SEED}|review|{row["route"]}|{row["mbid"]}'.encode()).hexdigest()[:16]
    if len({s["sample_id"] for s in sample})!=len(sample): raise ValueError("sample ID collision")
    sample.sort(key=lambda row:row["sample_id"])
    print("| Route | Tier A population | Tier B population | Tier C population | Sample size |")
    print("|---|---:|---:|---:|---:|")
    for route in ROUTES:
        sizes=[population[(route,t)] for t in ("A","B","C")]
        print(f"| {route} | {sizes[0]} | {sizes[1]} | {sizes[2]} | {sum(min(LIMITS[route],n) for n in sizes)} |")
    return {"snapshot":snapshot,"seed":SEED,"sample":sample,
            "populations":[{"route":r,"tier":t,"count":population[(r,t)]} for r in ROUTES for t in ("A","B","C")]}

def main():
    p=argparse.ArgumentParser()
    for key in ("core","derived","output"):
        p.add_argument("--"+key,type=Path,required=True)
    p.add_argument("--root",type=Path,default=Path("."))
    p.add_argument("--snapshot",required=True)
    a=p.parse_args()
    if a.snapshot != "20261216-002810": raise ValueError("unfrozen corpus")
    with tempfile.TemporaryDirectory(dir=".") as scratch:
        result=audit(a.core,a.derived,a.root,a.snapshot,Path(scratch)/"study.sqlite")
    a.output.write_text(json.dumps(result,indent=2)+"\n",encoding="utf-8")

if __name__=="__main__":
    main()
