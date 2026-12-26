#!/usr/bin/env python3
"""Signed MusicBrainz artist JSON metadata dump, exact UUID + free tag evidence."""
import argparse,collections,json,tarfile,unicodedata
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,require
TARGETS={"progressive death metal","raw black metal","technical death metal","djent","progressive metal","v-pop","t-pop","clube da esquina","música caipira","frevo de bloco","frevo de rua","frevo elétrico","frevo-canção","xaxado","celtic folk","drone ambient","p-pop","reggae fusion","soleá","space music","traditional gospel","youth crew"}
def norm(x):return " ".join(unicodedata.normalize("NFKC",x).casefold().split())
def scan(stream):
    seen=0;rows=[];summary=collections.Counter()
    for line in stream:
        seen+=1;a=json.loads(line);tags=a.get("tags",[])
        for t in tags:
            tag=norm(t["name"])
            if tag not in TARGETS:continue
            count=t.get("count");require(type(count) is int,"tag count")
            if not count:continue
            mid=str(UUID(a["id"]));rows.append(dict(route=tag,kind="artist",mbid=mid,votes=count,source="musicbrainz_signed_artist_json_tag"))
            summary[(tag,"positive" if count>0 else "negative")]+=1
    require(seen>2_000_000,"artist JSON snapshot incomplete")
    return seen,rows,{k:dict(positive=summary[k,"positive"],negative=summary[k,"negative"]) for k in sorted(TARGETS)}
def main():
    p=argparse.ArgumentParser();p.add_argument("--archive",type=Path,required=True);p.add_argument("--snapshot",required=True);p.add_argument("--out",type=Path,required=True);a=p.parse_args()
    require(a.snapshot=="20261226-001001","source snapshot")
    a.out.mkdir(parents=True,exist_ok=True)
    found=0
    with tarfile.open(a.archive,"r|xz") as archive:
        for member in archive:
            if member.name.removeprefix("./")=="mbdump/artist":
                require(member.isreg(),"artist member type");found+=1
                stream=archive.extractfile(member);seen,rows,counts=scan(stream)
    require(found==1,"artist dump member missing or duplicated")
    claims=a.out/"artist-tag-evidence.json";claims.write_text(json.dumps(rows,sort_keys=True,ensure_ascii=False)+"\n")
    report=dict(scope="signed_artist_json_community_tags_candidate_not_promoted",snapshot=a.snapshot,archive_sha256=digest(a.archive),evidence_sha256=digest(claims),artists_scanned=seen,counts=counts,attribution="MusicBrainz supplementary data CC BY-NC-SA 3.0")
    (a.out/"report.json").write_text(json.dumps(report,sort_keys=True,ensure_ascii=False)+"\n")
    print("ARIA_METAL_ARTIST_JSON "+json.dumps(report,sort_keys=True,ensure_ascii=False),flush=True)
if __name__=="__main__":main()
