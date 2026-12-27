"""Compare evidence-preserving V2 against first research recipe on a wider signed sample."""
import collections,json,os
from pathlib import Path
from aria_authorial_recipes_pilot import admit,eligible,rank,metrics,canonical,digest,Station,ROUTES
TMP=Path(os.environ["RUNNER_TEMP"])
def preserve(rows,routes,seed,n=40,credit_cap=None,seen=()):
    counts=collections.Counter();used=set(seen);out=[]
    pool=[r for r in rows if r["id"] not in used]
    while pool and len(out)<n:
        available=[r for r in pool if r["id"] not in used and (credit_cap is None or counts[canonical(r["credit"])]<credit_cap)]
        if not available:break
        # Evidence tier before diversity; hard editor guard is a recipe policy, never identity.
        def sort(r):
            direct=sum(r["routes"].get(x)=="direct" for x in routes)
            return (-direct,counts[canonical(r["credit"])],-r["score"],digest(seed,r["id"]))
        x=min(available,key=sort);pool.remove(x);used.add(x["id"]);out.append(x);counts[canonical(x["credit"])]+=1
    return out
def main():
    raw=json.loads((TMP/"aria-wide-sample.json").read_text())
    assert raw["sequence"]==3 and raw["genre_root_sha256"]=="e485340e3f16de32f63fa3fa803a57ce92095f9fc379cf99ce2e8c24a635ebc2"
    assert set(raw["routes"])==set(ROUTES)
    generation=raw["generation"];combined={};conflicts=set();reject=collections.Counter()
    for route,x in raw["routes"].items():
        for row in x["rows"]:
            r=admit(row,route)
            if not r:reject[(route,row.get("evidence",""))]+=1;continue
            old=combined.get(r["id"])
            if old and (old["title"]!=r["title"] or old["credit"]!=r["credit"]):conflicts.add(r["id"]);continue
            if old:
                old["routes"].update(r["routes"]);old["score"]=max(old["score"],r["score"])
            else:combined[r["id"]]=r
    for rid in conflicts:combined.pop(rid,None)
    rows=list(combined.values());output={}
    assert len(rows)>233
    print("ARIA_WIDE_INPUT",json.dumps(dict(unique=len(rows),conflicts=len(conflicts),rejected=[(x,y,n) for (x,y),n in sorted(reject.items())])))
    for route in ROUTES:
        pool=eligible(rows,[route]);assert pool
        n=min(20,len(pool));strict=eligible(rows,[route],strict=True)
        old=rank(pool,[route],generation+route,True,40)
        new=preserve(pool,[route],generation+route,40)
        assert new==preserve(list(reversed(pool)),[route],generation+route,40)
        assert new[:20]==preserve(pool,[route],generation+route,20)
        assert metrics(new[:20],[route])["all_direct"]==min(n,len(strict))
        seen={r["id"] for r in new[:20]}
        discovery=preserve(pool,[route],generation+route+"discover",20,credit_cap=2,seen=seen)
        assert not (seen & {r["id"] for r in discovery})
        assert max(collections.Counter(canonical(r["credit"]) for r in discovery).values(),default=0)<=2
        data=dict(route_total=raw["routes"][route]["total"],candidate_sample=len(pool),strict_direct=len(strict),
          old=metrics(old[:20],[route]),new=metrics(new[:20],[route]),discovery=metrics(discovery,[route]),tail=len(new[20:]))
        print("ARIA_WIDE_PLAYLIST",route,json.dumps(data,sort_keys=True))
        sessions={}
        for seed in (None,pool[0]["id"]):
            s=Station(rows,generation,route,seed)
            def mock(r):
                value=int(digest("availability-control",r["id"])[:4],16)%10
                return "unavailable" if value==0 else "unknown" if value in (1,2) else "available"
            for _ in range(60):
                state,item=s.next(s.ticket(),mock)
                if state=="exhausted":break
                assert state=="available" and route in item["routes"]
            data_s=s.report()
            label="track" if seed else "genre";sessions[label]=data_s
            print("ARIA_WIDE_STATION",route,label,json.dumps(data_s,sort_keys=True))
        output[route]=dict(metrics=data,stations=sessions,panorama=new,discovery=discovery)
    (TMP/"aria-wide-replay.json").write_text(json.dumps(dict(scope="bounded_verified_metadata_no_playback",generation=generation,results=output)))
if __name__=="__main__":main()
