"""Plan per-shelf artwork without treating title, year or color as new art."""
from collections import Counter
from aria_authorial_composition import archive
from aria_source_index import require
from aria_index_paged_catalog import sha,enc
import json
from pathlib import Path

BINDINGS=(53190813866,"d8deb0340259196d0f1631785debdafbaa3b9bda",18422346124,"49b9c62314fe9b2e603a39f293f39e44e7e05a93c2bf3c8f63e49a9c1cbe758d")
REPLAY=(53193412602,"0feda820c2de71ed98d24aa75f1200411e80e371",18423825113,"4ac556ff77325b706ebbd1e581fe32033176a73be6d7467f9241512b8a5315dd")

def select_shelf(rows, candidates, distance=2):
    """Keep existing masters. Prefer distinct art in the current visible order.
    Candidates are keyed by collection id. The composition id represents the
    underlying drawing/scene and layout before lettering and palette changes.
    """
    require(distance>=1,"negative distance")
    pinned={i:r["asset"]["concept"] for i,r in enumerate(rows) if r["asset"]}
    chosen=[]
    for i,r in enumerate(rows):
        cid=r["identity"]["id"]
        blocked={pinned[j] for j in range(i+1,i+distance+1) if j in pinned}
        blocked.update(c["composition"] for c in chosen[max(0,i-distance):] if c["composition"])
        if i in pinned:
            chosen.append(dict(id=cid,composition=pinned[i],state="master",conflict=pinned[i] in blocked))
            continue
        options=set(candidates.get(cid,()))
        available=options-blocked
        pick=max(sorted(available),key=lambda x:sha(enc([r["seed"],x])),default=None)
        state="selected" if pick else ("needs_alternate" if options else "unmapped")
        chosen.append(dict(id=cid,composition=pick,state=state))
    return chosen

def verify():
    with archive(BINDINGS,10*1024**2) as z:
        raw=z.read("artwork-bindings.json")
        require(sha(raw)==json.loads(z.read("binding-receipt.json"))["sha256"],"manifest")
        bindings=json.loads(raw)["bindings"]
    with archive(REPLAY,64*1024**2) as z:
        entries=json.loads(z.read("manifest.json"))["entries"]
    candidates={}
    for e in entries:
        r=e["recipe"]
        if r is None:continue
        cid=r["identity"]["id"]
        require(bindings[cid]==r and not r["asset"],"different recipe")
        candidates.setdefault(cid,[]).append(e["control"])
    require(len(candidates)==9,"bound pilot size")
    rows=sorted(bindings.values(),key=lambda r:(r["genre_segment"],r["role"],r["period"] or 0))
    result=select_shelf(rows,candidates)
    require(result==select_shelf(rows,candidates),"unstable selection")
    require(len(result)==20454 and sum(x["state"]=="master" for x in result)==6,"missing rows")
    pairs=[]
    for concept in ("genre-year","genre-decade"):
        master=next(r for r in rows if r["asset"] and r["asset"]["concept"]==concept)
        variant=next(r for r in rows if concept in candidates.get(r["identity"]["id"],[]))
        for shelf in ([master,variant],[variant,master]):
            plan=select_shelf(shelf,candidates)
            require(sorted(p["state"] for p in plan)==["master","needs_alternate"],"repeat not detected")
            cid=variant["identity"]["id"]
            test={cid:[concept,"fixture-different-layout"]}
            require(select_shelf(shelf,test)[shelf.index(variant)]["composition"]=="fixture-different-layout","alternate")
        pairs.append([master["scope"],variant["scope"]])
    receipt=dict(scope="simulated_genre_role_period_order",counts=dict(Counter(p["state"] for p in result)),
                 verified_neighbors=pairs,plan_sha256=sha(enc(result)))
    Path("diversity-report.json").write_bytes(enc(receipt))
    print("ARIA_DIVERSITY",json.dumps(receipt))

if __name__=="__main__":verify()
