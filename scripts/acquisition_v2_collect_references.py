"""Read-only, bounded public catalog snapshots for Acquisition V2 calibration."""
import json
import time
from pathlib import Path
from urllib.parse import urlencode
from urllib.request import Request, build_opener, HTTPRedirectHandler
from urllib.error import HTTPError, URLError
from acquisition_v2_reference_preflight import CASES, preflight, norm

MAX_BYTES = 1_048_576
class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None

def fetch(url):
    req = Request(url, headers={"User-Agent": "AriaReferenceCalibration/1.0 (https://github.com/jssantogit/Aria)",
                                "Accept": "application/json"})
    with build_opener(NoRedirect()).open(req, timeout=15) as response:
        raw = response.read(MAX_BYTES+1)
    if len(raw)>MAX_BYTES:
        raise ValueError("oversized response")
    result=json.loads(raw)
    if not isinstance(result,dict):
        raise ValueError("invalid root")
    return result

def fetch_catalog(url):
    # A single bounded retry for temporary upstream failures, not for 404 or
    # invalid data. No automatic switching to a different release.
    try:
        return fetch(url)
    except HTTPError as exc:
        if exc.code not in (429, 500, 502, 503, 504):
            raise
        delay = exc.headers.get("Retry-After", "") if exc.headers else ""
        if delay and (not delay.isdigit() or int(delay)>10):
            raise
        time.sleep(max(2, int(delay) if delay else 2))
        return fetch(url)

def error_kind(exc):
    if isinstance(exc, HTTPError):
        return f"HTTP_{exc.code}"
    return type(exc).__name__

def credit(row):
    return "".join(x["name"]+x.get("joinphrase","") for x in row["artist-credit"])

def seconds(ms):
    if type(ms) is not int or not 15000<=ms<=7200000:
        raise ValueError("invalid duration")
    return (ms+500)//1000

def musicbrainz(raw, expected):
    if raw["id"] != expected or raw.get("status") != "Official":
        raise ValueError("wrong release")
    media=raw["media"]
    if len(media)!=1 or media[0]["position"]!=1:
        raise ValueError("unexpected media")
    tracks=media[0]["tracks"]
    if media[0]["track-count"]!=len(tracks) or media[0].get("track-offset",0)!=0:
        raise ValueError("incomplete medium")
    return {"release": raw["id"], "group": raw["release-group"]["id"],
            "title": raw["title"], "date": raw.get("date"), "barcode":raw.get("barcode"),
            "tracks":[{"disc":1,"position":x["position"],"track":x["id"],
                       "recording":x["recording"]["id"],"title":x["title"],
                       "artist":credit(x),"seconds":seconds(x["length"])} for x in tracks]}

def itunes(raw, ident, country="US"):
    if country not in {"US", "JP", "KR", "TW"} or type(ident) is not int or ident <= 0:
        raise ValueError("invalid storefront or collection")
    rows=raw["results"]
    if raw["resultCount"]!=len(rows):
        raise ValueError("incomplete lookup")
    albums=[x for x in rows if x.get("wrapperType")=="collection" and x.get("collectionId")==ident]
    songs=[x for x in rows if x.get("wrapperType")=="track" and x.get("kind")=="song"]
    if len(albums)!=1 or len(songs)+1!=len(rows):
        raise ValueError("unexpected lookup entities")
    album=albums[0]
    if len(songs)!=album["trackCount"] or any(x["collectionId"]!=ident or x["trackCount"]!=len(songs) or x["discCount"]!=1 for x in songs):
        raise ValueError("incomplete or mixed edition")
    if any(type(x.get("trackId")) is not int or x["trackId"]<=0 or
           type(x.get("discNumber")) is not int or x["discNumber"]!=1 or
           type(x.get("trackNumber")) is not int or x["trackNumber"]<=0 for x in songs):
        raise ValueError("invalid track identity or position")
    if len({x["trackId"] for x in songs})!=len(songs) or sorted(
            x["trackNumber"] for x in songs)!=list(range(1,len(songs)+1)):
        raise ValueError("duplicate track or incomplete positions")
    tracks=[{"disc":x["discNumber"],"position":x["trackNumber"],
             "track_key":str(x["trackId"]),"title":x["trackName"],
             "artist":x["artistName"],"seconds":seconds(x["trackTimeMillis"])} for x in songs]
    tracks.sort(key=lambda x:(x["disc"],x["position"]))
    return {"release_key":f"itunes:{country}:{ident}","title":album["collectionName"],
            "date":album.get("releaseDate"),"tracks":tracks}

def exo_store_candidates(raw):
    """Bounded exact artist/title/size discovery. Never mint a crosswalk."""
    rows = raw["results"]
    if not isinstance(rows,list) or len(rows)>25 or raw["resultCount"]!=len(rows):
        raise ValueError("invalid search result")
    candidates = set()
    for row in rows:
        if not isinstance(row,dict):
            raise ValueError("invalid collection")
        if (row.get("wrapperType")!="collection" or
            row.get("collectionType")!="Album" or norm(row.get("artistName"))!="exo" or
            type(row.get("trackCount")) is not int or row["trackCount"]!=15):
            continue
        title=norm(row.get("collectionName"))
        if not title.startswith("love shot"):
            continue
        ident=row.get("collectionId")
        if type(ident) is int and ident>0:
            candidates.add(ident)
    return sorted(candidates)


def discover_exo_storefronts(output):
    # Public metadata only. Three storefront searches, at most one lookup
    # per storefront, no retry and no automatic edition substitution.
    summary={}
    for country in ("JP","KR","TW"):
        report={"authorizes_probe":False}
        summary[country]=report
        try:
            query=urlencode({"term":"EXO Love Shot","entity":"album","country":country,"limit":25})
            ids=exo_store_candidates(fetch("https://itunes.apple.com/search?"+query))
            report["candidate_ids"]=ids
            if len(ids)!=1:
                report["status"]="NO_UNIQUE_COMPLETE_CANDIDATE"
                continue
            ident=ids[0]
            query=urlencode({"id":ident,"entity":"song","country":country,"limit":200})
            source=itunes(fetch("https://itunes.apple.com/lookup?"+query),ident,country)
            report["track_count"]=len(source["tracks"])
            report["status"]="UNVERIFIED_SOURCE_CANDIDATE" if len(source["tracks"])==15 else "INCOMPLETE_EDITION"
            (output/("exo_love_shot-itunes-"+country+".json")).write_text(
                json.dumps(source,ensure_ascii=False,indent=2),encoding="utf-8")
        except (HTTPError, URLError, TimeoutError, ValueError, KeyError, TypeError) as exc:
            report["error"]=error_kind(exc)
        finally:
            time.sleep(1.1)
    return summary


def collect(output):
    output.mkdir(parents=True,exist_ok=True)
    summary={}
    for name, spec in CASES.items():
        report={"authorizes_probe":False}
        summary[name]=report
        mb=None
        try:
            query=urlencode({"inc":"recordings+artist-credits+release-groups","fmt":"json"})
            mb=musicbrainz(fetch_catalog("https://musicbrainz.org/ws/2/release/"+spec["release"]+"?"+query),spec["release"])
            (output/(name+"-musicbrainz.json")).write_text(json.dumps(mb,ensure_ascii=False,indent=2),encoding="utf-8")
            report["musicbrainz_tracks"]=len(mb["tracks"])
        except (HTTPError, URLError, TimeoutError, ValueError, KeyError, TypeError) as exc:
            report["musicbrainz_error"]=error_kind(exc)
        time.sleep(1.1)
        ident=int(spec["source_candidate"].rsplit(":",1)[1]) if spec["source_candidate"] else 1446231540
        try:
            source=itunes(fetch_catalog("https://itunes.apple.com/lookup?"+urlencode({"id":ident,"entity":"song","country":"US","limit":200})),ident)
            (output/(name+"-itunes.json")).write_text(json.dumps(source,ensure_ascii=False,indent=2),encoding="utf-8")
            report["itunes_tracks"]=len(source["tracks"])
            report["preflight"]=preflight(name,mb,source) if mb else "NO_CANONICAL_SNAPSHOT"
            if mb:
                report["album_title_exact"] = mb["title"].casefold() == source["title"].casefold()
                report["album_date_exact"] = (mb.get("date") or "") == (source.get("date") or "")[:10]
                report["duration_matches"] = sum(a["seconds"] == b["seconds"] for a,b in zip(mb["tracks"],source["tracks"]))
        except (HTTPError, URLError, TimeoutError, ValueError, KeyError, TypeError) as exc:
            report["itunes_error"]=error_kind(exc)
        time.sleep(1.1)
    summary["exo_storefront_discovery"]=discover_exo_storefronts(output)
    (output/"summary.json").write_text(json.dumps(summary,ensure_ascii=False,indent=2),encoding="utf-8")
    print(json.dumps(summary,ensure_ascii=False,indent=2))

if __name__=="__main__":
    collect(Path("reference-snapshots"))
