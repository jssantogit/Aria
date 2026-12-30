"""Bounded metadata-only study. Never alters the signed pages or the channel."""
from collections import Counter
import json
import os
from pathlib import Path
import re
import time
from urllib.parse import urlencode
from urllib.request import Request, urlopen
from uuid import UUID

def mbid(value):
    try:
        if isinstance(value,str) and str(UUID(value))==value and UUID(value).int:
            return value
    except ValueError:
        pass

def recording_artist(row):
    credits=row.get("artist-credit")
    if row.get("video") not in (None,False,"false") or not isinstance(credits,list) or len(credits)!=1:
        return None
    credit=credits[0]
    artist=credit.get("artist") if isinstance(credit,dict) else None
    if isinstance(artist,dict):
        aid=mbid(artist.get("id"))
        if aid!="89ad4ac3-39f7-470e-963a-56509c546377": # Various Artists
            return aid

def country(row):
    code=row.get("country")
    # Android applies its ISO 3166 allowlist before composing a collection.
    if isinstance(code,str) and re.fullmatch("[A-Z]{2}",code) and code not in {"XW","XE","ZZ"}:
        return code

def exact(rows,wanted,extract):
    ids=Counter(r.get("id") for r in rows if isinstance(r,dict) and mbid(r.get("id")))
    return {r["id"]:value for r in rows if isinstance(r,dict) and mbid(r.get("id")) in wanted
            and ids[r["id"]]==1 and (value:=extract(r))}

def search(kind,ids,extract,stats):
    field={"recording":"rid","artist":"arid"}[kind]
    found={}
    ordered=sorted(ids)
    for i in range(0,len(ordered),20):
        batch=ordered[i:i+20]
        query=" OR ".join(f'{field}:"{item}"' for item in batch)
        params=urlencode(dict(fmt="json",query=query,limit=len(batch)))
        req=Request(f"https://musicbrainz.org/ws/2/{kind}/?{params}",
            headers={"User-Agent":"AriaIndexCountryStudy/1.0 ( https://github.com/jssantogit/Aria )"})
        for attempt in range(2):
            time.sleep(1.15 if not attempt else 5)
            try:
                with urlopen(req,timeout=15) as response:
                    rows=json.loads(response.read(4000000))[kind+"s"]
                if not isinstance(rows,list):raise ValueError("unexpected response")
                found.update(exact(rows,set(batch),extract))
                break
            except (OSError,ValueError,KeyError,TypeError) as e:
                stats[str(getattr(e,"code",type(e).__name__))]+=1
                if getattr(e,"code",None) in (400,401,403,429) or sum(stats.values())>=8:
                    return found
    return found

def main():
    path=Path(os.environ["ARIA_GENRE_SAMPLE"])
    sample=json.loads(path.read_bytes())
    ids={r["identity"]["id"] for route,pages in sample["pages"].items()
         if route.endswith("/tracks") for page in pages for r in page["rows"]
         if r.get("identity",{}).get("namespace")=="musicbrainz_recording" and mbid(r["identity"].get("id"))}
    if not 1<=len(ids)<=1000:raise ValueError("unexpected sample size")
    stats=Counter()
    credits=search("recording",ids,recording_artist,stats)
    countries=search("artist",set(credits.values()),country,stats) if not any(k in stats for k in ("403","429")) else {}
    proofs={rid:dict(artist=aid,country=countries[aid]) for rid,aid in credits.items() if aid in countries}
    print("COUNTRY_EVIDENCE",len(ids),len(credits),len(set(credits.values())),len(countries),len(proofs),dict(stats),flush=True)
    Path(str(path)+".countries").write_text(json.dumps(dict(generation=sample["generation"],
        genre_pin=sample["pins"]["genre"],scope="unsigned_artist_country_study",proofs=proofs)))

if __name__=="__main__":
    main()
