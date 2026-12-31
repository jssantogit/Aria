"""Isolated country projection over one verified MusicBrainz core snapshot."""
import json
import os
from pathlib import Path
import re
import shutil
import tempfile
from uuid import UUID
from catalog_recording_tag_global_eligibility import tables, fields, boolean

def mbid(value):
    try:
        if isinstance(value,str) and str(UUID(value))==value and UUID(value).int:
            return value
    except ValueError:
        pass

def project(core,ids):
    wanted={v.encode("ascii") for v in ids if mbid(v)}
    recordings={}
    codes={}
    with tempfile.TemporaryDirectory(dir=core.parent) as tmp:
        tmp=Path(tmp)
        names={"recording","artist","artist_credit_name","artist_credit","iso_3166_1"}
        for name,stream in tables(core,names):
            if name=="recording":
                for raw in stream:
                    if raw.split(b"\t",2)[1] not in wanted:continue
                    row=raw.rstrip(b"\n").split(b"\t")
                    if len(row)!=9:raise ValueError("recording schema")
                    if boolean(row[8])==0:
                        rid=row[1].decode("ascii")
                        if rid in recordings:raise ValueError("duplicate recording")
                        recordings[rid]=row[3]
            elif name=="iso_3166_1":
                for raw in stream:
                    area,code=raw.rstrip(b"\n").split(b"\t")
                    code=code.decode("ascii")
                    if re.fullmatch("[A-Z]{2}",code) and code not in {"XW","XE","ZZ"}:
                        codes[area]=code if area not in codes else None
            else:
                with (tmp/name).open("wb") as out:shutil.copyfileobj(stream,out,1<<20)
            print("COUNTRY_TABLE",name,flush=True)
        needed=set(recordings.values())
        with (tmp/"artist_credit").open("rb") as stream:
            solo={r[0] for r in fields(stream,"artist_credit") if r[0] in needed and r[2]==b"1"}
        credits={}
        with (tmp/"artist_credit_name").open("rb") as stream:
            for r in fields(stream,"artist_credit_name"):
                if r[0] in solo:
                    credits[r[0]]=r[2] if r[1]==b"0" and r[0] not in credits else None
        artists={}
        needed=set(credits.values())
        with (tmp/"artist").open("rb") as stream:
            for r in fields(stream,"artist"):
                if r[0] not in needed or not codes.get(r[11]):continue
                aid=mbid(r[1].decode("ascii"))
                if aid and aid!="89ad4ac3-39f7-470e-963a-56509c546377":
                    artists[r[0]]=dict(artist=aid,country=codes[r[11]])
        return {rid:artists[credits[c]] for rid,c in recordings.items() if credits.get(c) in artists}

def main():
    path=Path(os.environ["ARIA_GENRE_SAMPLE"])
    sample=json.loads(path.read_bytes())
    ids={r["identity"]["id"] for route,pages in sample["pages"].items()
         if route.endswith("/tracks") for page in pages for r in page["rows"]
         if r.get("identity",{}).get("namespace")=="musicbrainz_recording" and mbid(r["identity"].get("id"))}
    if not 1<=len(ids)<=1000:raise ValueError("unexpected sample size")
    root=path.parent/"country-core"
    snapshot=(root/"snapshot.txt").read_text().strip()
    proofs=project(root/"mbdump.tar.bz2",ids)
    print("COUNTRY_EVIDENCE",snapshot,len(ids),len(proofs),len({v["artist"] for v in proofs.values()}),flush=True)
    Path(str(path)+".countries").write_text(json.dumps(dict(generation=sample["generation"],
        genre_pin=sample["pins"]["genre"],snapshot=snapshot,core_sha256=(root/"core.sha256").read_text().split()[0],
        scope="unsigned_artist_country_study",proofs=proofs),sort_keys=True))

if __name__=="__main__":
    main()
