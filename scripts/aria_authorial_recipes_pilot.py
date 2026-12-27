"""Research-only rules and replay: six genre preview samples, not full catalog.
No external playlists, audio, personal account, or publication.
"""
import argparse, collections, hashlib, json, os, subprocess, unicodedata, zipfile
from pathlib import Path
from uuid import UUID
ARTIFACT=17976538203
SHA="48df2fc91cc76015f8000889923bf5db1f08801c36172074ddb4ed03a8de9258"
ROUTES=("k-pop","progressive metal","rock","technical death metal","v-pop","t-pop")
DIRECT={"direct_recording_membership","musicbrainz_signed_community_tag"}
PAGE=20
def canonical(s):
    return " ".join(unicodedata.normalize("NFKC",s or "").casefold().split())
def digest(*v):
    return hashlib.sha256("\x1f".join(map(str,v)).encode()).hexdigest()
def classify(row):
    e=row.get("evidence","")
    if e in DIRECT:return "direct"
    if e.startswith("inferred_from_"):return "inferred"
    return None
def admit(row,route):
    # The archived input is the verified tracks section, not related-artist context.
    ident=row.get("identity",{})
    if ident.get("namespace")!="musicbrainz_recording":return None
    try:rid=str(UUID(ident["id"]))
    except (ValueError,KeyError,TypeError):return None
    tier=classify(row)
    if not tier or not row.get("title") or not row.get("credit"):return None
    return dict(id=rid,title=row["title"],credit=row["credit"],routes={route:tier},origins=["index"],year=None,score=row.get("direct_votes") or 0)
def load():
    tmp=Path(os.environ["RUNNER_TEMP"])
    zpath=tmp/"editorial-proof.zip"
    with zpath.open("wb") as f:
        subprocess.run(["gh","api","repos/jssantogit/Aria/actions/artifacts/"+str(ARTIFACT)+"/zip"],stdout=f,check=True)
    assert hashlib.sha256(zpath.read_bytes()).hexdigest()==SHA
    with zipfile.ZipFile(zpath) as z:
        assert z.namelist()==["aria-editorial-study.json"]
        source=json.loads(z.read("aria-editorial-study.json"))
    assert source["sequence"]==3 and source["scope"]=="editorial_preview_study_not_production"
    assert set(source["sections"])==set(ROUTES)
    combined={};rejected=collections.Counter();conflicts=set();obs=collections.Counter()
    for route in ROUTES:
        part=source["sections"][route]
        rows=part["sections"]["tracks"]["first20"]+part["proposed_preview"]["tracks"]
        assert len(rows)<=40
        for raw in rows:
            obs[route]+=1
            r=admit(raw,route)
            if r is None:
                rejected[(route,raw.get("evidence","missing"))]+=1
                continue
            old=combined.get(r["id"])
            if old and (old["title"]!=r["title"] or old["credit"]!=r["credit"]):
                conflicts.add(r["id"])
                continue
            if old:
                if old["routes"].get(route)!="direct":old["routes"].update(r["routes"])
                old["score"]=max(old["score"],r["score"])
            else:combined[r["id"]]=r
    for rid in conflicts:combined.pop(rid,None)
    print("ARIA_RECIPE_INPUT",json.dumps(dict(artifact=ARTIFACT,sha=SHA,generation=source["generation"],
      observed=obs,unique=len(combined),conflicting=len(conflicts),
      rejected=[(a,b,n) for (a,b),n in sorted(rejected.items())]),sort_keys=True))
    return source["generation"],list(combined.values())
def eligible(rows,routes,year=None,strict=False,exclude=()):
    excluded=set(exclude)
    return [r for r in rows if r["id"] not in excluded and all(x in r["routes"] and (not strict or r["routes"][x]=="direct") for x in routes)
            and (year is None or (type(r.get("year")) is int and year[0]<=r["year"]<=year[1]))]
def rank(rows,routes,seed,diverse,n=PAGE):
    counts=collections.Counter();seen=set();out=[];pool=list(rows)
    while pool and len(out)<n:
        def sort(r):
            direct=sum(r["routes"].get(x)=="direct" for x in routes)
            # Credit is a display-diversity signal, never a cross-provider ID.
            repeat=counts[canonical(r["credit"])]
            return ((repeat>=2,repeat) if diverse else (False,0),-direct,-r["score"],digest(seed,r["id"]))
        r=min(pool,key=sort);pool.remove(r)
        if r["id"] in seen:continue
        out.append(r);seen.add(r["id"]);counts[canonical(r["credit"])]+=1
    return out
def paging(ordered,offset):
    assert offset>=0 and offset%PAGE==0
    return ordered[offset:offset+PAGE],offset+PAGE if offset+PAGE<len(ordered) else None
def metrics(rows,routes):
    n=len(rows);credit=collections.Counter(canonical(r["credit"]) for r in rows)
    assert n==len({r["id"] for r in rows})
    return dict(n=n,credits=len(credit),hhi=round(sum((v/n)**2 for v in credit.values()),4) if n else None,
      max_share=round(max(credit.values())/n,4) if n else None,
      all_direct=sum(all(r["routes"].get(x)=="direct" for x in routes) for r in rows),
      inferred=sum(any(r["routes"].get(x)=="inferred" for x in routes) for r in rows))
def browse(rows,generation):
    output={}
    for route in ROUTES:
        pool=eligible(rows,[route])
        baseline=rank(pool,[route],generation+route,False,40)
        ranking=rank(pool,[route],generation+route,True,40)
        assert ranking==rank(list(reversed(pool)),[route],generation+route,True,40)
        first,next_page=paging(ranking,0);tail=[]
        if next_page is not None:tail,end=paging(ranking,next_page);assert end is None
        assert first+tail==ranking
        used={r["id"] for r in first}
        discovery=rank(eligible(rows,[route],exclude=used),[route],generation+route+"-discover",True,PAGE)
        assert not (used & {r["id"] for r in discovery})
        # Year metadata absent in this sample, abstain rather than invent decade.
        decade=eligible(rows,[route],year=(2010,2019))
        assert not decade
        data=dict(pool=len(pool),baseline=metrics(baseline[:20],[route]),panorama=metrics(first,[route]),
               discovery=metrics(discovery,[route]),strict_direct=len(eligible(rows,[route],strict=True)),
               tail=len(tail),year_theme=len(decade))
        print("ARIA_PLAYLIST_ROUTE",route,json.dumps(data,sort_keys=True))
        output[route]=dict(metrics=data,panorama=ranking,discovery=discovery)
    for a,b in (("progressive metal","technical death metal"),("k-pop","t-pop"),("rock","progressive metal")):
        members=rank(eligible(rows,[a,b]),[a,b],generation+a+b,True,PAGE)
        assert all(a in r["routes"] and b in r["routes"] for r in members)
        print("ARIA_PLAYLIST_INTERSECTION",a,b,json.dumps(metrics(members,[a,b]),sort_keys=True))
        output[a+"+"+b]=members
    return output

class Station:
    """Metadata queue prototype; availability callable is injected, never a playback action."""
    def __init__(self,rows,generation,route,seed=None):
        if route not in ROUTES:raise ValueError("unknown route")
        self.rows={r["id"]:r for r in eligible(rows,[route])}
        if seed is not None and seed not in self.rows:raise ValueError("seed not admitted in route")
        self.route=route;self.generation=generation;self.seed=seed
        self.epoch=0;self.enabled={"index","other"};self.attempted={seed} if seed else set()
        self.delivered=[];self.deferred=set();self.unavailable=set();self.cooldown_relaxed=0
        self.buffer=[];self.max_buffer=0
    def ticket(self):return self.generation,self.epoch
    def change_policy(self,sources):
        self.enabled=set(sources);self.epoch+=1;self.buffer=[]
    def fill(self):
        pool=[r for r in self.rows.values() if r["id"] not in self.attempted and set(r["origins"])&self.enabled]
        self.buffer=rank(pool,[self.route],self.generation+str(self.seed),True,PAGE)
        self.max_buffer=max(self.max_buffer,len(self.buffer));assert len(self.buffer)<=PAGE
    def next(self,ticket,resolve):
        if ticket!=self.ticket():return "stale",None
        # Bounded by candidate population. Unknown and unavailable are never retried
        # within this frozen session; a later explicit session may re-evaluate them.
        for _ in range(len(self.rows)+1):
            self.fill()
            if not self.buffer:return "exhausted",None
            recent={canonical(r["credit"]) for r in self.delivered[-3:]}
            alternatives=[r for r in self.buffer if canonical(r["credit"]) not in recent]
            if not alternatives:
                # Consult the full eligible frozen pool before relaxing cooldown.
                extra=[r for r in self.rows.values() if r["id"] not in self.attempted and set(r["origins"])&self.enabled and canonical(r["credit"]) not in recent]
                alternatives=rank(extra,[self.route],self.generation+str(self.seed),True,PAGE)
            r=(alternatives or self.buffer)[0]
            self.attempted.add(r["id"])
            state=resolve(r)
            if ticket!=self.ticket():return "stale",None
            if state=="unknown":self.deferred.add(r["id"]);continue
            if state=="unavailable":self.unavailable.add(r["id"]);continue
            if state!="available":raise ValueError("invalid availability state")
            if not alternatives:self.cooldown_relaxed+=1
            assert set(r["origins"])&self.enabled
            self.delivered.append(r)
            return "available",r
        raise AssertionError("queue loop")
    def report(self):
        ids=[r["id"] for r in self.delivered]
        assert len(ids)==len(set(ids)) and self.seed not in ids
        return dict(served=len(ids),deferred=len(self.deferred),unavailable=len(self.unavailable),cooldown_relaxed=self.cooldown_relaxed,
                    max_buffer=self.max_buffer,credits=len({canonical(r["credit"]) for r in self.delivered}))
def station_replay(rows,generation):
    out={}
    for route in ROUTES:
        pool=eligible(rows,[route])
        for seed in (None,pool[0]["id"] if pool else None):
            if seed is None and route in out:continue
            s=Station(rows,generation,route,seed)
            def synthetic_resolve(r):
                # Deliberately synthetic only. Catalogued recording is NOT proven playable.
                value=int(digest("availability-control",r["id"])[:4],16)%10
                return "unavailable" if value==0 else "unknown" if value in (1,2) else "available"
            for _ in range(len(pool)+1):
                status,item=s.next(s.ticket(),synthetic_resolve)
                if status=="exhausted":break
                assert status=="available" and route in item["routes"]
            assert s.next(s.ticket(),synthetic_resolve)==("exhausted",None)
            assert len(s.delivered)+len(s.deferred)+len(s.unavailable)==len(pool)-int(seed is not None)
            data=s.report();label="track" if seed else "genre"
            print("ARIA_STATION_REPLAY",route,label,json.dumps(data,sort_keys=True))
            out.setdefault(route,{})[label]=data
    return out

def fixture(i,credit="A",route="rock",origins=("index",),year=None):
    return dict(id=str(UUID(int=i)),title="Track "+str(i),credit=credit,routes={route:"direct"},origins=list(origins),year=year,score=1)
def controls(mode):
    a=fixture(1);b=fixture(2,"B",year=2000);c=fixture(3,"C",origins=("other",));d=fixture(4,"D",origins=("index","other"))
    e=fixture(5,"A",route="k-pop")
    if mode=="playlists":
        assert eligible([a,b,e],["rock"],year=(1990,2009))==[b]
        assert eligible([a,b,e],["rock","k-pop"])==[]
        assert rank([a,a,b],["rock"],"c",True)==rank([b,a],["rock"],"c",True)
        assert len(rank([a,b,c],["rock"],"c",True))==3
        bad=dict(identity=dict(namespace="musicbrainz_recording",id=a["id"]),title="x",credit="A",evidence="official_tagged_release_context")
        assert admit(bad,"rock") is None
        mixed=dict(a,routes={"rock":"inferred"})
        assert not eligible([mixed],["rock"],strict=True)
        assert not eligible([a,b],["rock"],exclude=[a["id"],b["id"]])
        long=[fixture(i,credit="C"+str(i)) for i in range(10,60)]
        page,n=paging(long,0);page2,n2=paging(long,n);page3,n3=paging(long,n2)
        assert len(page)==20 and len(page2)==20 and len(page3)==10 and n3 is None and page+page2+page3==long
    else:
        s=Station([a,b,c,d,e],"g","rock",seed=a["id"])
        old=s.ticket();s.change_policy({"other"})
        assert s.next(old,lambda _:"available")==("stale",None)
        got=[]
        while True:
            state,r=s.next(s.ticket(),lambda _:"available")
            if state=="exhausted":break
            got.append(r["id"])
        assert set(got)=={c["id"],d["id"]}
        assert s.next(s.ticket(),lambda _:"available")==("exhausted",None)
        s=Station([a,b,c,d],"g","rock")
        assert s.next(s.ticket(),lambda _:"unknown")==("exhausted",None) and len(s.deferred)==4
        s=Station([a,b,c,d],"g","rock")
        def revoke(_):s.change_policy(set());return "available"
        assert s.next(s.ticket(),revoke)==("stale",None) and not s.delivered
        try:Station([a],"g","rock",seed=b["id"])
        except ValueError:pass
        else:raise AssertionError("unverified seed")
        s=Station([fixture(i,"A") for i in range(10,14)],"g","rock")
        for _ in range(4):assert s.next(s.ticket(),lambda _:"available")[0]=="available"
        assert s.cooldown_relaxed==3 and s.next(s.ticket(),lambda _:"available")[0]=="exhausted"
    print("ARIA_RECIPE_CONTROLS",mode,"passed")
def main():
    p=argparse.ArgumentParser();p.add_argument("mode",choices=["playlists","stations"]);a=p.parse_args()
    controls(a.mode);generation,rows=load()
    assert rows,"no admitted real metadata rows"
    result=browse(rows,generation) if a.mode=="playlists" else station_replay(rows,generation)
    (Path(os.environ["RUNNER_TEMP"])/("aria-"+a.mode+"-study.json")).write_text(json.dumps(dict(scope="bounded_metadata_research_no_playback",generation=generation,source_sha=SHA,results=result)))
if __name__=="__main__":main()
