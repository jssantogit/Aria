#!/usr/bin/env python3
"""Extract only explicit Discogs CC0 release-format description evidence from
the same authenticated December 2026 mirror. Native release IDs only; no
MusicBrainz merge or inference from title, artist, age, edition or remaster."""
import argparse,csv,io,json,sqlite3,sys
from pathlib import Path
from aria_discogs_kaggle_census import ChunkStream,values
from aria_discogs_native_index import optint
from aria_source_index import digest,require
SCOPE="discogs_native_explicit_format_evidence_not_cross_source_identity"
FORM_LABELS={"reissue","compilation","remix","live","remastered"}
SCHEMA="""CREATE TABLE release_format(release_id INTEGER NOT NULL,form TEXT NOT NULL,PRIMARY KEY(release_id,form)) WITHOUT ROWID;
CREATE TABLE master_evidence(release_id INTEGER PRIMARY KEY,master_id INTEGER,main_release INTEGER NOT NULL);"""
def explicit_forms(raw):
    return {value.strip().casefold() for value in values(raw) if value.strip().casefold() in FORM_LABELS}
def scan(stream,db):
    csv.field_size_limit(32*1024*1024)
    reader=csv.DictReader(stream)
    require(set(reader.fieldnames or ())>={"releases_release_id","format_descriptions_description"},"missing exact format description column")
    n=0;batch=[];masters=[]
    for row in reader:
        require(None not in row,"malformed source row")
        rid=optint(row.get("releases_release_id",""));require(rid is not None,"invalid release id")
        forms=explicit_forms(row.get("format_descriptions_description",""))
        if forms:
            master=optint(row.get("releases_release_master_id",""))
            main=int(row.get("releases_release_master_id_is_main_release","").casefold()=="true")
            batch.extend((rid,k) for k in sorted(forms));masters.append((rid,master,main))
        n+=1
        if n%20000==0:
            db.executemany("INSERT INTO release_format VALUES(?,?)",batch);db.executemany("INSERT INTO master_evidence VALUES(?,?,?)",masters);batch.clear();masters.clear()
        if n%1000000==0:
            db.commit();print("ARIA_DISCOGS_FORMAT_PROGRESS",n,flush=True)
    db.executemany("INSERT INTO release_format VALUES(?,?)",batch);db.executemany("INSERT INTO master_evidence VALUES(?,?,?)",masters);db.commit()
    return n
def main():
    p=argparse.ArgumentParser();p.add_argument("--database",type=Path,required=True);p.add_argument("--manifest",type=Path,required=True);p.add_argument("--csv-bytes",type=int,required=True);p.add_argument("--csv-sha",required=True);a=p.parse_args()
    require(not a.database.exists(),"output exists")
    def chunks():
        while data:=sys.stdin.buffer.read(1024*1024):yield data
    stream=ChunkStream(chunks())
    with sqlite3.connect(a.database) as db:
        db.executescript("PRAGMA journal_mode=OFF;PRAGMA synchronous=OFF;"+SCHEMA)
        with io.TextIOWrapper(io.BufferedReader(stream),encoding="utf-8-sig",newline="") as f:n=scan(f,db)
        require(stream.bytes==a.csv_bytes and stream.sha.hexdigest()==a.csv_sha,"mirror bytes/digest")
        require(n==19658112,"source release census")
        counts=dict(db.execute("SELECT form,count(*) FROM release_format GROUP BY form"))
        stats=dict(release_rows=n,forms=counts,distinct_releases=db.execute("SELECT count(*) FROM master_evidence").fetchone()[0])
        require(db.execute("PRAGMA quick_check").fetchone()[0]=="ok","integrity")
    proof=dict(scope=SCOPE,dataset="ofurkancoban/discogs-data-dumps-december-2026",csv_sha256=a.csv_sha,csv_bytes=a.csv_bytes,
        database_sha256=digest(a.database),counts=stats,attribution="Discogs community CC0 textual release format metadata")
    a.manifest.write_text(json.dumps(proof,sort_keys=True)+"\n")
    print("ARIA_DISCOGS_FORMAT "+json.dumps(proof,sort_keys=True),flush=True)
    print("ARIA_DISCOGS_FORMAT_MANIFEST "+digest(a.manifest),flush=True)
if __name__=="__main__":main()
