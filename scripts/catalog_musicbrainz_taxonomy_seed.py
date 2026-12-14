#!/usr/bin/env python3
"""Acquire a complete, untrusted MusicBrainz genre seed for snapshot verification."""
import argparse
import json
import math
import time
import urllib.error
import urllib.request
from pathlib import Path
from uuid import UUID

PAGE_SIZE=100
MAX_GENRES=10000
URL="https://musicbrainz.org/ws/2/genre/all?fmt=json&limit=100&offset="
HEADERS={"User-Agent":"Aria-Index/1.0 (https://github.com/jssantogit/Aria)"}
MAX_RESPONSE_BYTES=1024*1024

def parse_seed(records):
    if not isinstance(records,list) or not 0<len(records)<=MAX_GENRES:
        raise ValueError("invalid taxonomy seed size")
    names={}
    gids=set()
    for row in records:
        if not isinstance(row,dict):
            raise ValueError("invalid taxonomy seed record")
        name=row.get("name")
        gid=row.get("id")
        if not isinstance(name,str) or not name or name!=name.strip() or any(ord(c)<32 for c in name):
            raise ValueError("invalid taxonomy seed name")
        if not isinstance(gid,str):
            raise ValueError("invalid taxonomy seed identity")
        parsed=UUID(gid)
        if parsed.int==0 or str(parsed)!=gid:
            raise ValueError("noncanonical taxonomy seed identity")
        key=name.lower()
        if key in names or gid in gids:
            raise ValueError("duplicate taxonomy seed identity")
        names[key]=(name,gid)
        gids.add(gid)
    return names

def request_page(offset, opener=urllib.request.urlopen, sleep=time.sleep):
    request=urllib.request.Request(URL+str(offset),headers=HEADERS)
    for attempt in range(6):
        try:
            with opener(request,timeout=30) as response:
                raw=response.read(MAX_RESPONSE_BYTES+1)
                if len(raw)>MAX_RESPONSE_BYTES:
                    raise ValueError("oversized taxonomy page")
                return json.loads(raw)
        except urllib.error.HTTPError as exc:
            if exc.code not in (429,503) or attempt==5:
                raise
            try:
                delay=float(exc.headers.get("Retry-After"))
                if not math.isfinite(delay) or delay<0:
                    raise ValueError("invalid retry delay")
                # Honor long upstream cooldowns by aborting, not retrying early.
                if delay>60:
                    raise RuntimeError("MusicBrainz retry delay exceeds bounded request budget")
                delay=max(2.2,delay)
            except (TypeError,ValueError):
                delay=min(30.0,2.5*(2**attempt))
            sleep(delay)
    raise RuntimeError("unreachable retry state")

def acquire(page=request_page,sleep=time.sleep):
    rows=[]
    expected=None
    for offset in range(0,MAX_GENRES,PAGE_SIZE):
        payload=page(offset)
        if not isinstance(payload,dict):
            raise ValueError("invalid taxonomy page")
        count=payload.get("genre-count")
        genres=payload.get("genres")
        page_offset=payload.get("genre-offset")
        if type(count) is not int or not 0<count<=MAX_GENRES or type(page_offset) is not int or page_offset!=offset:
            raise ValueError("invalid taxonomy pagination")
        if expected is None:
            expected=count
        if expected!=count or not isinstance(genres,list) or len(genres)!=min(PAGE_SIZE,count-offset):
            raise ValueError("inconsistent taxonomy pagination")
        rows.extend(genres)
        if len(rows)==expected:
            parse_seed(rows)
            return [{"name":r["name"],"id":r["id"]} for r in rows]
        sleep(2.2)
    raise ValueError("incomplete taxonomy seed")

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output",type=Path,required=True)
    args=parser.parse_args()
    if args.output.exists():
        raise ValueError("taxonomy seed output must be new")
    rows=acquire()
    with args.output.open("x",encoding="utf-8") as out:
        json.dump(rows,out,ensure_ascii=False,allow_nan=False)
        out.write("\n")
    print(f"MB_TAXONOMY_SEED genres={len(rows)} unverified=true",flush=True)

if __name__=="__main__":
    main()
