"""Private, bounded recording count sample. No titles, artist scores or account data."""
import json, os, time
from pathlib import Path
from urllib.request import Request, urlopen
from urllib.error import HTTPError
from uuid import UUID

def collect(ids):
    request=Request("https://api.listenbrainz.org/1/popularity/recording",
        data=json.dumps({"recording_mbids":ids}).encode(),
        headers={"Content-Type":"application/json","User-Agent":"Aria/1.0 (https://github.com/jssantogit/Aria)"})
    with urlopen(request,timeout=20) as response:
        rows=json.loads(response.read(128001))
    if not isinstance(rows,list) or len(rows)!=len(ids) or {r["recording_mbid"] for r in rows}!=set(ids):
        raise ValueError("recording response mismatch")
    for row in rows:
        count,users=row["total_listen_count"],row["total_user_count"]
        if count is None and users is None:continue
        if type(count)!=int or type(users)!=int or not 0<=users<=count:raise ValueError("invalid counts")
        yield dict(recording_mbid=row["recording_mbid"],listenbrainz_listens=count)

def main():
    path=Path(os.environ["ARIA_GENRE_SAMPLE"])
    sample=json.loads(path.read_bytes())
    pools={route:{row["identity"]["id"] for page in pages for row in page["rows"]
                 if row["identity"]["namespace"]=="musicbrainz_recording"}
           for route,pages in sample["pages"].items() if route.endswith("/tracks")}
    ids=sorted(set().union(*pools.values()))
    if not 1<=len(ids)<=1000 or any(str(UUID(x))!=x for x in ids):raise ValueError("unexpected sample")
    rows=[]
    for i in range(0,len(ids),100):
        if i:time.sleep(1.2)
        for attempt in range(3):
            try:
                batch=list(collect(ids[i:i+100]))
                rows.extend(batch)
                break
            except HTTPError as exc:
                if attempt==2 or exc.code not in (429,502,503,504):raise
                time.sleep(max(5,int(exc.headers.get("Retry-After","5"))))
    known={r["recording_mbid"]:r["listenbrainz_listens"] for r in rows}
    print("POPULARITY_SAMPLE",len(ids),len(rows),sum(v>0 for v in known.values()))
    for label,segment in sample["cases"].items():
        values=[known[x] for x in pools[f"genre/{segment}/tracks"] if x in known]
        print("RANKABLE",label,len(values),len(set(values)))
    if len(set(known.values()))<2:raise ValueError("insufficient observations")
    snapshot=dict(scope="aria_recording_popularity_v1",generation=sample["generation"],
                  genre_pin=sample["pins"]["genre"],rows=rows,observed_at=int(time.time()))
    Path(str(path)+".popularity.json").write_text(json.dumps(snapshot,sort_keys=True))
if __name__=="__main__":main()
