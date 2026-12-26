#!/usr/bin/env python3
"""Bounded Apple/Bandcamp factual metadata overlap audit against full native sources.
No source rows, music, artist profiles, or candidate mappings are exported."""
import argparse,collections,hashlib,json,re,sqlite3,sys,unicodedata
from pathlib import Path
from urllib.parse import urlsplit
from aria_fairygaze_apple_audit_v2 import REPO,REV,FIELDS,norm,duration_ms,check,require,hash_file

SCHEMA="""
CREATE TABLE sample_variant(source TEXT NOT NULL,native_key TEXT NOT NULL,credit TEXT NOT NULL,title TEXT NOT NULL,title_fold TEXT NOT NULL,duration INTEGER NOT NULL,album TEXT NOT NULL,track_claim TEXT NOT NULL,hits INTEGER NOT NULL,PRIMARY KEY(source,native_key,credit,title,duration,album,track_claim)) WITHOUT ROWID;
CREATE TABLE mb_match(credit TEXT NOT NULL,title TEXT NOT NULL,recording INTEGER NOT NULL,duration INTEGER,PRIMARY KEY(credit,title,recording)) WITHOUT ROWID;
CREATE TABLE dc_match(credit TEXT NOT NULL,title_fold TEXT NOT NULL,artist_id INTEGER NOT NULL,min_duration INTEGER,max_duration INTEGER,PRIMARY KEY(credit,title_fold,artist_id)) WITHOUT ROWID;
"""
UPSERT="""INSERT INTO sample_variant VALUES(?,?,?,?,?,?,?,?,1)
 ON CONFLICT(source,native_key,credit,title,duration,album,track_claim) DO UPDATE SET hits=sample_variant.hits+1"""
def fold(s):
    return " ".join(re.sub(r"[^\w]+"," ",unicodedata.normalize("NFKC",s).casefold()).split())
def hash_text(s):return hashlib.sha256(s.encode()).hexdigest()
def bandcamp_url(v):
    if not isinstance(v,str) or len(v)>4096 or any(ord(c)<32 or ord(c)==127 for c in v):return None
    try:
        p=urlsplit(v);host=p.hostname or ""
        if p.scheme not in ("http","https") or not re.fullmatch(r"[a-z0-9][a-z0-9-]*\.bandcamp\.com",host) or p.username or p.password or p.port is not None or p.fragment:return None
        parts=p.path.strip("/").split("/")
        if len(parts)!=2 or parts[0] not in ("track","album") or not parts[1] or len(parts[1])>250:return None
        if not re.fullmatch(r"[A-Za-z0-9._~%\-]+",parts[1]) or parts[1] in (".",".."):return None
        return parts[0],host,parts[1]
    except ValueError:return None
def bandcamp_claim(raw):
    if not isinstance(raw,str) or not raw:return ""
    if re.fullmatch(r"[1-9][0-9]{0,18}",raw):return raw
    return "" # nonnumeric/unverified claim not treated as native ID
def parse(row,source):
    if row.get("source")!=source:return None,"wrong_source"
    require(source=="bandcamp","unsupported research source")
    track=bandcamp_url(row.get("track_url"));release=bandcamp_url(row.get("release_url"))
    if not track or track[0]!="track":return None,"unscoped_or_nontrack_url"
    if release and release[1]!=track[1]:return None,"different_release_host"
    credit=norm(row.get("artist_name"));title=norm(row.get("title"));album=norm(row.get("album"))
    if not credit or not title:return None,"missing_title_or_credit"
    dur=duration_ms(row.get("duration")) or -1
    key=hash_text("/".join(track));claim=bandcamp_claim(row.get("track_id"))
    return (source,key,credit,title,fold(title),dur,album,claim),"valid" if dur>0 else "valid_without_duration"
def parse_apple(row):
    parsed,status=check(row)
    if parsed is None:return None,status
    track,release,(credit,title),dur,store=parsed
    return ("applemusic",track,credit,title,fold(title),dur,release,track),"valid"
def parsed_row(row,source):
    return parse_apple(row) if source=="applemusic" else parse(row,source)
def batched(db,sql,iterator):
    batch=[]
    for row in iterator:
        batch.append(row)
        if len(batch)>=20000:db.executemany(sql,batch);batch.clear()
    db.executemany(sql,batch)
def count(db,q,args=()):return db.execute(q,args).fetchone()[0]
def read(p):return json.loads(p.read_text())
def fetch_source(a,db,source):
    from huggingface_hub import HfApi,hf_hub_download
    import pyarrow.parquet as pq
    api=HfApi(token=False);info=api.dataset_info(REPO,revision=REV,token=False)
    require(info.sha==REV,"unexpected revision")
    files=list(api.list_repo_tree(REPO,path_in_repo=source,recursive=False,revision=REV,repo_type="dataset",token=False))
    parts=sorted((x for x in files if re.fullmatch(re.escape(source)+r"/part-\d{12}\.parquet",x.path)),key=lambda x:x.path)
    mf=next(x for x in files if x.path==source+"/manifest.json")
    require(0<mf.size<=4096 and len(parts)>=16,"manifest bounds")
    def fetch(item):
        p=Path(hf_hub_download(REPO,item.path,repo_type="dataset",revision=REV,token=False,cache_dir=str(a.cache),etag_timeout=30))
        require(p.stat().st_size==item.size,"declared bytes mismatch")
        h=hash_file(p);lfs=getattr(item,"lfs",None)
        if lfs and getattr(lfs,"sha256",None):require(h==lfs.sha256,"LFS hash mismatch")
        return p,h
    pm,mh=fetch(mf);manifest=read(pm)
    require(manifest["source"]==source and manifest["parts"]==len(parts) and manifest["schema_version"]==1,"manifest scope")
    expected={"applemusic":103788427,"bandcamp":49258701}
    require(manifest["rows"]==expected[source],"manifest rows changed")
    selection=[parts[i*(len(parts)-1)//15] for i in range(16)]
    require(all(0<x.size<=64*2**20 for x in selection) and sum(x.size for x in selection)<=512*2**20,"sample compressed byte cap")
    stats=collections.Counter();receipts=[]
    for item in selection:
        p,h=fetch(item);pf=pq.ParquetFile(p);require(set(FIELDS)<=set(pf.schema_arrow.names),"wrong parquet schema")
        traversed=0
        def observations():
            nonlocal traversed
            for batch in pf.iter_batches(batch_size=16384,columns=FIELDS):
                indexes={k:batch.schema.get_field_index(k) for k in FIELDS}
                for i in range((-traversed)%8,batch.num_rows,8):
                    raw={k:batch.column(j)[i].as_py() for k,j in indexes.items()}
                    row,status=parsed_row(raw,source);stats["sample_rows"]+=1;stats[status]+=1
                    if row is not None:
                        stats["numeric_track_claim"]+=bool(row[-1])
                        yield row
                traversed+=batch.num_rows
        batched(db,UPSERT,observations());db.commit()
        require(traversed==pf.metadata.num_rows and traversed>0,"parquet row accounting")
        receipts.append({"path":item.path,"bytes":item.size,"sha256":h,"rows":traversed})
        print("FAIRYGAZE_FULL_BASELINE_PART",source,item.path,traversed,flush=True)
    require(stats["sample_rows"]>0 and stats["valid"]+stats["valid_without_duration"]>0 and stats["wrong_source"]==0,"unusable sample")
    return {"manifest":manifest,"source_manifest_sha256":mh,"parts":receipts,"sample_step":8,"counts":dict(stats)}

def candidate_tables(db):
    db.executescript("""
    CREATE TEMP TABLE sample_key(credit TEXT NOT NULL,title TEXT NOT NULL,title_fold TEXT NOT NULL,PRIMARY KEY(credit,title)) WITHOUT ROWID;
    INSERT OR IGNORE INTO sample_key SELECT credit,title,title_fold FROM sample_variant;
    CREATE TEMP TABLE mb_credit_map(credit_id INTEGER PRIMARY KEY,credit TEXT NOT NULL);
    CREATE TEMP TABLE dc_artist_map(artist_id INTEGER PRIMARY KEY,credit TEXT NOT NULL);
    """)
    keys=set(db.execute("SELECT credit,title FROM sample_key"));credits={k[0] for k in keys}
    folded_keys=set(db.execute("SELECT DISTINCT credit,title_fold FROM sample_key"))
    batched(db,"INSERT INTO mb_credit_map VALUES(?,?)",((id,k) for id,name in db.execute("SELECT id,name FROM mb.disc_credit") if (k:=norm(name)) in credits))
    source=db.execute("""SELECT sc.credit,r.title,r.id,r.duration_ms FROM mb_credit_map sc
                JOIN mb.disc_recording r ON r.credit_id=sc.credit_id WHERE r.is_video=0""")
    def mb_rows():
        for c,t,id,d in source:
            k=norm(t)
            if (c,k) in keys:yield c,k,id,d
    batched(db,"INSERT OR IGNORE INTO mb_match VALUES(?,?,?,?)",mb_rows())
    db.commit();print("FAIRYGAZE_MB_MATCH_ROWS",count(db,"SELECT COUNT(*) FROM mb_match"),flush=True)
    batched(db,"INSERT INTO dc_artist_map VALUES(?,?)",((id,k) for id,name in db.execute("SELECT id,name FROM dc.dc_artist WHERE name IS NOT NULL") if (k:=norm(name)) in credits))
    rows=db.execute("""SELECT a.credit,c.title_key,c.artist_id,c.min_duration,c.max_duration FROM dc_artist_map a
                      JOIN dc.dc_candidate c ON c.artist_id=a.artist_id""")
    batched(db,"INSERT OR IGNORE INTO dc_match VALUES(?,?,?,?,?)",((c,t,id,lo,hi) for c,t,id,lo,hi in rows if (c,t) in folded_keys))
    db.commit();print("FAIRYGAZE_DC_MATCH_ROWS",count(db,"SELECT COUNT(*) FROM dc_match"),flush=True)
    db.executescript("""
    CREATE TEMP TABLE stable_sample AS SELECT s.* FROM sample_variant s JOIN (
      SELECT source,native_key FROM sample_variant GROUP BY source,native_key HAVING COUNT(*)=1
    ) ids USING(source,native_key);
    CREATE UNIQUE INDEX stable_sample_key ON stable_sample(source,native_key);
    CREATE TEMP TABLE mb_overlap AS
    SELECT s.source,s.native_key,COUNT(m.recording) title_hits,
      SUM(CASE WHEN s.duration>0 AND m.duration>0 AND ABS(s.duration-m.duration)<=2000 THEN 1 ELSE 0 END) duration_hits,
      MIN(CASE WHEN s.duration>0 AND m.duration>0 AND ABS(s.duration-m.duration)<=2000 THEN m.recording ELSE NULL END) candidate
    FROM stable_sample s LEFT JOIN mb_match m ON m.credit=s.credit AND m.title=s.title GROUP BY s.source,s.native_key;
    CREATE UNIQUE INDEX mb_overlap_key ON mb_overlap(source,native_key);
    CREATE TEMP TABLE dc_overlap AS
    SELECT s.source,s.native_key,COUNT(d.artist_id) title_hits,
      SUM(CASE WHEN s.duration>0 AND d.min_duration>0 AND d.max_duration>0 AND d.max_duration-d.min_duration<=2 AND ABS(s.duration-d.min_duration*1000)<=2000 THEN 1 ELSE 0 END) duration_hits
    FROM stable_sample s LEFT JOIN dc_match d ON d.credit=s.credit AND d.title_fold=s.title_fold GROUP BY s.source,s.native_key;
    CREATE UNIQUE INDEX dc_overlap_key ON dc_overlap(source,native_key);
    CREATE TEMP TABLE direct_apple AS SELECT DISTINCT h.apple_id,r.id recording FROM mb.recording_provider_hint h JOIN mb.disc_recording r ON r.mbid=h.mbid
      UNION SELECT v.apple_id,r.id FROM mb.verified_provider v JOIN mb.disc_recording r ON r.mbid=v.mbid WHERE v.kind='recording';
    CREATE INDEX direct_apple_key ON direct_apple(apple_id,recording);
    """)
def source_summary(db,source):
    q={
        "native_keys_in_sample":"SELECT COUNT(DISTINCT native_key) FROM sample_variant WHERE source=?",
        "keys_with_conflicting_metadata":"SELECT COUNT(*) FROM (SELECT native_key FROM sample_variant WHERE source=? GROUP BY native_key HAVING COUNT(*)>1)",
        "stable_unique_native_keys":"SELECT COUNT(*) FROM stable_sample WHERE source=?",
        "stable_missing_duration":"SELECT COUNT(*) FROM stable_sample WHERE source=? AND duration<=0",
        "mb_credit_title_hits":"SELECT COUNT(*) FROM mb_overlap WHERE source=? AND title_hits>0",
        "mb_unique_credit_title_duration_candidate":"SELECT COUNT(*) FROM mb_overlap WHERE source=? AND duration_hits=1",
        "mb_ambiguous_duration_candidates":"SELECT COUNT(*) FROM mb_overlap WHERE source=? AND duration_hits>1",
        "mb_title_hits_without_duration_match":"SELECT COUNT(*) FROM mb_overlap WHERE source=? AND title_hits>0 AND duration_hits=0",
        "dc_name_title_hits":"SELECT COUNT(*) FROM dc_overlap WHERE source=? AND title_hits>0",
        "dc_unique_name_title_duration_candidate":"SELECT COUNT(*) FROM dc_overlap WHERE source=? AND duration_hits=1",
        "both_title_candidates":"SELECT COUNT(*) FROM mb_overlap m JOIN dc_overlap d USING(source,native_key) WHERE m.source=? AND m.title_hits>0 AND d.title_hits>0",
        "no_exact_title_credit_candidate_either":"SELECT COUNT(*) FROM mb_overlap m JOIN dc_overlap d USING(source,native_key) WHERE m.source=? AND m.title_hits=0 AND d.title_hits=0",
        "duration_eligible_no_title_candidate_either":"SELECT COUNT(*) FROM mb_overlap m JOIN dc_overlap d USING(source,native_key) JOIN stable_sample s USING(source,native_key) WHERE m.source=? AND m.title_hits=0 AND d.title_hits=0 AND s.duration>0",
        "distinct_mb_recording_candidates":"SELECT COUNT(DISTINCT candidate) FROM mb_overlap WHERE source=? AND duration_hits=1"
    }
    stats={k:count(db,v,(source,)) for k,v in q.items()}
    if source=="applemusic":
        stats["prior_direct_apple_id_keys"]=count(db,"SELECT COUNT(DISTINCT s.native_key) FROM stable_sample s JOIN direct_apple d ON d.apple_id=s.native_key WHERE s.source='applemusic'")
        stats["prior_direct_id_and_metadata_candidate_agreement"]=count(db,"SELECT COUNT(DISTINCT m.native_key) FROM mb_overlap m JOIN direct_apple d ON d.apple_id=m.native_key AND d.recording=m.candidate WHERE m.source='applemusic' AND m.duration_hits=1")
    return stats
def main():
    p=argparse.ArgumentParser()
    for key in ("mb","mb-manifest","dc","dc-manifest","cache","scratch","output"):p.add_argument("--"+key,type=Path,required=True)
    a=p.parse_args();m=read(a.mb_manifest);d=read(a.dc_manifest)
    require(m["scope"]=="global_musicbrainz_unified_candidate_not_production" and hash_file(a.mb)==m["database_sha256"],"MusicBrainz provenance")
    require(d["scope"]=="discogs_native_cc0_source_candidate_not_recording_identity" and hash_file(a.dc)==d["database_sha256"] and d["base_database_sha256"]==m["expanded_sha256"],"Discogs provenance")
    require(not a.scratch.exists(),"scratch exists")
    with sqlite3.connect(a.scratch) as db:
        db.execute("PRAGMA journal_mode=OFF");db.execute("PRAGMA synchronous=OFF");db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-262144")
        db.execute("ATTACH DATABASE ? AS mb",(a.mb.resolve().as_uri()+"?mode=ro&immutable=1",))
        db.execute("ATTACH DATABASE ? AS dc",(a.dc.resolve().as_uri()+"?mode=ro&immutable=1",));db.executescript(SCHEMA)
        sources={src:fetch_source(a,db,src) for src in ("applemusic","bandcamp")}
        candidate_tables(db)
        for src in sources:sources[src]["overlap"]=source_summary(db,src)
        common=count(db,"SELECT COUNT(*) FROM (SELECT DISTINCT candidate FROM mb_overlap WHERE source='applemusic' AND duration_hits=1 INTERSECT SELECT DISTINCT candidate FROM mb_overlap WHERE source='bandcamp' AND duration_hits=1)")
    doc={"scope":"fairygaze_bounded_full_baseline_overlap_research_only","revision":REV,"musicbrainz_database_sha256":m["database_sha256"],"discogs_database_sha256":d["database_sha256"],"sources":sources,"sample_shared_mb_candidates":common,"limitations":["Selected partitions and systematic sample are not population-random; no extrapolation to all rows","Names and titles plus duration nominate candidates only; no lack-of-match is proof of novelty; no cross-provider identity grant","Bandcamp track key is hash of typed public Bandcamp track URL, not verified numeric track identity; custom domains excluded","Only aggregate counts and source-file receipts exported; no audio, no provider URLs or source rows, no production import"]}
    a.output.write_text(json.dumps(doc,sort_keys=True)+"\n")
    print("FAIRYGAZE_FULL_BASELINE_OVERLAP",json.dumps({k:v["overlap"] for k,v in sources.items()},sort_keys=True),flush=True)
    a.scratch.unlink()
if __name__=="__main__":main()
