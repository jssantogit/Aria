#!/usr/bin/env python3
"""Bounded public Spotify metadata observation, no account or media.

Use the exact reviewed upstream public client interface, with a restrictive
transport: no cookies, no proxies, no redirects, no retry after denial,
no media hosts, no raw payload/token output. An unavailable public surface
is reported as unavailable; never switch to an authenticated session.
"""
import collections
import json
import logging
import os
import re
import time
import unicodedata
from pathlib import Path
from urllib.parse import urlsplit

import httpx
from spotify_scraper import SpotifyClient

logging.disable(logging.CRITICAL)
_ID = re.compile(r"[A-Za-z0-9]{22}")
_EMBED = re.compile(r"/embed/(artist|album|track)/[A-Za-z0-9]{22}")
_LIMIT = 40
_MAX_BODY = 2_097_152
CORPUS = ("NewJeans", "ILLIT", "Caligula's Horse", "Ella Fitzgerald")

class StopProbe(BaseException):
    """Terminal stop, deliberately not caught by optional library fallbacks."""

def fold(s):
    return " ".join("".join(c for c in unicodedata.normalize("NFKD",s).casefold()
                             if not unicodedata.combining(c)).split())

def typed(item,kind):
    return bool(item and _ID.fullmatch(item.id or "") and item.uri==f"spotify:{kind}:{item.id}")

class PublicMetadataTransport:
    def __init__(self):
        self.client=httpx.Client(timeout=12,follow_redirects=False,trust_env=False,
                                 headers={"User-Agent":"AriaCatalogMetadataProbe/1.0"})
        self.status=collections.Counter();self.calls=0;self.last=0.0

    def get(self,url,*,headers=None):
        u=urlsplit(url)
        allowed=(u.hostname=="open.spotify.com" and _EMBED.fullmatch(u.path) and not u.query) or (
            u.hostname=="api-partner.spotify.com" and u.path=="/pathfinder/v1/query")
        if u.scheme!="https" or u.username or u.password or u.port or u.fragment or not allowed:
            raise StopProbe("unsupported_public_route")
        if self.calls>=_LIMIT:
            raise StopProbe("bounded_request_limit")
        headers=dict(headers or {})
        if any(k.lower() in {"cookie","proxy-authorization"} for k in headers):
            raise StopProbe("personal_session_header")
        if u.hostname=="open.spotify.com" and any(k.lower()=="authorization" for k in headers):
            raise StopProbe("credential_on_public_document")
        self.client.cookies.clear()
        delay=1.0-(time.monotonic()-self.last)
        if delay>0:time.sleep(delay)
        self.calls+=1;self.last=time.monotonic()
        with self.client.stream("GET",url,headers=headers) as res:
            self.status[str(res.status_code)]+=1
            if res.status_code in (401,403,429):
                raise StopProbe(f"http_{res.status_code}")
            if 300<=res.status_code<400:
                raise StopProbe("redirect")
            media=res.headers.get("content-type","").lower()
            if res.status_code==200 and not any(t in media for t in ("json","text/html")):
                raise StopProbe("non_metadata_content")
            chunks=[];length=0
            for chunk in res.iter_bytes():
                length+=len(chunk)
                if length>_MAX_BODY:raise StopProbe("response_limit")
                chunks.append(chunk)
            # iter_bytes yields already-decoded content. Do not apply the
            # origin compression headers to the reconstructed model again.
            decoded_headers={k:v for k,v in res.headers.items()
                             if k.lower() not in {"content-encoding","content-length","transfer-encoding"}}
            return httpx.Response(res.status_code,headers=decoded_headers,content=b"".join(chunks),request=res.request)

    def close(self):self.client.close()

def main():
    report={"schema":1,"scope":"public_metadata_only","personal_session":False,
            "market":"not_claimed","raw_payload_retained":False,"cases":[]}
    transport=PublicMetadataTransport()
    try:
        with SpotifyClient(transport=transport,cookies=None,locale="pt-BR") as client:
            for i,query in enumerate(CORPUS,1):
                row={"case":i,"search_response":False,"artists":0,"albums":0,"tracks":0,
                     "exact_artist_candidates":0,"artist_details":0,"discography_rows":0,
                     "album_details":0,"complete_albums":0,"credited_track_rows":0,"duration_rows":0}
                report["cases"].append(row)
                try:
                    data=client.search(query,types=("artist","album","track"),limit=10)
                    artists=[x for x in data.artists if typed(x,"artist")]
                    albums=[x for x in data.albums if typed(x,"album")]
                    tracks=[x for x in data.tracks if typed(x,"track")]
                    row.update(search_response=True,artists=len(artists),albums=len(albums),tracks=len(tracks))
                    exact=[x for x in artists if fold(x.name)==fold(query)]
                    row["exact_artist_candidates"]=len(exact)
                    for artist in exact[:1]:
                        detail=client.get_artist(artist.id)
                        if not typed(detail,"artist") or detail.id!=artist.id:continue
                        row["artist_details"]+=1
                        releases=client.get_discography(artist.id,max_releases=10)
                        releases=[x for x in releases if typed(x,"album")]
                        row["discography_rows"]+=len(releases)
                        # One exact release detail only, no audio/rendering methods.
                        for release in releases[:1]:
                            album=client.get_album(release.id)
                            if not typed(album,"album") or album.id!=release.id:continue
                            row["album_details"]+=1
                            if album.total_tracks is not None and album.total_tracks==len(album.tracks) and album.tracks:
                                row["complete_albums"]+=1
                            row["credited_track_rows"]+=sum(typed(t,"track") and any(
                                typed(a,"artist") and a.id==artist.id for a in t.artists) for t in album.tracks)
                            row["duration_rows"]+=sum(t.duration_ms>0 for t in album.tracks)
                except Exception as e:
                    # Class only, not error body, URL, token, or identity.
                    row["failure"]=type(e).__name__
                    if isinstance(e,httpx.HTTPError):break
    except StopProbe as e:
        report["terminal"]=str(e)
    except Exception as e:
        report["terminal"]=type(e).__name__
    finally:
        transport.close()
        report["requests"]=transport.calls
        report["statuses"]=dict(transport.status)
        out=Path(os.environ.get("ARIA_SPOTIFY_ANON_REPORT","spotify-anon-observation.json"))
        out.write_text(json.dumps(report,indent=2,sort_keys=True))
        print("ARIA_SPOTIFY_ANON",json.dumps(report,sort_keys=True))
    # A successful metadata response is not a claim that the whole catalog
    # or regional availability is validated. No live response is inconclusive.
    if not any(row["search_response"] for row in report["cases"]):
        raise SystemExit("No current anonymous search response verified")

if __name__=="__main__":main()
