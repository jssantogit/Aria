"""Reference station modes and surface contracts. No playback calls.
Actual genre/track replay is separate; modes and gating fixture tests are synthetic.
"""
from aria_functional_contract import choose,visible,compose,page,KNOWN
import collections,datetime as dt,json,os
from pathlib import Path
MODES=("artist_catalog","artist_related","track_related","genre","playlist","decade","country","scene","mood","activity","personal","live")
SURFACES={
 "home":("Continuar escutando","Lançamentos","Em breve","Para descobrir","Essenciais","Playlists","Estações","Tendências","Aniversários"),
 "artist":("Músicas mais tocadas","Álbuns","Singles e EPs","Essenciais","Playlists","Coletâneas","Ao vivo","Remixes","Reedições","Participações","Artistas semelhantes","Estações"),
 "album":("Faixas","Outras edições","Créditos","Mais do artista"),
 "search":("Faixas","Artistas","Álbuns","Playlists","Estações"),
}
def authorized(r,c):return bool(set(r.get("origins",[]))&set(c["enabled"]))
def edge(r,subject,kind,c):
    return any(e.get("subject")==subject and e.get("kind")==kind and e.get("verified") is True and e.get("source") in c["enabled"] for e in r.get("edges",[]))
def station_plan(mode,seed,rows,c):
    if mode not in MODES or seed.get("verified") is not True or seed.get("source") not in c["enabled"]:return None
    pool=[r for r in rows if visible(r,c)]
    sid=seed.get("id")
    if not sid:return None
    if mode=="live":
        # Dedicated native resource, never turn it into a playlist.
        return dict(mode="live",resource=sid,pool=[],fallback=None) if seed.get("kind")=="station" and seed.get("live_verified") is True else None
    kinds={"artist_catalog":"artist","artist_related":"artist","track_related":"recording","genre":"genre","playlist":"playlist","decade":"period","country":"country","scene":"scene","mood":"mood","activity":"activity","personal":"profile"}
    if seed.get("kind")!=kinds[mode]:return None
    fallback=None
    if mode.startswith("artist"):
        own=[r for r in pool if sid in r.get("artist_ids",[])]
        if mode=="artist_catalog":accepted=own
        else:
            related=[r for r in pool if sid not in r.get("artist_ids",[]) and edge(r,sid,"similar_artist",c)]
            if not related:fallback="artist_catalog"
            accepted=own+related
    elif mode=="track_related":
        # Record ID must be in verified pool, no match on text.
        if not any(r["id"]==sid for r in pool):return None
        accepted=[r for r in pool if r["id"]!=sid and edge(r,sid,"similar_recording",c)]
        if not accepted:
            g=seed.get("fallback_genre")
            target=next(r for r in pool if r["id"]==sid)
            if not g or target.get("genres",{}).get(g) not in KNOWN:return None
            accepted=[r for r in pool if r["id"]!=sid and r.get("genres",{}).get(g) in KNOWN]
            fallback="genre"
    elif mode=="genre":
        accepted=[r for r in pool if r.get("genres",{}).get(sid) in KNOWN]
    elif mode=="playlist":
        if seed.get("members_verified") is not True or not seed.get("members"):return None
        members=set(seed["members"])
        own=[r for r in pool if r["id"] in members]
        if not own:return None
        related=[r for r in pool if r["id"] not in members and any(edge(r,v,"similar_recording",c) for v in members)]
        accepted=own+related
        if not related:fallback="playlist_rotation"
    elif mode in ("decade","country","scene","mood","activity"):
        request={"decade":("decade","range",seed.get("range")),"country":("country_artists","country",sid),
                 "scene":("scene","scene",sid),"mood":("mood","mood",sid),"activity":("context_activity","activity",sid)}
        recipe,key,value=request[mode]
        if value is None:return None
        accepted=choose(recipe,pool,dict(c,**{key:value}),n=len(pool))
    else:
        # Cold start is a public genre station, never pretend to know personal taste.
        if c.get("local_enabled") is True and c.get("history_count",0)>=5:
            accepted=choose("personal_discovery",pool,c,n=len(pool))
        else:
            g=seed.get("fallback_genre")
            if not g:return None
            accepted=[r for r in pool if r.get("genres",{}).get(g) in KNOWN];fallback="genre"
    # No attribution to a service; a fallback changes the internal mode, not a fake claim.
    return dict(mode=mode,pool=list({r["id"]:r for r in accepted}.values()),fallback=fallback) if accepted else None

class Session:
    def __init__(self,mode,seed,rows,context,generation):
        self.mode=mode;self.seed=seed;self.rows=rows;self.context=context;self.generation=generation;self.epoch=0
        self.attempted={seed["id"]} if seed["kind"]=="recording" else set()
        self.recent=[];self.served=[];self.unknown=set();self.missing=set();self.buffer=[]
    def ticket(self):return (self.generation,self.epoch)
    def change(self,context,generation):
        self.context=context;self.generation=generation;self.epoch+=1;self.buffer=[]
    def next(self,ticket,resolve):
        if ticket!=self.ticket():return "stale",None
        plan=station_plan(self.mode,self.seed,self.rows,self.context)
        if not plan:return "unavailable",None
        if plan["mode"]=="live":return "native_live_resource",plan["resource"]
        left=[r for r in plan["pool"] if r["id"] not in self.attempted]
        def performer(r):return r.get("main_artist") or tuple(r.get("artist_ids",[]))
        for _ in range(len(left)+1):
            if not left:self.buffer=[];return "exhausted",None
            good=[r for r in left if performer(r) not in self.recent[-3:]]
            self.buffer=(good or left)[:20];assert len(self.buffer)<=20
            r=self.buffer[0];left.remove(r);self.attempted.add(r["id"])
            status=resolve(r)
            if ticket!=self.ticket():return "stale",None
            if status=="unknown":self.unknown.add(r["id"]);continue
            if status=="unavailable":self.missing.add(r["id"]);continue
            assert status=="available" and authorized(r,self.context)
            self.served.append(r["id"]);self.recent.append(performer(r));return "available",r
        raise AssertionError("loop")
def surface(name,inputs,c):
    order=SURFACES[name];result={}
    for title in order:
        # Each semantic shelf has independent admission. Unknown provider labels ignored.
        for entry in inputs.get(title,[]):
            if not authorized(entry,c) or entry.get("video"):continue
            if title in ("Continuar escutando","Para descobrir") and entry.get("personal") is True and not c.get("local_enabled"):continue
            if title=="Artistas semelhantes" and entry.get("similarity_proven") is not True:continue
            if name=="album" and title=="Outras edições" and entry.get("same_group_proven") is not True:continue
            if name=="album" and title=="Faixas" and entry.get("edition_id")!=c.get("edition"):continue
            result.setdefault(title,[]).append(entry)
    if name=="album" and "Faixas" in result:
        result["Faixas"].sort(key=lambda r:(r["disc"],r["position"]))
        assert len({(r["disc"],r["position"]) for r in result["Faixas"]})==len(result["Faixas"])
    # Per-section identity dedup; order remains semantic.
    return {title:list({r["id"]:r for r in values}.values()) for title,values in result.items()}
def tests():
    c=dict(enabled=["index","similarity"],today=dt.date(2026,12,27),local_enabled=True,history_count=10,edition="e")
    def row(i,artist,**kw):
        r=dict(id=i,kind="recording",origins=["index"],audio_type="music_metadata",artist_ids=[artist],main_artist=artist,
           genres={"rock":"direct"},original_year=2016,year_evidence="ordinary_group",artist_countries=["AU"],country_proven=True,
           moods=["relaxed"],moods_proven=True,activities=["focus"],activities_proven=True,scenes=["Brisbane"],scenes_proven=True,
           affinity=.8,affinity_source="local_ranker")
        r.update(kw);return r
    def rel(kind,sub):return dict(kind=kind,subject=sub,source="similarity",verified=True)
    a=row("r1","a");b=row("r2","b",edges=[rel("similar_artist","a"),rel("similar_recording","r1")]);d=row("r3","b")
    pool=[a,b,d]
    def seed(kind,id,**kw):return dict(kind=kind,id=id,verified=True,source="index",**kw)
    cases={
      "artist_catalog":seed("artist","a"),"artist_related":seed("artist","a"),
      "track_related":seed("recording","r1",fallback_genre="rock"),"genre":seed("genre","rock"),
      "playlist":seed("playlist","p",members=["r1"],members_verified=True),
      "decade":seed("period","2010s",range=(2010,2019)),"country":seed("country","AU"),
      "scene":seed("scene","Brisbane"),"mood":seed("mood","relaxed"),"activity":seed("activity","focus"),
      "personal":seed("profile","local",fallback_genre="rock"),"live":seed("station","native",live_verified=True)}
    for mode,s in cases.items():
        assert station_plan(mode,s,pool,c) is not None,mode
        assert station_plan(mode,dict(s,verified=False),pool,c) is None
        assert station_plan(mode,s,pool,dict(c,enabled=[])) is None
        assert station_plan(mode,dict(s,kind="wrong"),pool,c) is None
    assert {r["id"] for r in station_plan("artist_related",cases["artist_related"],pool,c)["pool"]}=={"r1","r2"}
    af=station_plan("artist_related",cases["artist_related"],pool,dict(c,enabled=["index"]))
    assert af["fallback"]=="artist_catalog" and [r["id"] for r in af["pool"]]==["r1"]
    assert station_plan("track_related",seed("recording","missing",fallback_genre="rock"),pool,c) is None
    tf=station_plan("track_related",cases["track_related"],pool,dict(c,enabled=["index"]))
    assert tf["fallback"]=="genre" and {r["id"] for r in tf["pool"]}=={"r2","r3"}
    assert station_plan("playlist",seed("playlist","p",members=["r1"],members_verified=False),pool,c) is None
    assert station_plan("personal",cases["personal"],pool,dict(c,local_enabled=False))["fallback"]=="genre"
    assert station_plan("live",seed("station","native",live_verified=False),pool,c) is None
    assert station_plan("mood",seed("mood","relaxed"),[dict(a,moods_proven=False)],c) is None
    s=Session("track_related",cases["track_related"],pool,c,"g1")
    ticket=s.ticket();assert s.next(ticket,lambda _:"available")[1]["id"]=="r2"
    s.change(dict(c,enabled=["index"]),"g1")
    assert s.next(ticket,lambda _:"available")==("stale",None)
    assert s.next(s.ticket(),lambda _:"available")[1]["id"]=="r3"
    assert s.next(s.ticket(),lambda _:"available")==("exhausted",None)
    s=Session("genre",cases["genre"],pool,c,"g1")
    assert s.next(s.ticket(),lambda _:"unknown")==("exhausted",None) and len(s.unknown)==3
    s=Session("genre",cases["genre"],pool,c,"g1")
    def revoke(_):s.change(dict(c,enabled=[]),"g1");return "available"
    assert s.next(s.ticket(),revoke)==("stale",None) and not s.served
    s=Session("live",cases["live"],pool,c,"g1");assert s.next(s.ticket(),lambda _: (_ for _ in ()).throw(AssertionError("must not resolve audio")))==("native_live_resource","native")
    # Surface ordering independent of incoming provider shelf order, evidence gate and edition boundaries.
    for name,order in SURFACES.items():
        sample={}
        for i,title in enumerate(reversed(order)):
            sample[title]=[dict(id=str(i),origins=["index"],similarity_proven=True,same_group_proven=True,edition_id="e",disc=1,position=i+1)]
        sample["Proveedor interno"]=[dict(id="x",origins=["index"])]
        assert tuple(surface(name,sample,c))==order
        assert surface(name,sample,dict(c,enabled=[]))=={}
    assert surface("artist",{"Artistas semelhantes":[dict(id="x",origins=["index"],similarity_proven=False)]},c)=={}
    assert surface("album",{"Faixas":[dict(id="x",origins=["index"],edition_id="other",disc=1,position=1)]},c)=={}
    assert surface("home",{"Para descobrir":[dict(id="x",origins=["index"],personal=True)]},dict(c,local_enabled=False))=={}
    print("ARIA_SURFACE_STATION_CONTRACT",json.dumps(dict(station_modes=len(MODES),surfaces=len(SURFACES),controls="passed",availability="synthetic",native_live="resource_only")))
    (Path(os.environ["RUNNER_TEMP"])/"aria-station-modes.json").write_text(json.dumps(dict(scope="reference_contract_synthetic",station_modes=MODES,surfaces=SURFACES),ensure_ascii=False,indent=2))
if __name__=="__main__":tests()
