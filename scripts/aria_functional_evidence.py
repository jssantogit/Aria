"""Evidence availability for the missing functional recipes.
Authenticated Index artifacts + bounded public metadata, no personal history or audio.
"""
from pathlib import Path
from uuid import UUID
import collections,datetime as dt,functools,hashlib,json,os,re,subprocess,tempfile,time,urllib.request,urllib.error,urllib.parse,zipfile
from aria_index_static_projection import selected,NEEDED
from aria_index_editorial_revision import attach_formats
from aria_source_index import read
from aria_functional_contract import choose,TODAY
ROOT=Path("index-ref/scripts");TMP=Path(os.environ["RUNNER_TEMP"])
WIDE=(17999704900,"f5539cc3479900710350a65e2dcb5f1babce27229b5bdcc1ebf0133c0f42bc4b","aria-wide-sample.json")
ESS=(18000832849,"1a3d47af636d6fb39990ba41b5398f741289f974dd14339399e10b1778669a5d","curator-pilot.json")
ARTISTS={"TWICE":"8da127cc-c432-418f-b356-ef36210d82ac","Haken":"0246a3fd-a254-416d-8cd2-e31da4ac6f59","Caligula's Horse":"3ab39ae8-599e-4d70-8902-894dcfcf4092","Void Sector Zero":"c42de87c-8f8f-4dcc-ae57-0164f40cdda1"}
def uid(x):return str(UUID(bytes=bytes(x)))
def valid(s):
    try:return str(UUID(s))==s
    except (TypeError,ValueError,AttributeError):return False
def frozen(pin):
    aid,sha,name=pin;p=TMP/(str(aid)+".zip")
    with p.open("wb") as f:subprocess.run(["gh","api","repos/jssantogit/Aria/actions/artifacts/"+str(aid)+"/zip"],stdout=f,check=True)
    assert hashlib.sha256(p.read_bytes()).hexdigest()==sha
    with zipfile.ZipFile(p) as z:
        assert name in z.namelist();return json.loads(z.read(name))
def get(url):
    start=time.monotonic()
    try:
        # Public metadata only, no token or cookies.
        req=urllib.request.Request(url,headers={"User-Agent":"AriaFunctionalEvidenceStudy/1.0 (https://github.com/jssantogit/Aria)","Accept":"application/json"})
        with urllib.request.urlopen(req,timeout=18) as resp:
            body=resp.read(1024*1024+1)
            if len(body)>1024*1024:return "oversize",None
            return "ok",json.loads(body)
    except urllib.error.HTTPError as e:return "http_"+str(e.code),None
    except (urllib.error.URLError,TimeoutError,ValueError) as e:return type(e).__name__,None
    finally:time.sleep(max(0,1.2-(time.monotonic()-start)))
def iso(y,m,d):
    try:return dt.date(y,m,d).isoformat()
    except (ValueError,TypeError):return None
def tag_class(e):
    if e in {"direct_recording_membership","musicbrainz_signed_community_tag"}:return "direct"
    if e.startswith("inferred_from_"):return "inferred"
    return None
def radio_candidates():
    result={}
    for name,aid in ARTISTS.items():
        url="https://api.listenbrainz.org/1/lb-radio/artist/"+aid+"?"+urllib.parse.urlencode(dict(mode="medium",max_similar_artists=8,max_recordings_per_artist=4,pop_begin=0,pop_end=100))
        status,data=get(url);pairs=set()
        if status=="ok":
            if isinstance(data,dict) and all(isinstance(v,list) for v in data.values()):
                for owner,items in data.items():
                    for x in items:
                        if not isinstance(x,dict):continue
                        r,a=x.get("recording_mbid"),x.get("similar_artist_mbid")
                        if valid(r) and valid(a) and (not valid(owner) or owner==a):pairs.add((r,a))
                if len(pairs)>100:status="over_budget";pairs=set()
            else:status="unexpected_shape"
        result[aid]=dict(status=status,pairs=sorted(pairs),name=name)
        print("ARIA_FUNCTIONAL_RADIO_RESPONSE",name,status,len(pairs))
        if status=="http_429":break
    return result
def metadata():
    wide=frozen(WIDE);ess=frozen(ESS)
    assert wide["sequence"]==3 and wide["genre_root_sha256"]=="e485340e3f16de32f63fa3fa803a57ce92095f9fc379cf99ce2e8c24a635ebc2"
    genre_by_id=collections.defaultdict(dict)
    for route,x in wide["routes"].items():
        for r in x["rows"]:
            tag=tag_class(r.get("evidence",""))
            if r.get("identity",{}).get("namespace")=="musicbrainz_recording" and valid(r["identity"]["id"]) and tag:
                genre_by_id[r["identity"]["id"]][route]=tag
    radio=radio_candidates()
    nominated={r for a in radio.values() for r,_ in a["pairs"]}
    pop={};ess_ids=set()
    for name,a in ess["artists"].items():
        known=sorted((r for r in a["rows"] if r["users"] is not None),key=lambda r:(r["users"],r["id"]))
        # Tie-aware percentile within the same observed artist cohort.
        ranks={}
        for i,r in enumerate(known):ranks[r["users"]]=i/max(1,len(known)-1)
        for r in known:pop[(a["mbid"],r["id"])]=(r["users"],ranks[r["users"]])
        ess_ids.update(r["id"] for r in a["arms"]["group_phase"]["items"][:20])
    NEEDED["functional"]=("base",)
    rows={};artist_groups={};source_stats=collections.Counter();artist_lookup={}
    with tempfile.TemporaryDirectory(dir=TMP) as td:
        stage=Path(td);db,m,proof=selected(stage,"functional",read(ROOT/"aria_index_full_package_pins.json"),read(ROOT/"aria_index_restore_proof_pins.json"))
        try:
            assert proof==ess["proof"],"source generation mismatch"
            fmt=attach_formats(db,stage,read(ROOT/"aria_index_editorial_format_pins.json"))
            @functools.lru_cache(maxsize=None)
            def group(gid):
                g=db.execute("SELECT g.mbid,g.title,g.primary_type,t.name,g.first_year,g.first_month,g.first_day FROM base.disc_group g LEFT JOIN base.disc_group_type t ON t.id=g.primary_type WHERE g.id=?",(gid,)).fetchone()
                if not g:return None
                f=db.execute("SELECT id,primary_type FROM formats.group_identity WHERE mbid=?",(g[0],)).fetchone()
                if f is None or f[1]!=g[2]:return dict(id=uid(g[0]),known=False,forms=[],title=g[1])
                labels=[x.casefold() for x, in db.execute("SELECT t.label FROM formats.group_type j JOIN formats.type t ON t.id=j.type_id WHERE j.group_id=?",(f[0],))]
                return dict(id=uid(g[0]),known=True,title=g[1],forms=labels,kind=(g[3] or "").casefold(),
                            year=g[4] if type(g[4]) is int and 1900<=g[4]<=2026 else None,full_date=iso(g[4],g[5],g[6]))
            @functools.lru_cache(maxsize=None)
            def credit(cid):
                items=list(db.execute("SELECT a.mbid,c.position,c.join_phrase FROM base.disc_credit_artist c JOIN base.disc_artist a ON a.id=c.artist WHERE c.credit=? ORDER BY c.position",(cid,)))
                ids=[uid(v[0]) for v in items]
                guests=[ids[i] for i in range(1,len(ids)) if re.search(r"\b(?:feat(?:uring)?|ft)\b",items[i-1][2] or "",re.I)]
                return ids,guests
            def enrich(rid,row):
                mbid,title,cid,video=row
                if video:source_stats["video_excluded"]+=1;return
                aid=uid(mbid);ids,guests=credit(cid)
                if not ids:source_stats["empty_credit"]+=1;return
                groups=[g for (gid,) in db.execute("SELECT release_group FROM base.disc_group_recording WHERE recording=?",(rid,)) if (g:=group(gid))]
                ordinary=[g for g in groups if g["known"] and not g["forms"] and g["kind"] in ("album","single","ep")]
                years=[g["year"] for g in ordinary if g["year"] is not None];year=min(years) if years else None
                first=[g for g in ordinary if g["year"]==year]
                full=min((g["full_date"] for g in first),default=None) if first and all(g["full_date"] for g in first) and all(g["year"] is not None for g in ordinary) else None
                # Earliest KNOWN ordinary group date, not a claim of precisely when recording was made.
                forms=sorted({t for g in groups if g["known"] for t in g["forms"]})
                # Require both version wording and matching official group type; contextual group alone cannot prove individual track.
                version=[]
                for flag in ("live","remix"):
                    if flag in forms and re.search(r"[\(\[][^\)\]]*\b"+flag+r"\b[^\)\]]*[\)\]]\s*$",title,re.I):version.append(flag)
                group_ids={g["id"] for g in ordinary}
                r=dict(id=aid,title=title,kind="recording",audio_type="music_metadata",origins=["index"],artist_ids=ids,guest_ids=guests,
                       main_artist=ids[0] if len(ids)==1 else None,main_credit_proven=len(ids)==1,genres=genre_by_id.get(aid,{}),
                       ordinary_group_proven=bool(ordinary),ordinary_groups=sorted(group_ids),original_year=year,year_evidence="ordinary_group" if year else None,
                       original_date=full,date_evidence="original_group_exact" if full else None,
                       group_forms=forms,recording_forms=version,recording_form_proven=bool(version))
                if len(ids)==1 and (ids[0],aid) in pop:
                    r["popularity"],r["popularity_percentile"]=pop[(ids[0],aid)]
                rows[aid]=r
            for rid in sorted(set(genre_by_id)|nominated):
                r=db.execute("SELECT id,mbid,title,credit_id,is_video FROM base.disc_recording WHERE mbid=?",(UUID(rid).bytes,)).fetchone()
                if r:enrich(r[0],r[1:])
                else:source_stats["absent_recording"]+=1
            for name,aid in ARTISTS.items():
                ar=db.execute("SELECT id,name FROM base.disc_artist WHERE mbid=?",(UUID(aid).bytes,)).fetchone()
                assert ar is not None
                ids=[cid for cid, in db.execute("SELECT credit FROM base.disc_credit_artist WHERE artist=?",(ar[0],))]
                gset=set()
                for cid in ids:
                    for r in db.execute("SELECT id,mbid,title,credit_id,is_video FROM base.disc_recording WHERE credit_id=?",(cid,)):
                        if uid(r[1]) not in rows:enrich(r[0],r[1:])
                    for gid, in db.execute("SELECT id FROM base.disc_group WHERE credit_id=?",(cid,)):
                        if g:=group(gid):
                            gset.add(gid)
                types=collections.Counter()
                for gid in gset:
                    g=group(gid)
                    if not g["known"]:types["unknown"]+=1
                    elif g["forms"]:
                        for f in g["forms"]:types[f]+=1
                    else:types[g.get("kind","unknown")]+=1
                artist_groups[aid]=dict(name=name,types=dict(types),total=len(gset))
            # Artist countries: exact MBID sampled from each genre, plus four explicit controls.
            nominated_artists=set(ARTISTS.values())
            for route in wide["routes"]:
                nominated_artists.update(sorted({v["main_artist"] for v in rows.values() if route in v["genres"] and v["main_artist"]})[:2])
            for aid in sorted(nominated_artists):
                ar=db.execute("SELECT name FROM base.disc_artist WHERE mbid=?",(UUID(aid).bytes,)).fetchone()
                if ar:artist_lookup[aid]=ar[0]
            # Source-proposed similarity is an item relation, not proof of taste or identity; corroborate credited artist.
            for seed,info in radio.items():
                ok=0
                for rid,aid in info["pairs"]:
                    r=rows.get(rid)
                    if not r or aid not in r["artist_ids"] or aid==seed:continue
                    r.setdefault("similar_to",[]).append(seed);r["similarity_proven"]=True
                    ok+=1
                info["verified_related_candidates"]=ok
                print("ARIA_FUNCTIONAL_RADIO_MATCH",info["name"],ok)
        finally:db.close()
    # Exact public artist identity and country, not claim of cultural scene.
    country={}
    for aid in sorted(artist_lookup):
        status,v=get("https://musicbrainz.org/ws/2/artist/"+aid+"?fmt=json")
        value=v.get("country") if isinstance(v,dict) and v.get("id")==aid else None
        if value is not None and not re.fullmatch("[A-Z]{2}",str(value)):value=None
        if value:country[aid]=value
        print("ARIA_FUNCTIONAL_COUNTRY",aid,status,"known" if value else "unknown")
        if status=="http_429":break
    for r in rows.values():
        # Country recipe is artists of a country, not origin of a particular recording or musical scene.
        if r.get("main_artist") in country:r["artist_countries"]=[country[r["main_artist"]]];r["country_proven"]=True
    # Independent acoustic rollup: candidate labels only, with version/consensus gates.
    NEEDED["functional_acoustic"]=("acoustic",)
    acoustic=collections.Counter()
    with tempfile.TemporaryDirectory(dir=TMP) as td:
        db,m,same=selected(Path(td),"functional_acoustic",read(ROOT/"aria_index_full_package_pins.json"),read(ROOT/"aria_index_restore_proof_pins.json"))
        try:
            assert same==proof
            for rid,r in rows.items():
                z=db.execute("SELECT usable,missing_version,models FROM acoustic.ab_model_rollup WHERE mbid=?",(UUID(rid).bytes,)).fetchone()
                if not z:continue
                acoustic["rows_with_rollup"]+=1
                if not z[0] or z[1]:acoustic["excluded_unusable_or_missing_version"]+=1;continue
                models=json.loads(z[2]);accepted={}
                for key,labels in models.items():
                    if not key.startswith("mood_") and key!="voice_instrumental":continue
                    if len(labels)!=1:acoustic["disagreement_model"]+=1;continue
                    label,(n,total,lo,hi)=next(iter(labels.items()))
                    if n>=2 and lo>=800000:
                        accepted[key]=dict(label=label,support=n,min_probability=lo/1000000,scope="model_candidate_not_verified_mood")
                        acoustic[key+":"+label]+=1
                if accepted:r["model_candidates"]=accepted;acoustic["rows_with_consensus_candidate"]+=1
        finally:db.close()
    print("ARIA_FUNCTIONAL_ACOUSTIC",json.dumps(acoustic,sort_keys=True))
    return rows,dict(proof=proof,format=fmt,radio=radio,country_count=len(country),country_queries=len(artist_lookup),artist_groups=artist_groups,source_stats=source_stats,acoustic=acoustic,ess_ids=sorted(ess_ids))
def queue(pool,n=60):
    """Station metadata choices under injected simulated availability."""
    recent=[];served=[];seen=set();unknown=unavailable=0;relaxed=0
    while len(served)<n:
        left=[r for r in pool if r["id"] not in seen]
        if not left:break
        def performer(r):return r.get("main_artist") or tuple(r["artist_ids"])
        alternatives=[r for r in left if performer(r) not in recent[-3:]]
        r=min(alternatives or left,key=lambda x:hashlib.sha256(x["id"].encode()).hexdigest())
        seen.add(r["id"])
        f=int(hashlib.sha256(("sim"+r["id"]).encode()).hexdigest()[:4],16)%10
        if f==0:unavailable+=1;continue
        if f in (1,2):unknown+=1;continue
        if not alternatives:relaxed+=1
        served.append(r["id"]);recent.append(performer(r))
    assert len(served)==len(set(served))
    return dict(n=len(served),pool=len(pool),unknown=unknown,unavailable=unavailable,cooldown_relaxed=relaxed,scope="simulation_only")
def main():
    rows,proof=metadata();pool=list(rows.values())
    c=dict(today=TODAY,enabled=["index"],range=(2010,2019),essentials=proof["ess_ids"])
    result={}
    for name,aid in ARTISTS.items():
        ctx=dict(c,artist=aid)
        counts={}
        for recipe in ("artist_essentials","artist_deep_cuts","artist_career","artist_collaborations","artist_guest","artist_live","artist_remixes","artist_related","artist_acoustic","artist_influences"):
            # Full count of eligible rows; no cap hides absence.
            eligible=[r for r in pool if choose(recipe,[r],ctx,1)]
            counts[recipe]=len(eligible)
        own=[r for r in pool if aid in r["artist_ids"]]
        related=[r for r in pool if aid in r.get("similar_to",[]) and r.get("similarity_proven")]
        station=queue({r["id"]:r for r in own+related}.values())
        # Artist relation seed result has no claim of playback. If related empty, only artist catalog.
        data=dict(counts=counts,formats=proof["artist_groups"][aid],station=station,own=len(own),related=len(related))
        result[name]=data;print("ARIA_FUNCTIONAL_ARTIST",name,json.dumps(data,sort_keys=True))
    genres=sorted({g for r in pool for g in r["genres"]})
    for g in genres:
        ctx=dict(c,genre=g)
        year_counts={}
        for decade in (1970,1980,1990,2000,2010,2020):
            q=dict(ctx,range=(decade,decade+9))
            year_counts[decade]=sum(bool(choose("genre_decade",[r],q,1)) for r in pool)
        src=[r for r in pool if g in r["genres"]]
        new=sum(bool(choose("genre_new_releases",[r],ctx,1)) for r in src)
        panorama=choose("genre_panorama",src,ctx,20)
        ids={r["id"] for r in panorama}
        assert len(ids)==len(panorama)
        station=queue([r for r in src if r["id"] not in ids])
        values=dict(sample=len(src),decades=year_counts,recent_exact_group_date=new,playlist_seed_genre_fallback=station)
        print("ARIA_FUNCTIONAL_GENRE",g,json.dumps(values,sort_keys=True));result[g]=values
    countries=sorted({v for r in pool for v in r.get("artist_countries",[])})
    for country in countries:
        number=sum(bool(choose("country_artists",[r],dict(c,country=country),1)) for r in pool)
        print("ARIA_FUNCTIONAL_COUNTRY_RECIPE",country,number)
    print("ARIA_FUNCTIONAL_EVIDENCE_SUMMARY",json.dumps(dict(unique=len(rows),year_known=sum(r["original_year"] is not None for r in pool),
             exact_date_known=sum(r["original_date"] is not None for r in pool),artist_country_known=sum(bool(r.get("artist_countries")) for r in pool),
             model_candidates=sum(bool(r.get("model_candidates")) for r in pool),source_stats=proof["source_stats"]),sort_keys=True))
    (TMP/"aria-functional-evidence.json").write_text(json.dumps(dict(scope="candidate_metadata_research_no_personal_or_audio",provenance=proof,rows=rows,results=result),ensure_ascii=False))
if __name__=="__main__":main()
