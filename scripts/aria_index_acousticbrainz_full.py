#!/usr/bin/env python3
"""Roll up the official CC0 AcousticBrainz high-level archive without audio.
Model labels remain explicitly probabilistic; no canonical genre is granted."""
import argparse,collections,hashlib,heapq,itertools,json,sqlite3,sys
from pathlib import Path
from aria_source_index import require,digest,read
from aria_index_acoustic_sources import ab_scan
SCHEMA="""
CREATE TABLE ab_model_rollup(mbid BLOB PRIMARY KEY,ordinals TEXT NOT NULL,usable INTEGER NOT NULL,missing_version INTEGER NOT NULL,models TEXT NOT NULL,versions TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE ab_model_version(sha256 TEXT PRIMARY KEY,metadata TEXT NOT NULL) WITHOUT ROWID;
"""
def compact(v):return json.dumps(v,sort_keys=True,separators=(",",":"))
def add_score(models,model,label,n,total,lo,hi):
    entries=models.setdefault(model,{})
    if label in entries:
        old=entries[label];old[0]+=n;old[1]+=total;old[2]=min(old[2],lo);old[3]=max(old[3],hi)
    else:entries[label]=[n,total,lo,hi]
def add_version(db,versions,version):
    meta=json.loads(version)
    if not meta:return 1
    h=hashlib.sha256(version.encode()).hexdigest()
    db.execute("INSERT OR IGNORE INTO ab_model_version VALUES(?,?)",(h,version))
    versions[h]=versions.get(h,0)+1
    return 0
def rollup_archive(source,out):
    out.executescript(SCHEMA)
    rows=source.execute("SELECT mbid,ordinal,models,version FROM ab_model_evidence ORDER BY mbid,ordinal")
    for mbid,group in itertools.groupby(rows,key=lambda r:r[0]):
        ordinals=[];usable=missing=0;models={};versions={}
        for _,ordinal,raw,version in group:
            ordinals.append(ordinal);data=json.loads(raw);usable+=bool(data);missing+=add_version(out,versions,version)
            for model,obs in data.items():
                p=int(round(obs["p"]*1000000))
                add_score(models,model,obs["label"],1,p,p,p)
        out.execute("INSERT INTO ab_model_rollup VALUES(?,?,?,?,?,?)",(mbid,compact(ordinals),usable,missing,compact(models),compact(versions)))
    out.commit()
def merge_rows(rows):
    ordinals=set();usable=missing=0;models={};versions={};mbid=None
    for mbid,raw,n,miss,model_raw,ver_raw in rows:
        ids=json.loads(raw)
        require(len(set(ids))==len(ids) and not ordinals.intersection(ids),"duplicate submission ordinal across official parts")
        ordinals.update(ids);usable+=n;missing+=miss
        for model,entries in json.loads(model_raw).items():
            for label,(count,total,lo,hi) in entries.items():add_score(models,model,label,count,total,lo,hi)
        for ver,count in json.loads(ver_raw).items():versions[ver]=versions.get(ver,0)+count
    require(mbid is not None and 0<=usable<=len(ordinals) and 0<=missing<=len(ordinals) and sum(versions.values())+missing==len(ordinals),"rollup accounting")
    return mbid,compact(sorted(ordinals)),usable,missing,compact(models),compact(versions)
def stats_row(counts,row):
    _,raw,usable,missing,models,_=row
    n=len(json.loads(raw));data=json.loads(models)
    counts["distinct_recording_mbids"]+=1;counts["submissions"]+=n;counts["with_selected_models"]+=usable;counts["without_version_metadata"]+=missing
    counts["recordings_with_any_model"]+=bool(data)
    counts["recordings_with_model_disagreement"]+=any(len(v)>1 for v in data.values())
    for key,labels in data.items():
        counts["recordings:"+key]+=1
        counts["disagreement:"+key]+=len(labels)>1
def iterrows(db):
    return db.execute("SELECT mbid,ordinals,usable,missing_version,models,versions FROM ab_model_rollup ORDER BY mbid")
def write_manifest(path,scope,db,counts,extra):
    doc={"scope":scope,"license":"CC0","source_snapshot":"20220623","database_sha256":digest(db),"counts":dict(counts),**extra}
    path.write_text(compact(doc)+"\n");print("ARIA_ACOUSTICBRAINZ_ROLLUP",compact(doc["counts"]),flush=True)
def part(a):
    receipt=read(a.receipt)
    require(not a.database.exists() and not a.scratch.exists(),"output exists")
    with sqlite3.connect(a.scratch) as raw:
        raw.execute("PRAGMA journal_mode=OFF");raw.execute("PRAGMA synchronous=OFF");raw.execute("PRAGMA cache_size=-131072")
        raw_counts=ab_scan(sys.stdin.buffer,raw)
        require(raw_counts["submissions"]>0 and raw_counts["duplicate_submission_keys"]==0,"source part duplicate or empty")
        with sqlite3.connect(a.database) as out:
            out.execute("PRAGMA journal_mode=OFF");out.execute("PRAGMA synchronous=OFF")
            rollup_archive(raw,out)
            counts=collections.Counter()
            for row in iterrows(out):stats_row(counts,row)
            require(counts["submissions"]==raw_counts["submissions"] and counts["distinct_recording_mbids"]==raw_counts["distinct_recording_mbids"] and counts["with_selected_models"]==raw_counts["with_selected_models"],"part accounting")
            require(out.execute("PRAGMA quick_check").fetchone()==("ok",),"part integrity")
    a.scratch.unlink()
    write_manifest(a.manifest,"acousticbrainz_cc0_model_rollup_part",a.database,counts,{"archive":receipt,"raw_counts":raw_counts})
def combine(a):
    dbs=[];parts=[]
    require(not a.database.exists(),"output exists")
    try:
        for i in range(30):
            p=a.parts/f"part-{i}.sqlite";m=read(a.parts/f"part-{i}.json")
            require(m["scope"]=="acousticbrainz_cc0_model_rollup_part" and m["source_snapshot"]=="20220623" and m["archive"]["part"]==i and digest(p)==m["database_sha256"],"part provenance")
            dbs.append(sqlite3.connect(p.resolve().as_uri()+"?mode=ro&immutable=1",uri=True));parts.append(m)
        with sqlite3.connect(a.database) as out:
            out.execute("PRAGMA journal_mode=OFF");out.execute("PRAGMA synchronous=OFF");out.execute("PRAGMA cache_size=-262144");out.executescript(SCHEMA)
            for d in dbs:
                for h,meta in d.execute("SELECT sha256,metadata FROM ab_model_version"):
                    require(hashlib.sha256(meta.encode()).hexdigest()==h,"version identity")
                    out.execute("INSERT OR IGNORE INTO ab_model_version VALUES(?,?)",(h,meta))
            rows=heapq.merge(*(iterrows(d) for d in dbs),key=lambda r:r[0])
            counts=collections.Counter();batch=[]
            for _,group in itertools.groupby(rows,key=lambda r:r[0]):
                record=merge_rows(group);stats_row(counts,record);batch.append(record)
                if len(batch)>=10000:out.executemany("INSERT INTO ab_model_rollup VALUES(?,?,?,?,?,?)",batch);batch.clear()
                if counts["distinct_recording_mbids"]%500000==0:out.commit();print("ARIA_ACOUSTICBRAINZ_MERGE_PROGRESS",counts["distinct_recording_mbids"],flush=True)
            out.executemany("INSERT INTO ab_model_rollup VALUES(?,?,?,?,?,?)",batch);out.commit()
            require(counts["submissions"]==sum(p["counts"]["submissions"] for p in parts)==29460584,"full submission accounting")
            require(counts["distinct_recording_mbids"]==7564215,"published unique MBID accounting")
            require(counts["with_selected_models"]==sum(p["counts"]["with_selected_models"] for p in parts),"model evidence accounting")
            require(out.execute("PRAGMA quick_check").fetchone()==("ok",),"full integrity")
        write_manifest(a.manifest,"acousticbrainz_cc0_full_model_rollup_not_genre_grants",a.database,counts,{"archives":[m["archive"] for m in parts],"limitations":["Predicted labels and confidence summaries are model evidence, not verified genre assignments; agreements or disagreements preserved per model","All submission ordinals accounted for; no audio, no provider identity or playback grants","Model score sums use probability scaled by 1000000; source hashes identify original full distribution evidence"]})
    finally:
        for d in dbs:d.close()
def main():
    p=argparse.ArgumentParser();p.add_argument("--database",type=Path,required=True);p.add_argument("--manifest",type=Path,required=True);p.add_argument("--parts",type=Path);p.add_argument("--scratch",type=Path);p.add_argument("--receipt",type=Path);a=p.parse_args()
    if a.parts:combine(a)
    else:part(a)
if __name__=="__main__":main()
