"""Reference functional contracts, not production application code.
Every feature is evidence-gated; fixture tests are not live quality proof.
"""
import collections,datetime as dt,hashlib,json,os
from pathlib import Path
from copy import deepcopy
TODAY=dt.date(2026,12,27)
ORDER=("Lançamentos","Artistas","Álbuns","Singles e EPs","Essenciais","Playlists","Estações","Faixas","Para descobrir","Coletâneas","Ao vivo","Remixes","Reedições","Em breve","Subgêneros")
KNOWN={"direct","predominant","inferred"}
# Predicates are deliberately declarative, not arbitrary executable recipes.
RECIPES={
 "artist_essentials":("main_artist","ordinary","pop_or_structural"),
 "artist_deep_cuts":("main_artist","ordinary","low_known","not_essential"),
 "artist_career":("main_artist","ordinary","year_range"),
 "artist_collaborations":("credited_artist","multi_credit"),
 "artist_guest":("credited_artist","guest_proven"),
 "artist_live":("credited_artist","recording_live"),
 "artist_acoustic":("credited_artist","recording_acoustic"),
 "artist_remixes":("credited_artist","recording_remix"),
 "artist_influences":("influence_edge",),
 "artist_related":("similarity_edge",),
 "genre_essentials":("genre",),
 "genre_panorama":("genre",),
 "genre_discover":("genre_or_context","not_essential"),
 "decade":("year_range",),
 "year":("year_range",),
 "genre_decade":("genre","year_range"),
 "country_artists":("country",),
 "scene":("scene",),
 "genre_intersection":("intersection",),
 "instrumental":("recording_instrumental",),
 "acoustic":("recording_acoustic",),
 "mood":("verified_mood",),
 "context_activity":("verified_activity",),
 "new_releases":("recent",),
 "genre_new_releases":("genre","recent"),
 "favorite_new_releases":("recent","local_profile","favorite_artist"),
 "top_chart":("chart_scope",),
 "trends":("trend",),
 "anniversary":("anniversary",),
 "retrospective":("year_range",),
 "seasonal":("seasonal",),
 "personal_artist_mix":("local_profile","similar_or_main","personal_affinity"),
 "personal_genre_mix":("local_profile","genre","personal_affinity"),
 "personal_decade_mix":("local_profile","year_range","personal_affinity"),
 "personal_favorites":("local_profile","rating_high"),
 "personal_most_played":("local_profile","recent_completed"),
 "personal_repeat":("local_profile","repeat_recent"),
 "personal_rediscover":("local_profile","past_favorite_inactive"),
 "personal_discovery":("local_profile","personal_affinity","not_heard"),
 "personal_context":("local_profile","personal_affinity","verified_activity"),
}
def date(v):
    try:return dt.date.fromisoformat(v)
    except (ValueError,TypeError):return None
def visible(r,c):
    return r.get("id") and r.get("kind")=="recording" and r.get("audio_type")=="music_metadata" and bool(set(r.get("origins",[]))&set(c["enabled"]))
def genre(r,c):
    return r.get("genres",{}).get(c.get("genre")) in KNOWN
def valid_local(c):
    # Synthetic local profile only; future and cleared ratings never contribute.
    return c.get("local_enabled") is True and c.get("history_count",0)>=5
def events(r,c):
    if not valid_local(c):return []
    return [e for e in c.get("events",[]) if e["id"]==r["id"] and date(e.get("date")) is not None and date(e["date"])<c["today"]]
def completed(r,c,days):
    return sum(e.get("kind")=="complete" and (c["today"]-date(e["date"])).days<=days for e in events(r,c))
def rating(r,c):
    ev=[e for e in events(r,c) if e.get("kind") in ("rating","clear")]
    if not ev:return None
    a=max(ev,key=lambda e:(date(e["date"]),e.get("seq",0)))
    return a.get("value") if a["kind"]=="rating" else None
def year_range(r,c):
    yr=r.get("original_year");a,b=c.get("range",(None,None))
    return type(yr) is int and type(a) is int and type(b) is int and a<=yr<=b and r.get("year_evidence")=="ordinary_group"
def exact_date(r,c):
    return date(r.get("original_date")) if r.get("date_evidence")=="original_group_exact" else None
def window(r,c):
    d=exact_date(r,c)
    return d is not None and 0<=(c["today"]-d).days<=c.get("release_days",180)
def chart(r,c):
    x=r.get("chart",{});scope=c.get("chart_scope")
    return bool(scope) and x.get("scope")==scope and type(x.get("rank")) is int and x["rank"]>0 and date(x.get("as_of"))==c["today"]
def trend(r,c):
    x=r.get("trend",{});old=x.get("old",{});new=x.get("new",{})
    dimensions=("source","population","market","window_days")
    if any(not old.get(k) or old.get(k)!=new.get(k) for k in dimensions):return False
    d1,d2=date(old.get("end")),date(new.get("end"))
    if not d1 or not d2 or not (d1<d2<=c["today"]):return False
    a,b=old.get("count"),new.get("count")
    return type(a) is int and type(b) is int and 0<=a<b
def tagged(r,c,field,ctx):
    v=c.get(ctx);return bool(v) and v in r.get(field,[]) and r.get(field+"_proven") is True

def criteria(r,c,rule):
    a=c.get("artist");cnt=r.get("artist_ids",[])
    checks={
      "main_artist":lambda:bool(a) and a==r.get("main_artist") and r.get("main_credit_proven") is True,
      "credited_artist":lambda:bool(a) and a in cnt,
      "multi_credit":lambda:len(set(cnt))>=2,
      "guest_proven":lambda:bool(a) and a in r.get("guest_ids",[]),
      "ordinary":lambda:r.get("ordinary_group_proven") is True,
      "pop_or_structural":lambda:r.get("ordinary_group_proven") is True,
      "low_known":lambda:r.get("popularity_percentile") is not None and 0<=r["popularity_percentile"]<=.35,
      "not_essential":lambda:r["id"] not in c.get("essentials",[]),
      "year_range":lambda:year_range(r,c),
      "genre":lambda:genre(r,c),
      "genre_or_context":lambda:genre(r,c) or c.get("genre") in r.get("context_genres",[]),
      "intersection":lambda:len(set(c.get("intersection",[])))>=2 and all(r.get("genres",{}).get(g) in KNOWN for g in c["intersection"]),
      "country":lambda:bool(c.get("country")) and c["country"] in r.get("artist_countries",[]) and r.get("country_proven") is True,
      "scene":lambda:tagged(r,c,"scenes","scene"),
      "recording_live":lambda:"live" in r.get("recording_forms",[]) and r.get("recording_form_proven") is True,
      "recording_remix":lambda:"remix" in r.get("recording_forms",[]) and r.get("recording_form_proven") is True,
      "recording_acoustic":lambda:"acoustic" in r.get("recording_forms",[]) and r.get("recording_form_proven") is True,
      "recording_instrumental":lambda:"instrumental" in r.get("recording_forms",[]) and r.get("recording_form_proven") is True,
      "verified_mood":lambda:tagged(r,c,"moods","mood"),
      "verified_activity":lambda:tagged(r,c,"activities","activity"),
      "similarity_edge":lambda:bool(a) and a in r.get("similar_to",[]) and r.get("similarity_proven") is True and a not in cnt,
      "influence_edge":lambda:bool(a) and a in r.get("influences",[]) and r.get("influence_proven") is True and a not in cnt,
      "recent":lambda:window(r,c),
      "favorite_artist":lambda:bool(set(cnt)&set(c.get("favorites",[]))),
      "local_profile":lambda:valid_local(c),
      "chart_scope":lambda:chart(r,c),
      "trend":lambda:trend(r,c),
      "anniversary":lambda:(d:=exact_date(r,c)) is not None and d<c["today"] and (d.month,d.day)==(c["today"].month,c["today"].day),
      "seasonal":lambda:tagged(r,c,"seasonal_tags","seasonal") and (d:=date(c.get("valid_until"))) is not None and d>=c["today"],
      "similar_or_main":lambda:criteria(r,c,"main_artist") or criteria(r,c,"similarity_edge"),
      "personal_affinity":lambda:valid_local(c) and type(r.get("affinity")) in (int,float) and r["affinity"]>0 and r.get("affinity_source")=="local_ranker",
      "rating_high":lambda:(v:=rating(r,c)) is not None and v>=4,
      "recent_completed":lambda:completed(r,c,30)>0,
      "repeat_recent":lambda:completed(r,c,30)>=2,
      "past_favorite_inactive":lambda:bool([e for e in events(r,c) if e["kind"]=="complete" and (c["today"]-date(e["date"])).days>90]) and not completed(r,c,90) and (rating(r,c) or 0)>=4,
      "not_heard":lambda:not any(e.get("kind")=="complete" for e in events(r,c)),
    }
    return bool(checks[rule]())
def choose(recipe,rows,c,n=20):
    assert recipe in RECIPES
    pool=[r for r in rows if visible(r,c) and all(criteria(r,c,k) for k in RECIPES[recipe])]
    out=[];used=set();counts=collections.Counter()
    while pool and len(out)<n:
        def sort(r):
            evidence=0 if r.get("genres",{}).get(c.get("genre"))=="direct" else 1
            count=counts[r.get("main_artist") or r.get("credit") or r["id"]]
            pop=r.get("popularity")
            year=r.get("original_year") or 9999
            if recipe=="top_chart":return (r["chart"]["rank"],r["id"])
            if recipe in ("new_releases","genre_new_releases","favorite_new_releases"):
                return (-exact_date(r,c).toordinal(),count,r["id"])
            if recipe in ("artist_career","anniversary","retrospective","decade","year","genre_decade"):
                return (year,evidence,count,r["id"])
            if recipe=="trends":return (-(r["trend"]["new"]["count"]-r["trend"]["old"]["count"]),count,r["id"])
            if recipe=="artist_deep_cuts":return (count,r["popularity_percentile"],r["id"])
            if recipe.startswith("personal_"):return (count,-(rating(r,c) or 0),-(r.get("affinity") or 0),r["id"])
            return (evidence,count,pop is None,-(pop or 0),r["id"])
        r=min(pool,key=sort);pool.remove(r)
        if r["id"] in used:continue
        used.add(r["id"]);out.append(r);counts[r.get("main_artist") or r.get("credit") or r["id"]]+=1
    return out
def compose(rows,c):
    out={k:[] for k in ORDER};today=c["today"]
    for r in rows:
        if not (set(r.get("origins",[]))&set(c["enabled"])) or r.get("video") is True:continue
        k=r.get("kind")
        if k=="recording" and visible(r,c):
            if genre(r,c):out["Faixas"].append(r)
            elif c.get("genre") in r.get("context_genres",[]):out["Para descobrir"].append(r)
        elif k=="artist" and genre(r,c):out["Artistas"].append(r)
        elif k in ("group","edition") and genre(r,c):
            d=date(r.get("date")) if r.get("date_exact") else None
            if d and 0<=(today-d).days<=180 and r.get("is_original_release") is True:out["Lançamentos"].append(r)
            if d and d>today and r.get("future_confirmed") is True:out["Em breve"].append(r)
            if k=="group" and r.get("format_known") is True:
                forms=set(r.get("forms",[]))
                if not forms:
                    if r.get("primary")=="album":out["Álbuns"].append(r)
                    elif r.get("primary") in ("single","ep"):out["Singles e EPs"].append(r)
                for tag,section in (("compilation","Coletâneas"),("live","Ao vivo"),("remix","Remixes")):
                    if tag in forms:out[section].append(r)
            if k=="edition" and r.get("reissue_explicit") is True:out["Reedições"].append(r)
        elif k=="playlist" and r.get("owner")=="aria" and r.get("recipe") in RECIPES and r.get("members_verified") is True and r.get("count",0)>0:
            out["Essenciais" if r["recipe"] in ("artist_essentials","genre_essentials") else "Playlists"].append(r)
        elif k=="station" and ((r.get("mode")=="dynamic" and r.get("seed_proven") is True) or (r.get("mode")=="live" and r.get("live_verified") is True)):out["Estações"].append(r)
        elif k=="taxonomy" and r.get("relation") in ("child","related") and r.get("relation_verified") is True:out["Subgêneros"].append(r)
    result={}
    for section,items in out.items():
        unique={}
        for r in items:unique.setdefault((r["kind"],r["id"]),r)
        if unique:result[section]=list(unique.values())
    return result
def page(rows,generation,route,cursor=None):
    n=0
    if cursor:
        assert cursor[:2]==(generation,route),"stale/foreign cursor"
        n=cursor[2];assert type(n) is int and n>=0 and n%20==0
    return rows[n:n+20],(generation,route,n+20) if n+20<len(rows) else None

def acquisition(contributors,required_fields,enabled,budget):
    # Each response field remains attributed; failure is not emptiness.
    out={};events=[]
    for r in contributors:
        if r["source"] not in enabled:continue
        if len(events)>=budget or set(required_fields)<=set(out):break
        events.append((r["source"],r["status"]))
        if r["status"]!="ok":continue
        for f,v in r["fields"].items():
            if f in required_fields and v is not None:out.setdefault(f,(v,r["source"]))
    state="complete" if set(required_fields)<=set(out) else "partial" if out else "empty" if events and all(s=="empty" for _,s in events) else "unavailable"
    return out,state,events

def fixture():
    c=dict(today=TODAY,enabled=["index","live"],genre="progressive metal",artist="a",range=(2010,2019),intersection=["progressive metal","rock"],
        essentials=[],country="AU",scene="Brisbane",mood="relaxed",activity="focus",seasonal="winter",valid_until="2027-01-01",chart_scope="BR-week",
        local_enabled=True,history_count=10,favorites=["a"],events=[])
    r=dict(kind="recording",id="r",audio_type="music_metadata",origins=["index"],artist_ids=["a","b"],main_artist="a",main_credit_proven=True,guest_ids=["a"],
      genres={"progressive metal":"direct","rock":"inferred"},ordinary_group_proven=True,original_year=2016,year_evidence="ordinary_group",
      original_date="2026-12-27",date_evidence="original_group_exact",artist_countries=["AU"],country_proven=True,
      scenes=["Brisbane"],scenes_proven=True,recording_forms=["live","acoustic","remix","instrumental"],recording_form_proven=True,
      moods=["relaxed"],moods_proven=True,activities=["focus"],activities_proven=True,popularity_percentile=.20,popularity=30,
      affinity=.8,affinity_source="local_ranker",seasonal_tags=["winter"],seasonal_tags_proven=True,
      chart={"scope":"BR-week","rank":1,"as_of":"2026-12-27"},trend={"old":dict(source="x",population="p",market="BR",window_days=7,end="2026-12-20",count=3),"new":dict(source="x",population="p",market="BR",window_days=7,end="2026-12-27",count=8)})
    return r,c
def tests():
    base,c=fixture()
    for name,rules in RECIPES.items():
        r=deepcopy(base);ctx=deepcopy(c)
        if name in ("artist_related","artist_influences"):
            r.update(artist_ids=["b"],main_artist="b",similar_to=["a"],similarity_proven=True,influences=["a"],influence_proven=True)
        if name=="anniversary":r["original_date"]="2016-12-27"
        if name in ("personal_favorites","personal_most_played","personal_repeat"):
            ctx["events"]=[dict(id="r",kind="rating",value=5,date="2026-12-20"),dict(id="r",kind="complete",date="2026-12-21"),dict(id="r",kind="complete",date="2026-12-22")]
        if name=="personal_rediscover":ctx["events"]=[dict(id="r",kind="rating",value=5,date="2026-06-01"),dict(id="r",kind="complete",date="2026-08-01")]
        assert choose(name,[r],ctx)==[r],(name,rules)
        assert not choose(name,[dict(r,audio_type="video")],ctx),name
        assert not choose(name,[r],dict(ctx,enabled=[])),name
        if "local_profile" in rules:assert not choose(name,[r],dict(ctx,local_enabled=False)),name
    assert not choose("decade",[dict(base,original_year=None)],c)
    assert not choose("decade",[dict(base,year_evidence="reissue_year")],c)
    assert not choose("genre_intersection",[dict(base,genres={"progressive metal":"direct"})],c)
    assert not choose("mood",[dict(base,moods_proven=False)],c)
    assert not choose("instrumental",[dict(base,recording_form_proven=False)],c)
    assert not choose("artist_live",[dict(base,recording_forms=[],group_forms=["live"])],c)
    assert not choose("artist_deep_cuts",[dict(base,popularity_percentile=None)],c)
    assert not choose("artist_guest",[dict(base,guest_ids=[])],c)
    assert not choose("country_artists",[dict(base,country_proven=False)],c)
    assert not choose("trends",[dict(base,trend={"old":base["trend"]["old"],"new":dict(base["trend"]["new"],market="US")})],c)
    assert not choose("personal_favorites",[base],dict(c,events=[dict(id="r",kind="rating",value=5,date="2026-12-21",seq=1),dict(id="r",kind="clear",date="2026-12-22",seq=2),dict(id="r",kind="rating",value=5,date="2026-12-28",seq=3)]))
    assert not choose("personal_most_played",[base],dict(c,events=[dict(id="r",kind="skip",date="2026-12-21"),dict(id="r",kind="complete",date="2026-12-28")]))
    g=dict(id="g",kind="group",genres=base["genres"],origins=["index"],format_known=True,primary="album",forms=[],date="2026-12-25",date_exact=True,is_original_release=True)
    def x(id,kind,**fields):return dict(id=id,kind=kind,origins=["index"],**fields)
    sample=[base,g,dict(g,id="single",primary="single",is_original_release=False),dict(g,id="special",forms=["compilation","live","remix"]),dict(g,id="future",date="2027-03-01",future_confirmed=True),x("rerelease","edition",genres=base["genres"],reissue_explicit=True),
      x("artist","artist",genres=base["genres"]),x("own1","playlist",owner="aria",recipe="artist_essentials",members_verified=True,count=20),x("own2","playlist",owner="aria",recipe="decade",members_verified=True,count=20),
      x("radio","station",mode="dynamic",seed_proven=True),dict(base,id="unknown",genres={},context_genres=["progressive metal"]),x("child","taxonomy",relation="child",relation_verified=True),
      x("external","playlist",owner="provider",recipe="decade",members_verified=True,count=20),x("fake-live","station",mode="live",live_verified=False)]
    assert tuple(compose(sample,c))==ORDER
    assert not any(r["id"] in {"external","fake-live"} for rows in compose(sample,c).values() for r in rows)
    assert "Coletâneas" not in compose([dict(g,format_known=False)],c)
    assert "Reedições" not in compose([x("remaster","edition",genres=base["genres"],reissue_explicit=False)],c)
    assert "Singles e EPs" not in compose([dict(g,primary="album",track_count=1)],c)
    assert not compose(sample,dict(c,enabled=[]))
    rows=[dict(base,id=str(i)) for i in range(53)]
    ordered=choose("genre_essentials",rows,c,100)
    assert ordered==choose("genre_essentials",list(reversed(rows)),c,100)
    p1,k=page(ordered,"g","route");p2,k=page(ordered,"g","route",k);p3,k=page(ordered,"g","route",k)
    assert list(map(len,(p1,p2,p3)))==[20,20,13] and k is None and p1+p2+p3==ordered
    try:page(ordered,"new","route",("g","route",20))
    except AssertionError:pass
    else:raise AssertionError("stale cursor")
    responses=[dict(source="a",status="ok",fields={"artist":"A"}),dict(source="b",status="failed",fields={}),dict(source="c",status="ok",fields={"album":"B","artist":"wrong"})]
    result,state,used=acquisition(responses,["artist","album"],{"a","b","c"},3)
    assert state=="complete" and result=={"artist":("A","a"),"album":("B","c")}
    assert acquisition(responses,["artist","album"],{"a","b"},3)[1]=="partial"
    assert acquisition(responses,["artist"],{"b"},3)[1]=="unavailable"
    assert acquisition([dict(source="a",status="empty",fields={})],["artist"],{"a"},1)[1]=="empty"
    print("ARIA_FUNCTIONAL_CONTRACT",json.dumps(dict(sections=len(ORDER),recipes=len(RECIPES),all_recipe_positive_negative=True,local_harness="synthetic",source_policy="synthetic",paging=[20,20,13])))
    path=Path(os.environ["RUNNER_TEMP"])/"aria-functional-registry.json"
    path.write_text(json.dumps(dict(scope="reference_contract_synthetic_not_production",sections=ORDER,recipes=RECIPES),ensure_ascii=False,indent=2))
if __name__=="__main__":tests()
