"""Plan per-shelf artwork without treating title, year or color as new art."""
from collections import Counter
from aria_authorial_composition import archive
from aria_source_index import require
from aria_index_paged_catalog import sha,enc
import json
from pathlib import Path

BINDINGS=(53190813866,"d8deb0340259196d0f1631785debdafbaa3b9bda",18422346124,"49b9c62314fe9b2e603a39f293f39e44e7e05a93c2bf3c8f63e49a9c1cbe758d")
REPLAY=(53193412602,"0feda820c2de71ed98d24aa75f1200411e80e371",18423825113,"4ac556ff77325b706ebbd1e581fe32033176a73be6d7467f9241512b8a5315dd")

# Series keep their art direction regardless of adjacency, identity or seed.
# Candidate IDs describe layouts, never another collection's final artwork.
SERIES={
    "genre_decade":"genre-decade", "artist_decade":"artist-decade",
    "global_decade":"global-decade", "decade":"decade",
    "artist_essentials":"artist-essentials",
    "setlist":"set-list","set_list":"set-list","artist_setlist":"set-list","artist_set_list":"set-list",
    "genre_year_hits":"year-hits","artist_year_hits":"year-hits","global_year_hits":"year-hits",
    "year_hits":"year-hits","annual_hits":"year-hits",
    "genre_decade_hits":"genre-decade","decade_hits":"decade",
    "station":"station-gradient",
    "genre_station":"station-gradient","artist_station":"station-artist",
}

def series(row):
    return SERIES.get(row["role"])

# The collection id, date, title, musical revision and shelf position never
# determine the series palette. An unqualified context has no inferred color.
def color_key(row):
    template=series(row)
    if not template:return None
    if template in ("artist-essentials","artist-decade","set-list","station-artist") or row["role"].startswith("artist_"):
        kind,value="artist",row.get("artist_id")
    elif row["role"].startswith("global_"):
        kind,value="global","all"
    elif row.get("genre_segment"):
        kind,value="genre",row["genre_segment"]
    else:
        kind,value="context",row.get("context_id")
    if not value:return None
    return sha(enc(["series-color-v1",template,kind,value]))

def select_shelf(rows, candidates, distance=2):
    """Minimize gaps over the visible shelf, keeping exact masters fixed.

    State is the last 'distance' compositions. A greedy pick can strand a
    later card beside a pinned master even when a valid arrangement exists.
    """
    require(1<=distance<=2,"supported window: one or two neighbors")
    paths={(): (0,0)}
    layers=[]
    for r in rows:
        cid=r["identity"]["id"]
        fixed=r["asset"]["concept"] if r["asset"] else None
        options=sorted(set(candidates.get(cid,())),key=lambda x:(sha(enc([r["seed"],x])),x),reverse=True)
        template=series(r)
        if template:
            # No compatible layout means pending art direction.
            pick=template if template in options else None
            choices=[fixed or pick]
        else:
            choices=[fixed] if fixed else options+[None]
        parents={};next_paths={}
        for prev,cost in paths.items():
            for rank,choice in enumerate(choices):
                if choice and not fixed and not template and any(
                    old==choice and not series(rows[len(layers)-len(prev)+i])
                    for i,old in enumerate(prev)):continue
                # Do not allow a variant to occupy a future master's slot.
                if fixed and not template and any(old==fixed and not rows[len(layers)-len(prev)+i]["asset"] and not series(rows[len(layers)-len(prev)+i])
                                 for i,old in enumerate(prev)):continue
                state=(prev+(choice,))[-distance:]
                score=(cost[0]+int(choice is None),cost[1]+rank)
                if state not in next_paths or score<next_paths[state]:
                    next_paths[state]=score
                    parents[state]=prev
        layers.append(parents);paths=next_paths
    state=min(paths,key=paths.get);chosen=[]
    for r,parents in zip(reversed(rows),reversed(layers)):
        cid=r["identity"]["id"];pick=state[-1]
        status="master" if r["asset"] else ("selected" if pick else
                 ("needs_alternate" if candidates.get(cid) else "unmapped"))
        chosen.append(dict(id=cid,composition=pick,state=status,template=series(r),color_key=color_key(r)))
        state=parents[state]
    chosen.reverse()
    for i,c in enumerate(chosen):
        if c["state"]=="master":
            c["conflict"]=not c["template"] and any(not chosen[j]["template"] and c["composition"]==chosen[j]["composition"]
                for j in range(max(0,i-distance),min(len(rows),i+distance+1)) if i!=j)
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
        candidates.setdefault(cid,[]).append(series(r) or e["control"])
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
            if concept=="genre-decade":
                require(all(p["composition"]==concept and not p.get("conflict") for p in plan),"series changed")
                continue
            require(sorted(p["state"] for p in plan)==["master","needs_alternate"],"repeat not detected")
            cid=variant["identity"]["id"]
            test={cid:[concept,"fixture-different-layout"]}
            require(select_shelf(shelf,test)[shelf.index(variant)]["composition"]=="fixture-different-layout","alternate")
        pairs.append([master["scope"],variant["scope"]])
    for role,template in SERIES.items():
        fixture=[dict(identity=dict(id=str(i)),asset=None,role=role,seed=str(i),period=1950+10*i,artist_id="artist-A",genre_segment="genre-A",title=str(i)) for i in range(6)]
        offers={str(i):["unrelated",template] for i in range(6)}
        for order in (fixture,fixture[::-1]):
            require(all(p["composition"]==template for p in select_shelf(order,offers)),role)
        require(len({color_key(r) for r in fixture})==1 and color_key(fixture[0]),"date changed color")
        if not role.startswith("global_"):
            require(color_key(fixture[0])!=color_key(dict(fixture[0],artist_id="artist-B",genre_segment="genre-B")),"context ignored")
    for role in ("genre_year","genre_essentials","subgenre_essentials","genre_panorama","genre_discovery"):
        require(series({"role":role}) is None,"unrelated series locked")
    decades=[r for r in rows if r["role"]=="genre_decade"]
    colors={}
    for r in decades:
        k=color_key(r)
        require(k and colors.setdefault(r["genre_segment"],k)==k,"palette drift within genre")
    require(len(decades)==2229,"decade coverage")
    print("SERIES_COLORS",len(decades),len(colors),flush=True)
    receipt=dict(decades=len(decades),genre_colors=len(colors),scope="simulated_genre_role_period_order",counts=dict(Counter(p["state"] for p in result)),
                 verified_neighbors=pairs,plan_sha256=sha(enc(result)))
    Path("diversity-report.json").write_bytes(enc(receipt))
    print("ARIA_DIVERSITY",json.dumps(receipt))

if __name__=="__main__":verify()
