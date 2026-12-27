"""Close station selection and country scope using the frozen functional evidence.
No extra network calls except reading the authenticated GitHub CI artifact.
"""
import collections,hashlib,json,os,subprocess,zipfile
from pathlib import Path

ARTIFACT=18002663218
DIGEST="a31d6a901dc11dd950d682f5b1934579ea6acf44ed3e1938e37ca8b06474936a"
ARTISTS={"TWICE":"8da127cc-c432-418f-b356-ef36210d82ac","Haken":"0246a3fd-a254-416d-8cd2-e31da4ac6f59","Caligula's Horse":"3ab39ae8-599e-4d70-8902-894dcfcf4092","Void Sector Zero":"c42de87c-8f8f-4dcc-ae57-0164f40cdda1"}
# Simulation only; provider availability must be resolved at actual use.
def avail(rid):
    x=int(hashlib.sha256(("sim"+rid).encode()).hexdigest()[:4],16)%10
    return "unavailable" if x==0 else "unknown" if x in (1,2) else "available"
def rank(r):return hashlib.sha256(r["id"].encode()).hexdigest()
def performer(r):return r.get("main_artist") or tuple(r["artist_ids"])
def queue(rows,seed,mode,limit=60):
    assert mode in ("artist_catalog","artist_related")
    own={r["id"]:r for r in rows if seed in r["artist_ids"]}
    related={r["id"]:r for r in rows if r["id"] not in own and seed in r.get("similar_to",[]) and r.get("similarity_proven")}
    if mode=="artist_catalog":related={}
    rejected=collections.Counter()
    for pool in (own,related):
        for rid in list(pool):
            a=avail(rid)
            if a!="available":rejected[a]+=1;del pool[rid]
    initial=(len(own),len(related));seen=set();out=[];recent_rel=[];recent_groups=[]
    s=collections.Counter()
    pattern=("own","own","related","own","related")
    for i in range(limit):
        if not own and not related:break
        desired="own" if mode=="artist_catalog" else pattern[i%len(pattern)]
        # Never spend all similar-artist candidates early just to escape a
        # seed artist repetition. Artist-only mode intentionally repeats seed.
        pools={"own":own,"related":related}
        chosen=None;actual=None
        for kind in (desired, "related" if desired=="own" else "own"):
            candidates=list(pools[kind].values())
            if kind=="related":
                candidates=[r for r in candidates if performer(r) not in recent_rel[-3:]]
            if candidates:
                different=[r for r in candidates if not set(r.get("ordinary_groups",[])).intersection(recent_groups[-2:])]
                chosen=min(different or candidates,key=rank);actual=kind;break
        # Only after both preferred and alternate pools cannot serve another
        # item may a related-artist cooldown be relaxed, never recording identity.
        if chosen is None:
            assert not own and related
            chosen=min(related.values(),key=rank);actual="related";s["related_cooldown_relaxed"]+=1
        if actual!=desired:s["quota_fallback"]+=1
        rid=chosen["id"];assert rid not in seen and avail(rid)=="available"
        seen.add(rid);out.append(rid);del pools[actual][rid];s[actual]+=1
        if actual=="related":recent_rel.append(performer(chosen))
        recent_groups.extend(chosen.get("ordinary_groups",[])[:1])
    assert len(out)==len(set(out))==min(limit,sum(initial))
    assert mode!="artist_catalog" or all(seed in next(r for r in rows if r["id"]==rid)["artist_ids"] for rid in out)
    if mode=="artist_related":
        expected_related=sum(pattern[i%len(pattern)]=="related" for i in range(len(out)))
        if initial[1]>=expected_related and initial[0]>=len(out)-expected_related and not s["quota_fallback"]:
            assert s["related"]==expected_related
    return dict(mode=mode,pool_available=initial,served=len(out),own=s["own"],related=s["related"],related_cooldown_relaxed=s["related_cooldown_relaxed"],quota_fallback=s["quota_fallback"],rejected=rejected,recording_repeat=0,ids=out)
def country_admissible(code,verified_territories):
    # Territory validation must use a maintained canonical country taxonomy.
    # XW is worldwide, not a country. Unknown or pseudo-area codes cannot be
    # presented as a country even if the source carries a two-letter code.
    return code in verified_territories and code!="XW"
def main():
    tmp=Path(os.environ["RUNNER_TEMP"]);p=tmp/"functional.zip"
    with p.open("wb") as f:
        subprocess.run(["gh","api",f"repos/jssantogit/Aria/actions/artifacts/{ARTIFACT}/zip"],stdout=f,check=True)
    assert hashlib.sha256(p.read_bytes()).hexdigest()==DIGEST
    with zipfile.ZipFile(p) as z:data=json.loads(z.read("aria-functional-evidence.json"))
    assert data["scope"]=="candidate_metadata_research_no_personal_or_audio"
    rows=list(data["rows"].values());assert len(rows)==3023
    results={}
    for name,seed in ARTISTS.items():
        assert any(seed in r["artist_ids"] for r in rows),name
        pure=queue(rows,seed,"artist_catalog");mix=queue(rows,seed,"artist_related")
        assert pure["related"]==0 and pure["related_cooldown_relaxed"]==0
        if name=="Void Sector Zero":assert mix["related"]==0
        results[name]=[pure,mix]
        print("ARIA_STATION_QUALITY",name,json.dumps([{k:v for k,v in r.items() if k!="ids"} for r in results[name]],sort_keys=True))
    observed=collections.Counter(c for r in rows for c in r.get("artist_countries",[]))
    # These are the exact real sample's country candidates, not the global taxonomy.
    verified={"AU","DK","GB","KR","VN"}
    assert observed["XW"]==8
    accepted={c:n for c,n in observed.items() if country_admissible(c,verified)}
    assert "XW" not in accepted and sum(accepted.values())==100
    assert not country_admissible("XW",verified|{"XW"})
    print("ARIA_STATION_COUNTRY_SCOPE",json.dumps(dict(accepted=accepted,excluded={"XW":observed["XW"]},scope="artist_country_not_recording_origin"),sort_keys=True))
    (tmp/"station-quality.json").write_text(json.dumps(dict(scope="simulation_only",results=results,country=accepted,worldwide_excluded=observed["XW"]),sort_keys=True))
if __name__=="__main__":main()
