#!/usr/bin/env python3
"""VocaDB licensed, rate-limited metadata adapter for the offline source index.
Read only direct genre tag usage on original song entities; never fetch media,
lyrics, PVs, thumbnails or assume identity from title-only joins.
"""
import argparse,json,re,time
from collections import Counter
from pathlib import Path
from urllib.parse import quote,urlencode
from urllib.request import Request,build_opener,HTTPRedirectHandler
from urllib.error import HTTPError,URLError
from aria_source_index import safe_text
BASE="https://vocadb.net/api/"
DOC="https://wiki.vocadb.net/docs/footer/license"
TAGS=("j-pop","pop","rock","metal","progressive metal","electronic","jazz","drum and bass","synthpop")
CAP=30
class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self,*a,**kw):return None
class PublicMetadata:
    def __init__(self,cache):
        self.cache=cache;cache.mkdir(parents=True,exist_ok=True);self.last=0
    def get(self,path):
        import hashlib
        f=self.cache/(hashlib.sha256(path.encode()).hexdigest()+".json")
        if f.exists():return "cache",json.loads(f.read_text())
        wait=1.25-(time.monotonic()-self.last)
        if wait>0:time.sleep(wait)
        try:
            req=Request(BASE+path,headers={"User-Agent":"AriaSourceIndex/1.0 (+https://github.com/jssantogit/Aria)"})
            with build_opener(NoRedirect).open(req,timeout=25) as r:
                raw=r.read(2_000_001)
                if len(raw)>2_000_000:return "oversized",None
                obj=json.loads(raw)
                if not isinstance(obj,dict):return "invalid_json",None
                # Only the required metadata is projected to durable index outputs.
                # Temporary cache cannot be published and contains no requested media.
                f.write_text(json.dumps(obj,ensure_ascii=False))
                return "http200",obj
        except HTTPError as e:return "http"+str(e.code),None
        except (URLError,TimeoutError,ValueError,OSError):return "unavailable",None
        finally:self.last=time.monotonic()
def tag_key(s):return s.strip().lower() if isinstance(s,str) else ""
def positive_id(v):return type(v) is int and 0<v<2**31
def exact_tag(row,requested):
    return bool(row and positive_id(row.get("id")) and tag_key(row.get("name"))==requested and tag_key(row.get("categoryName")) in {"genre","genres"})
def rejection_reason(row,tag):
    if not positive_id(row.get("id")):return "invalid_id"
    if row.get("songType")!="Original":return "type_not_original"
    if row.get("deleted") is True or row.get("mergedTo"):return "deleted_or_merged"
    tags=row.get("tags")
    if not isinstance(tags,list):return "tags_not_list"
    matching=[t for t in tags if isinstance(t,dict) and isinstance(t.get("tag"),dict) and t["tag"].get("id")==tag["id"]]
    if len(matching)!=1:return "direct_tag_missing_or_ambiguous"
    use=matching[0];count=use.get("count")
    if type(count) is not int or count<1:return "usage_count_missing_or_nonpositive"
    if not exact_tag(use["tag"],tag_key(tag["name"])):return "nested_tag_metadata_mismatch"
    title=row.get("name");credit=row.get("artistString")
    if not safe_text(title,240) or not title.strip():return "title_missing_or_invalid"
    if not safe_text(credit,480) or not credit.strip():return "credit_missing_or_invalid"
    return "accepted"
def parse_song(row,tag):
    if not positive_id(row.get("id")) or row.get("songType")!="Original" or row.get("deleted") is True or row.get("mergedTo"):return None
    ids=[t for t in row.get("tags",[]) if isinstance(t,dict) and isinstance(t.get("tag"),dict) and t["tag"].get("id")==tag["id"]]
    if len(ids)!=1:return None
    use=ids[0];count=use.get("count")
    if type(count) is not int or count<1 or not exact_tag(use["tag"],tag_key(tag["name"])):return None
    title=row.get("name");credit=row.get("artistString")
    if not safe_text(title,240) or not title.strip() or not safe_text(credit,480) or not credit.strip():return None
    length=row.get("lengthSeconds")
    return {"source":"vocadb","kind":"recording","native_id":str(row["id"]),"title":title,"credit":credit,
        "duration_seconds":length if type(length) is int and 0<length<86400 else None,
        "tag_id":str(tag["id"]),"tag":tag_key(tag["name"]),"tag_count":count,"scope":"direct_source_genre_tag",
        "source_url":"https://vocadb.net/S/"+str(row["id"]),"license":"CC BY","license_url":DOC}
def run(client):
    rows=[];outcomes={}
    for tag in TAGS:
        state,t=client.get("tags/byName/"+quote(tag,safe="")+"?lang=English")
        info={"tag_http":state}
        if state in {"http401","http403","http429"}:
            outcomes[tag]={**info,"status":"provider_denied_or_rate_limited"};break
        if not exact_tag(t,tag):
            outcomes[tag]={**info,"status":"tag_not_exact_or_unavailable"};continue
        # SongApiController.GetList binds FromQuery(Name="tagId[]"), not tagId.
        params={"tagId[]":t["id"],"songTypes":"Original","childTags":"false","start":0,"maxResults":CAP,"getTotalCount":"false","sort":"TagUsageCount","fields":"Tags","lang":"English"}
        state,body=client.get("songs?"+urlencode(params));info["songs_http"]=state
        if state in {"http401","http403","http429"}:
            outcomes[tag]={**info,"status":"provider_denied_or_rate_limited"};break
        src=(body or {}).get("items")
        if not isinstance(src,list) or len(src)>CAP:
            outcomes[tag]={**info,"status":"invalid_or_unavailable"};continue
        ids=Counter(r.get("id") for r in src if isinstance(r,dict) and positive_id(r.get("id")))
        good=[hit for r in src if isinstance(r,dict) and positive_id(r.get("id")) and ids[r["id"]]==1 and (hit:=parse_song(r,t))]
        reasons=Counter(rejection_reason(r,t) if isinstance(r,dict) else "not_object" for r in src)
        rows+=good;outcomes[tag]={**info,"status":"observed","returned":len(src),"accepted":len(good),"tag_id":t["id"],"validation":dict(reasons)}
    result={"schema":1,"source":"vocadb","scope":"direct_native_genre_candidates_not_mb_apple_or_playback","license":"CC BY","license_url":DOC,
            "observed_at":int(time.time()),"summary":{"routes_requested":len(TAGS),"routes_observed":sum(r["status"]=="observed" for r in outcomes.values()),"native_recordings":len({r["native_id"] for r in rows}),"native_genre_pairs":len(rows),"outcomes":outcomes},"rows":rows}
    return result
def import_vocadb(db,report):
    from aria_source_index import require
    require(report.get("schema")==1 and report.get("source")=="vocadb" and report.get("license_url")==DOC and report.get("scope")=="direct_native_genre_candidates_not_mb_apple_or_playback","invalid VocaDB evidence scope")
    db.execute('''CREATE TABLE IF NOT EXISTS native_source_genre(source TEXT NOT NULL,kind TEXT NOT NULL,native_id TEXT NOT NULL,tag TEXT NOT NULL,title TEXT NOT NULL,credit TEXT NOT NULL,duration_seconds INTEGER,tag_id TEXT NOT NULL,tag_count INTEGER NOT NULL,source_url TEXT NOT NULL,license_url TEXT NOT NULL,PRIMARY KEY(source,kind,native_id,tag)) WITHOUT ROWID''')
    require(len(report["rows"])<=CAP*len(TAGS),"VocaDB row cap")
    for r in report["rows"]:
        require(r["source"]=="vocadb" and r["kind"]=="recording" and r["scope"]=="direct_source_genre_tag" and re.fullmatch(r"[1-9][0-9]*",r["native_id"]) and re.fullmatch(r"[1-9][0-9]*",r["tag_id"]) and r["tag"] in TAGS and safe_text(r["title"],240) and safe_text(r["credit"],480) and type(r["tag_count"]) is int and r["tag_count"]>0 and r["source_url"]=="https://vocadb.net/S/"+r["native_id"] and r["license_url"]==DOC,"invalid VocaDB row scope")
        db.execute("INSERT INTO native_source_genre VALUES(?,?,?,?,?,?,?,?,?,?,?)",tuple(r[k] for k in ("source","kind","native_id","tag","title","credit","duration_seconds","tag_id","tag_count","source_url","license_url")))
    return db.execute("SELECT COUNT(*) FROM native_source_genre").fetchone()[0]
def main():
    p=argparse.ArgumentParser();p.add_argument("--cache",type=Path,required=True);p.add_argument("--output",type=Path,required=True);a=p.parse_args()
    r=run(PublicMetadata(a.cache));a.output.write_text(json.dumps(r,ensure_ascii=False,indent=2)+"\n")
    print("ARIA_VOCADB_ADAPTER",json.dumps(r["summary"],sort_keys=True))
if __name__=="__main__":main()
