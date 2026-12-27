"""Pilot: artist essentials from pinned identity + public aggregate metadata.
No proprietary playlist copying, personal histories, audio, publication or playback.
"""
from pathlib import Path
from uuid import UUID
import collections, datetime, hashlib, json, os, re, tempfile, time, urllib.request, urllib.error, unicodedata
from aria_index_static_projection import selected, NEEDED
from aria_index_editorial_revision import attach_formats
from aria_source_index import read

ROOT=Path("index-ref/scripts")
TMP=Path(os.environ["RUNNER_TEMP"])
ARTISTS={
 "TWICE":"8da127cc-c432-418f-b356-ef36210d82ac",
 "Haken":"0246a3fd-a254-416d-8cd2-e31da4ac6f59",
 "Caligula's Horse":"3ab39ae8-599e-4d70-8902-894dcfcf4092",
 "Void Sector Zero":"c42de87c-8f8f-4dcc-ae57-0164f40cdda1",
}
MAX_CANDIDATES=800
BASE="https://api.listenbrainz.org/1/popularity/"
# Conservative editorial exclusions, never a recording identity merge.
QUALIFIER=re.compile(r"\s*[\(\[][^\)\]]*\b(?:live|remix|demo|karaoke|instrumental|acoustic|remaster(?:ed)?)\b[^\)\]]*[\)\]]\s*$",re.I)
def key(s):
    return " ".join("".join(c if unicodedata.category(c)[0] in "LMNS" else " " for c in unicodedata.normalize("NFKC",s).casefold()).split())
def uid(b):return str(UUID(bytes=bytes(b)))
def stable(*values):return hashlib.sha256("\x1f".join(map(str,values)).encode()).hexdigest()
def order_group(g):
    # Represent an ordinary album when available, otherwise an EP or single.
    return ({"album":0,"ep":1,"single":2}[g["kind"]],g["year"] is None,g["year"] or 9999,g["id"])
def source_candidates(db,name,mbid):
    ar=db.execute("SELECT id,name FROM base.disc_artist WHERE mbid=?",(UUID(mbid).bytes,)).fetchone()
    assert ar is not None and key(ar[1])==key(name),(name,"artist identity mismatch")
    aid=ar[0]
    credits=[c for c, in db.execute("SELECT a.credit FROM base.disc_credit_artist a JOIN base.disc_credit c ON a.credit=c.id WHERE a.artist=? AND c.expected_artists=1",(aid,))]
    rows=[];groups={};stats=collections.Counter()
    for cid in credits:
        for gid,uuid,title,year,kind in db.execute("SELECT g.id,g.mbid,g.title,g.first_year,t.name FROM base.disc_group g JOIN base.disc_group_type t ON t.id=g.primary_type WHERE g.credit_id=?",(cid,)):
            kind=kind.casefold()
            if kind not in ("album","ep","single"):continue
            actual=db.execute("SELECT id,primary_type FROM formats.group_identity WHERE mbid=?",(uuid,)).fetchone()
            if actual is None:stats["group_unknown_format"]+=1;continue
            labels=[label for label, in db.execute("SELECT t.label FROM formats.group_type j JOIN formats.type t ON t.id=j.type_id WHERE j.group_id=?",(actual[0],))]
            if labels:stats["group_special_type"]+=1;continue
            year=year if isinstance(year,int) and 1900<=year<=2026 else None
            groups[gid]=dict(id=uid(uuid),title=title,year=year,kind=kind)
    for cid in credits:
        for rid,uuid,title,video in db.execute("SELECT id,mbid,title,is_video FROM base.disc_recording WHERE credit_id=?",(cid,)):
            stats["recording_total"]+=1
            if video:stats["video_excluded"]+=1;continue
            if QUALIFIER.search(title):stats["qualifier_excluded"]+=1;continue
            candidate_groups=[groups[g] for g, in db.execute("SELECT release_group FROM base.disc_group_recording WHERE recording=?",(rid,)) if g in groups]
            if not candidate_groups:stats["no_ordinary_group"]+=1;continue
            group=min(candidate_groups,key=order_group)
            year=min((g["year"] for g in candidate_groups if g["year"] is not None),default=None)
            rows.append(dict(id=uid(uuid),title=title,group=group["id"],group_title=group["title"],year=year,title_key=key(title),users=None,listens=None))
    assert len(rows)==len({r["id"] for r in rows})
    years=[r["year"] for r in rows if r["year"] is not None]
    lo=min(years,default=0);hi=max(years,default=0)
    for r in rows:
        r["phase"]=None if r["year"] is None else min(2,3*(r["year"]-lo)//max(1,hi-lo+1))
    stats["ordinary_groups"]=len(groups)
    stats["eligible_recordings"]=len(rows)
    # If >800, sample independently from popularity, round-robin within canonical group.
    buckets=collections.defaultdict(list)
    for r in rows:buckets[r["group"]].append(r)
    for g in buckets:buckets[g].sort(key=lambda r:stable(mbid,r["id"]))
    sample=[]
    import itertools
    for layer in itertools.zip_longest(*(buckets[g] for g in sorted(buckets))):
        for r in layer:
            if r is not None and len(sample)<MAX_CANDIDATES:sample.append(r)
        if len(sample)>=MAX_CANDIDATES:break
    stats["sampled"]=len(sample);stats["sampled_groups"]=len({r["group"] for r in sample})
    stats["repeated_title_keys"]=sum(n-1 for n in collections.Counter(r["title_key"] for r in sample).values() if n>1)
    return sample,dict(stats)

def response(path,payload=None):
    # Query only aggregate popularity; no account, authorization or media URLs.
    data=None if payload is None else json.dumps(payload).encode()
    req=urllib.request.Request(BASE+path,data=data,headers={"User-Agent":"Aria editorial research/1.0 (bounded metadata pilot)","Accept":"application/json","Content-Type":"application/json"})
    start=time.monotonic()
    try:
        with urllib.request.urlopen(req,timeout=20) as r:
            body=r.read(2*1024*1024+1)
            if len(body)>2*1024*1024:raise ValueError("oversized metadata response")
            obj=json.loads(body)
            if not isinstance(obj,list):raise ValueError("unexpected shape")
            return obj,dict(status="ok",ms=round((time.monotonic()-start)*1000),bytes=len(body))
    except urllib.error.HTTPError as e:
        return None,dict(status="http_"+str(e.code),ms=round((time.monotonic()-start)*1000))
    except (urllib.error.URLError,TimeoutError,ValueError) as e:
        return None,dict(status=type(e).__name__,ms=round((time.monotonic()-start)*1000))
    finally:time.sleep(1.1)

def structural(rows,n):
    return greedy(rows,n,mode="structural")
def greedy(rows,n,mode):
    used=set();titles=set();groups=collections.Counter();phases=collections.Counter();output=[]
    known=sorted((r for r in rows if r["users"] is not None),key=lambda r:(-r["users"],r["id"]))
    # Rank percentiles are comparable within this artist only.
    percentile={r["id"]:1-i/max(1,len(known)-1) for i,r in enumerate(known)}
    pending=list(rows)
    while pending and len(output)<n:
        candidates=[r for r in pending if r["id"] not in used and r["title_key"] not in titles]
        if not candidates:break
        eligible_known=[r for r in candidates if r["id"] in percentile]
        if mode=="popularity" and not eligible_known:break
        if mode in ("group","group_phase","popularity") and eligible_known:candidates=eligible_known
        def sort(r):
            group_bonus=1/(1+groups[r["group"]])
            phase_bonus=0 if r["phase"] is None else 1/(1+phases[r["phase"]])
            if mode=="structural" or not eligible_known:return (-(group_bonus+.25*phase_bonus),stable("structural",r["id"]))
            if mode=="popularity":return (-percentile[r["id"]],r["id"])
            score=percentile[r["id"]]+.30*group_bonus+(.20*phase_bonus if mode=="group_phase" else 0)
            return (-score,r["id"])
        r=min(candidates,key=sort)
        pending.remove(r);used.add(r["id"]);titles.add(r["title_key"]);groups[r["group"]]+=1
        if r["phase"] is not None:phases[r["phase"]]+=1
        output.append(r)
    return output

def metrics(rows,n):
    cut=rows[:n];size=len(cut);groups=collections.Counter(r["group"] for r in cut)
    known=[r for r in cut if r["users"] is not None]
    assert size==len({r["id"] for r in cut})==len({r["title_key"] for r in cut})
    return dict(n=size,groups=len(groups),phases=len({r["phase"] for r in cut if r["phase"] is not None}),known=len(known),
      listener_count_sum=sum(r["users"] for r in known) if known else None,
      max_group_share=round(max(groups.values(),default=0)/size,4) if size else None,
      hhi=round(sum((v/size)**2 for v in groups.values()),4) if size else None)

def controls():
    a=dict(id="a",title_key="one",group="g",phase=0,users=10)
    b=dict(a,id="b",title_key="two",users=9)
    c=dict(a,id="c",title_key="three",group="h",phase=1,users=None)
    d=dict(a,id="d",users=1)
    rows=[a,b,c,d]
    assert [r["id"] for r in greedy(rows,4,"popularity")]==["a","b"]
    for mode in ("structural","group","group_phase"):
        full=greedy(rows,4,mode)
        assert len(full)==3 and metrics(full,4)["groups"]==2
        assert full[:2]==greedy(rows,2,mode)
        assert greedy(list(reversed(rows)),4,mode)==full
    assert QUALIFIER.search("Demo (Live)") and not QUALIFIER.search("Live Forever")
    assert metrics([],20)["listener_count_sum"] is None
    print("ARIA_CURATOR_CONTROLS passed")

def main():
    controls()
    NEEDED["curator"]=("base",)
    all_rows={}
    with tempfile.TemporaryDirectory(dir=TMP) as td:
        stage=Path(td)
        db,meta,proof=selected(stage,"curator",read(ROOT/"aria_index_full_package_pins.json"),read(ROOT/"aria_index_restore_proof_pins.json"))
        try:
            fmt=attach_formats(db,stage,read(ROOT/"aria_index_editorial_format_pins.json"))
            for name,mbid in ARTISTS.items():
                rows,counts=source_candidates(db,name,mbid)
                print("ARIA_CURATOR_POOL",name,json.dumps(counts,sort_keys=True))
                all_rows[name]=dict(mbid=mbid,counts=counts,rows=rows)
        finally:db.close()
    # Release the large source DB before external reads. Same frozen pool for every arm.
    stop=False
    for name,a in all_rows.items():
        rows=a["rows"];by_id={r["id"]:r for r in rows};requests=[];top_ids=[];seen=set()
        if not stop:
            top,receipt=response("top-recordings-for-artist/"+a["mbid"])
            requests.append(receipt)
            if receipt["status"]=="http_429":stop=True
            if top is not None:
                top_ids=[x["recording_mbid"] for x in top if isinstance(x,dict) and isinstance(x.get("recording_mbid"),str)]
        for i in range(0,len(rows),25):
            if stop:break
            ids=[r["id"] for r in rows[i:i+25]]
            batch,receipt=response("recording",{"recording_mbids":ids})
            requests.append(receipt)
            if receipt["status"]=="http_429":stop=True
            if batch is None:continue
            actual=[x.get("recording_mbid") for x in batch if isinstance(x,dict)]
            if len(actual)!=len(ids) or set(actual)!=set(ids):
                receipt["status"]="identity_or_count_mismatch";continue
            for x in batch:
                mbid=x["recording_mbid"]
                if mbid in seen:raise ValueError("duplicate batch ID")
                seen.add(mbid)
                for field,target in (("total_user_count","users"),("total_listen_count","listens")):
                    value=x.get(field)
                    if value is None or (type(value) is int and value>=0):by_id[mbid][target]=value
                    else:raise ValueError("invalid popularity counter")
        signals=dict(requests=len(requests),statuses=dict(collections.Counter(r["status"] for r in requests)),
          responses=len(seen),known=sum(r["users"] is not None for r in rows),null=sum(r["users"] is None and r["id"] in seen for r in rows),
          unqueried_or_failed=len(rows)-len(seen),top_returned=len(set(top_ids)),top_in_sample=len(set(top_ids)&set(by_id)),
          elapsed_ms=sum(r["ms"] for r in requests),bytes=sum(r.get("bytes",0) for r in requests))
        print("ARIA_CURATOR_SIGNAL",name,json.dumps(signals,sort_keys=True))
        arms={}
        for mode in ("structural","popularity","group","group_phase"):
            ranked=greedy(rows,40,mode)
            arms[mode]=dict(items=[dict(id=r["id"],title=r["title"],group=r["group"],group_title=r["group_title"],users=r["users"],year=r["year"]) for r in ranked],
               metrics={n:metrics(ranked,n) for n in (10,20,40)})
            print("ARIA_CURATOR_ARM",name,mode,json.dumps(arms[mode]["metrics"],sort_keys=True))
        a["signals"]=signals;a["arms"]=arms
    (TMP/"curator-pilot.json").write_text(json.dumps(dict(scope="research_only_no_playability_or_publication",proof=proof,formats=fmt,
      collected_at=datetime.datetime.now(datetime.timezone.utc).isoformat(),artists=all_rows),ensure_ascii=False))
if __name__=="__main__":main()
