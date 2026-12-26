#!/usr/bin/env python3
"""Bounded official MusicBrainz metadata search as a faster gap diagnostic.
Search is not a complete dump nor proof of all negative votes. Do not promote
results absent exact identity/tag evidence. Respect 1 request/sec and server refusal.
"""
import argparse,json,time,urllib.parse,urllib.request,urllib.error,unicodedata
from pathlib import Path
from uuid import UUID
TARGETS=("progressive death metal","raw black metal")
ENTITY={"artist":"artists","recording":"recordings","release-group":"release-groups"}
UA="AriaIndex/1.0 (https://github.com/jssantogit/Aria; personal metadata study)"
def norm(x):return " ".join(unicodedata.normalize("NFKC",x).casefold().split())
def collect(request):
    result=[];summary=[]
    for tag in TARGETS:
        for entity,plural in ENTITY.items():
            offset=0;seen=set();accepted=0;total=None;status="complete"
            try:
                while offset<1000:
                    response=request(entity,{"query":f'tag:"{tag}"',"fmt":"json","limit":100,"offset":offset})
                    total=response["count"];rows=response[plural]
                    if not rows:break
                    for row in rows:
                        mid=str(UUID(row["id"]))
                        if mid in seen:continue
                        seen.add(mid)
                        for item in row.get("tags",[]):
                            if norm(item["name"])!=tag:continue
                            count=item.get("count")
                            if type(count) is not int:continue
                            result.append(dict(route=tag,kind=entity.replace("-","_"),mbid=mid,votes=count,source="musicbrainz_public_tag_search",name=row.get("name",row.get("title"))))
                            if count>0:accepted+=1
                    offset+=len(rows)
                    if offset>=total:break
                if total is not None and offset<total:status="bounded_or_incomplete"
            except (OSError,ValueError,KeyError,TypeError) as e:status="unavailable:"+type(e).__name__+":"+str(e)[:160]
            summary.append(dict(route=tag,kind=entity,count=total,seen=len(seen),exact_positive=accepted,status=status))
    return dict(scope="bounded_official_tag_search_diagnostic_not_dump_or_negative_clearance",claims=result,summary=summary)
def request(entity,params):
    time.sleep(1.2)
    url="https://musicbrainz.org/ws/2/"+entity+"/?"+urllib.parse.urlencode(params)
    req=urllib.request.Request(url,headers={"User-Agent":UA,"Accept":"application/json"})
    with urllib.request.urlopen(req,timeout=25) as response:
        raw=response.read(8000001)
    if len(raw)>8000000:raise ValueError("response bound")
    return json.loads(raw)
def main():
    p=argparse.ArgumentParser();p.add_argument("--out",type=Path,required=True);a=p.parse_args();a.out.mkdir(parents=True,exist_ok=True)
    data=collect(request)
    (a.out/"tag-search-report.json").write_text(json.dumps(data,ensure_ascii=False,sort_keys=True)+"\n")
    print("ARIA_METAL_TAG_SEARCH "+json.dumps(data["summary"],ensure_ascii=False,sort_keys=True),flush=True)
if __name__=="__main__":main()
