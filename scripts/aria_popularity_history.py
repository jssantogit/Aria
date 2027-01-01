"""Compare two like-for-like public recording snapshots. No extrapolation."""
from collections import defaultdict
from itertools import groupby
from uuid import UUID

WEIGHTS={"spotify_plays":35,"ams":30,"ytm":25,"listenbrainz_listens":10}

def rows(snapshot):
    output={}
    for row in snapshot["rows"]:
        key=row["recording_mbid"]
        if str(UUID(key))!=key or not UUID(key).int or key in output:
            raise ValueError("invalid or duplicate recording")
        output[key]=row
    return output

def elapsed(old,new,provider):
    field="observed_at" if provider=="listenbrainz_listens" else "native_observed_at"
    a,b=old.get(field),new.get(field)
    if type(a)!=int or type(b)!=int or a<=0:return None
    seconds=b-a
    return seconds/86400 if 86400<=seconds<=14*86400 else None

def delta(a,b,source):
    if source in ("ams","ytm"):
        if not isinstance(a,dict) or not isinstance(b,dict):return None
        if a.get("market")!="BR" or b.get("market")!="BR":return None
        if a.get("size")!=b.get("size") or a.get("chart")!=b.get("chart"):return None
        if not a.get("chart"):return None
        s,i,j=a.get("size"),a.get("position"),b.get("position")
        if not all(type(v)==int for v in (s,i,j)) or not 1<=min(i,j)<=max(i,j)<=s or s<2:return None
        return (i-j)/(s-1)
    if type(a)==type(b)==int and 0<=a<=b<2**63:return b-a
    return None

def growth(previous,current):
    if not all(x.get("scope")=="aria_recording_popularity_v1" for x in (previous,current)):
        raise ValueError("snapshot scope")
    for key in ("generation","genre_pin"):
        if not previous.get(key) or previous[key]!=current.get(key):raise ValueError("different sample lineage")
    before,after=rows(previous),rows(current)
    total=defaultdict(float);weights=defaultdict(int);coverage={}
    for source,weight in WEIGHTS.items():
        days=elapsed(previous,current,source)
        if days is None:continue
        old_keys = {k for k, row in before.items() if row.get(source) is not None}
        new_keys = {k for k, row in after.items() if row.get(source) is not None}
        changes=[]
        for key in old_keys & new_keys:
            d=delta(before[key].get(source),after[key].get(source),source)
            if d is not None:changes.append((d/days,key))
        changes.sort()
        coverage[source] = dict(
            previous=len(old_keys), current=len(new_keys),
            overlap=len(old_keys & new_keys), comparable=len(changes),
            excluded=len(old_keys & new_keys) - len(changes),
            rising=sum(v > 0 for v, _ in changes),
            unchanged=sum(v == 0 for v, _ in changes),
            falling=sum(v < 0 for v, _ in changes), days=days,
        )
        if len(changes)<2 or changes[0][0]==changes[-1][0]:continue
        start=0
        for rate,items in groupby(changes,key=lambda p:p[0]):
            group=list(items)
            percentile=(start+(len(group)-1)/2)/(len(changes)-1)
            start+=len(group)
            for _,key in group:
                total[key]+=weight*(percentile if rate>0 else 0)
                weights[key]+=weight
    # An absent comparison remains unknown. Zero means no measured gain.
    return {k:total[k]/w for k,w in weights.items()},coverage
