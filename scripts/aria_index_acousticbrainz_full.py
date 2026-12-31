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
CREATE TABLE ab_archive_duplicate(part INTEGER NOT NULL,mbid BLOB NOT NULL,ordinal INTEGER NOT NULL,models TEXT NOT NULL,version TEXT NOT NULL,occurrences INTEGER NOT NULL,PRIMARY KEY(part,mbid,ordinal,models,version)) WITHOUT ROWID;
CREATE TABLE ab_crosspart_quarantine(mbid BLOB NOT NULL,part INTEGER NOT NULL,ordinals TEXT NOT NULL,usable INTEGER NOT NULL,missing_version INTEGER NOT NULL,models TEXT NOT NULL,versions TEXT NOT NULL,PRIMARY KEY(mbid,part)) WITHOUT ROWID;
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
def merge_with_quarantine(out,rows,counts):
    # Previous rollups intentionally lack per-ordinal payload. Cross-part
    # collisions therefore cannot safely be disentangled. Keep each original
    # rollup in an explicitly non-consumable table; count unique ordinals once.
    indexed=list(rows);ids=set();total=0
    for part,row in indexed:
        values=json.loads(row[1]);require(len(set(values))==len(values),"duplicate ordinal within rollup")
        ids.update(values);total+=len(values)
    if total==len(ids):return merge_rows([row for _,row in indexed])
    for part,row in indexed:
        out.execute("INSERT INTO ab_crosspart_quarantine VALUES(?,?,?,?,?,?,?)",(row[0],part,*row[1:]))
    counts["crosspart_duplicate_occurrences"]+=total-len(ids)
    counts["crosspart_quarantined_recordings"]+=1
    counts["crosspart_quarantined_unique_submissions"]+=len(ids)
    counts["crosspart_quarantined_usable_observations"]+=sum(row[2] for _,row in indexed)
    return indexed[0][1][0],compact(sorted(ids)),0,len(ids),"{}","{}"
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
        raw_counts=ab_scan(sys.stdin.buffer,raw,audit_duplicates=True)
        require(raw_counts["submissions"]>0,"empty source part")
        with sqlite3.connect(a.database) as out:
            out.execute("PRAGMA journal_mode=OFF");out.execute("PRAGMA synchronous=OFF")
            rollup_archive(raw,out)
            out.executemany("INSERT INTO ab_archive_duplicate VALUES(?,?,?,?,?,?)",((receipt["part"],*row) for row in raw.execute("SELECT mbid,ordinal,models,version,occurrences FROM ab_duplicate_variant")))
            out.commit()
            counts=collections.Counter()
            for row in iterrows(out):stats_row(counts,row)
            require(counts["submissions"]==raw_counts["stored_submission_keys"] and counts["distinct_recording_mbids"]==raw_counts["distinct_recording_mbids"] and counts["with_selected_models"]==raw.execute("SELECT COUNT(*) FROM ab_model_evidence WHERE models!='{}'").fetchone()[0],"part accounting")
            require(counts["submissions"]+raw_counts.get("duplicate_submission_keys",0)==raw_counts["submissions"],"part raw accounting")
            counts["raw_submission_occurrences"]=raw_counts["submissions"]
            counts["within_part_duplicate_occurrences"]=raw_counts.get("duplicate_submission_keys",0)
            counts["within_part_conflicting_keys"]=raw_counts["duplicate_conflicting_keys"]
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
            for i,d in enumerate(dbs):
                if d.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='ab_archive_duplicate'").fetchone():
                    out.executemany("INSERT INTO ab_archive_duplicate VALUES(?,?,?,?,?,?)",d.execute("SELECT part,mbid,ordinal,models,version,occurrences FROM ab_archive_duplicate"))
                else:
                    require(parts[i]["raw_counts"].get("duplicate_submission_keys",0)==0,"legacy duplicate provenance missing")
            def indexed(i,d):
                for row in iterrows(d):yield i,row
            rows=heapq.merge(*(indexed(i,d) for i,d in enumerate(dbs)),key=lambda r:r[1][0])
            counts=collections.Counter();batch=[]
            for _,group in itertools.groupby(rows,key=lambda r:r[1][0]):
                record=merge_with_quarantine(out,group,counts);stats_row(counts,record);batch.append(record)
                if len(batch)>=10000:out.executemany("INSERT INTO ab_model_rollup VALUES(?,?,?,?,?,?)",batch);batch.clear()
                if counts["distinct_recording_mbids"]%500000==0:out.commit();print("ARIA_ACOUSTICBRAINZ_MERGE_PROGRESS",counts["distinct_recording_mbids"],flush=True)
            out.executemany("INSERT INTO ab_model_rollup VALUES(?,?,?,?,?,?)",batch);out.commit()
            counts["raw_submission_occurrences"]=sum(p["raw_counts"]["submissions"] for p in parts)
            counts["within_part_duplicate_occurrences"]=sum(p["raw_counts"].get("duplicate_submission_keys",0) for p in parts)
            counts["within_part_conflicting_keys"]=sum(p["raw_counts"].get("duplicate_conflicting_keys",0) for p in parts)
            require(counts["raw_submission_occurrences"]==29460584,"published raw submission accounting")
            require(counts["submissions"]+counts["crosspart_duplicate_occurrences"]==sum(p["counts"]["submissions"] for p in parts),"cross-part unique accounting")
            require(counts["submissions"]+counts["crosspart_duplicate_occurrences"]+counts["within_part_duplicate_occurrences"]==counts["raw_submission_occurrences"],"full unique + duplicate accounting")
            require(counts["distinct_recording_mbids"]==7564215,"published unique MBID accounting")
            require(counts["with_selected_models"]+counts["crosspart_quarantined_usable_observations"]==sum(p["counts"]["with_selected_models"] for p in parts),"model evidence accounting")
            require(out.execute("PRAGMA quick_check").fetchone()==("ok",),"full integrity")
        write_manifest(a.manifest,"acousticbrainz_cc0_full_model_rollup_not_genre_grants",a.database,counts,{"archives":[m["archive"] for m in parts],"limitations":["Predicted labels and confidence summaries are model evidence, not verified genre assignments; agreements or disagreements preserved per model","All raw occurrences and unique ordinals accounted separately; within-part conflicting variants and cross-part ambiguous rollups retained in quarantine tables, not scored; no audio, provider identity or playback grants","Model score sums use probability scaled by 1000000; source hashes identify original full distribution evidence"]})
    finally:
        for d in dbs:d.close()
def main():
    p=argparse.ArgumentParser();p.add_argument("--database",type=Path,required=True);p.add_argument("--manifest",type=Path,required=True);p.add_argument("--parts",type=Path);p.add_argument("--scratch",type=Path);p.add_argument("--receipt",type=Path);a=p.parse_args()
    if a.parts:combine(a)
    else:part(a)
if __name__=="__main__":main()
