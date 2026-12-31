#!/usr/bin/env python3
"""Official open metadata only: AcoustID identity links and AcousticBrainz model evidence.
No audio or fingerprint payloads, no track equivalence from approximate genre scores."""
import argparse,collections,gzip,hashlib,json,math,re,sqlite3,sys,tarfile
from pathlib import Path
from aria_source_index import guid,digest,require
AB_SCHEMA="""CREATE TABLE ab_model_evidence(mbid BLOB NOT NULL,ordinal INTEGER NOT NULL,models TEXT NOT NULL,version TEXT NOT NULL,PRIMARY KEY(mbid,ordinal)) WITHOUT ROWID;"""
AC_SCHEMA="""CREATE TABLE acoustid_track(id INTEGER PRIMARY KEY,gid BLOB,new_id INTEGER,updated TEXT);
CREATE TABLE acoustid_mbid(track_id INTEGER NOT NULL,mbid BLOB NOT NULL,submission_count INTEGER,disabled INTEGER NOT NULL,updated TEXT,PRIMARY KEY(track_id,mbid)) WITHOUT ROWID;"""
def prob(x):
    return isinstance(x,(int,float)) and not isinstance(x,bool) and math.isfinite(x) and 0<=x<=1
def ab_record(path,doc):
    # Verified tar archives can include an additional wrapping directory.
    # Only the basename is the identity; never extract paths to the filesystem.
    parts=path.removeprefix("./").split("/")
    require(not path.startswith("/") and all(p not in ("",".","..") for p in parts),"unsafe AcousticBrainz member path")
    hit=re.fullmatch(r"([0-9a-f-]{36})-([0-9]+)\.json",parts[-1])
    require(hit is not None and guid(hit[1]) is not None and len(hit[2])<10,"unexpected AcousticBrainz member "+repr(path[:200]))
    models={}
    require(doc is None or isinstance(doc,dict),"AcousticBrainz document schema")
    doc=doc or {}
    high=doc.get("highlevel") or {}
    require(isinstance(high,dict),"highlevel schema")
    for key,row in high.items():
        if not (key.startswith(("genre_","mood_")) or key in {"danceability","timbre","tonal_atonal","voice_instrumental","ismir04_rhythm"}):continue
        if not isinstance(row,dict):continue
        v=row.get("value");p=row.get("probability")
        if not isinstance(v,str) or not v or len(v)>100 or not prob(p):continue
        distribution=row.get("all",{})
        d={k:round(a,6) for k,a in distribution.items() if isinstance(k,str) and len(k)<=100 and prob(a)} if isinstance(distribution,dict) else {}
        models[key]={"label":v,"p":round(p,6),"all":d}
    metadata=doc.get("metadata")
    version=(metadata.get("version") or {}) if isinstance(metadata,dict) else {}
    return guid(hit[1]),int(hit[2]),json.dumps(models,sort_keys=True,separators=(",",":")),json.dumps(version,sort_keys=True,separators=(",",":"))
AB_DUP_SCHEMA="""CREATE TABLE ab_duplicate_variant(mbid BLOB NOT NULL,ordinal INTEGER NOT NULL,models TEXT NOT NULL,version TEXT NOT NULL,occurrences INTEGER NOT NULL,PRIMARY KEY(mbid,ordinal,models,version)) WITHOUT ROWID;"""
def ab_scan(stream,db,audit_duplicates=False):
    db.executescript(AB_SCHEMA)
    if audit_duplicates:db.executescript(AB_DUP_SCHEMA)
    counts=collections.Counter(duplicate_submission_keys=0);batch=[];notices=collections.Counter()
    def note(reason,member):
        counts[reason]+=1
        if notices[reason]<5:print("ARIA_ACOUSTIC_ARCHIVE_MEMBER",reason,repr(member.name[:200]),member.size,repr(member.type),flush=True)
        notices[reason]+=1
    def flush():
        if not batch:return
        if audit_duplicates:
            # Keep each distinct typed payload and its multiplicity. The original
            # observation stays intact until all conflicting variants are known.
            for row in batch:
                if db.execute("INSERT OR IGNORE INTO ab_model_evidence VALUES(?,?,?,?)",row).rowcount:continue
                counts["duplicate_submission_keys"]+=1
                original=db.execute("SELECT mbid,ordinal,models,version FROM ab_model_evidence WHERE mbid=? AND ordinal=?",row[:2]).fetchone()
                db.execute("INSERT OR IGNORE INTO ab_duplicate_variant VALUES(?,?,?,?,1)",original)
                db.execute("INSERT INTO ab_duplicate_variant VALUES(?,?,?,?,1) ON CONFLICT(mbid,ordinal,models,version) DO UPDATE SET occurrences=occurrences+1",row)
        else:
            before=db.total_changes
            db.executemany("INSERT OR IGNORE INTO ab_model_evidence VALUES(?,?,?,?)",batch)
            counts["duplicate_submission_keys"]+=len(batch)-(db.total_changes-before)
        batch.clear();db.commit()
    with tarfile.open(fileobj=stream,mode="r|") as tar:
        for m in tar:
            if m.isdir():continue
            counts["non_directory_members"]+=1
            # Some published archives include ancillary files or empty analysis
            # records. Identify only canonical recording+ordinal basenames.
            basename=m.name.rsplit("/",1)[-1]
            hit=re.fullmatch(r"([0-9a-f-]{36})-([0-9]+)\.json",basename)
            if hit is None or guid(hit[1]) is None or len(hit[2])>=10:
                note("ancillary_or_unrecognized_members",m);continue
            if not counts["submissions"]:print("ARIA_ACOUSTIC_ARCHIVE_FIRST_MEMBER",m.name,flush=True)
            if not m.isfile():
                note("non_regular_submission_members",m);doc=None
            elif m.size==0:
                note("empty_submission_members",m);doc=None
            elif m.size>16*1024*1024:
                note("oversized_submission_members",m);doc=None
            else:
                f=tar.extractfile(m);require(f is not None,"missing metadata")
                try:doc=json.load(f)
                except (ValueError,UnicodeError):
                    note("invalid_json_submission_members",m);doc=None
                if doc is not None and not isinstance(doc,dict):
                    note("invalid_document_submission_members",m);doc=None
                if isinstance(doc,dict) and doc.get("highlevel") is not None and not isinstance(doc["highlevel"],dict):
                    note("invalid_highlevel_submission_members",m);doc=dict(doc,highlevel=None)
            # Keep the identity and ordinal even if the analysis is absent;
            # these rows provide no model evidence, and are counted explicitly.
            row=ab_record(m.name,doc)
            counts["submissions"]+=1
            data=json.loads(row[2]);counts["with_selected_models"]+=bool(data)
            counts["without_selected_models"]+=not bool(data)
            counts["without_version_metadata"]+=not bool(json.loads(row[3]))
            for key in data:counts["model:"+key]+=1
            batch.append(row)
            if len(batch)>=5000:flush()
    flush()
    if audit_duplicates:
        duplicate_keys=db.execute("SELECT COUNT(*) FROM (SELECT mbid,ordinal FROM ab_duplicate_variant GROUP BY mbid,ordinal)").fetchone()[0]
        conflicting=db.execute("SELECT COUNT(*) FROM (SELECT mbid,ordinal FROM ab_duplicate_variant GROUP BY mbid,ordinal HAVING COUNT(*)>1)").fetchone()[0]
        occurrences=db.execute("SELECT COALESCE(SUM(occurrences),0) FROM ab_duplicate_variant").fetchone()[0]
        require(occurrences-duplicate_keys==counts["duplicate_submission_keys"],"duplicate variant accounting")
        counts.update(duplicate_distinct_keys=duplicate_keys,duplicate_conflicting_keys=conflicting,duplicate_identical_only_keys=duplicate_keys-conflicting,duplicate_variant_occurrences=occurrences)
        # Never choose the first model result when the same source key disagrees.
        db.execute("UPDATE ab_model_evidence SET models='{}',version='{}' WHERE (mbid,ordinal) IN (SELECT mbid,ordinal FROM ab_duplicate_variant GROUP BY mbid,ordinal HAVING COUNT(*)>1)")
        db.commit()
    counts["stored_submission_keys"]=db.execute("SELECT COUNT(*) FROM ab_model_evidence").fetchone()[0]
    counts["distinct_recording_mbids"]=db.execute("SELECT COUNT(DISTINCT mbid) FROM ab_model_evidence").fetchone()[0]
    require(counts["stored_submission_keys"]+counts["duplicate_submission_keys"]==counts["submissions"],"submission accounting")
    print("ARIA_ACOUSTIC_ARCHIVE_ACCOUNTING",json.dumps(dict(counts),sort_keys=True),flush=True)
    return dict(counts)
def pos(v):
    return v if isinstance(v,int) and not isinstance(v,bool) and 0<v<=2**63-1 else None
def ac_scan(file,db,kind):
    n=0;batch=[]
    with gzip.open(file,"rt",encoding="utf-8") as f:
        for line in f:
            require(len(line)<=65536,"AcoustID metadata row too large")
            row=json.loads(line)
            if kind=="track":
                id=pos(row.get("id"));g=guid(row.get("gid"));require(id is not None and g is not None,"AcoustID track ID")
                rec=(id,g,pos(row.get("new_id")),row.get("updated") or row.get("created"))
                sql="INSERT INTO acoustid_track VALUES(?,?,?,?) ON CONFLICT(id) DO UPDATE SET gid=excluded.gid,new_id=excluded.new_id,updated=excluded.updated WHERE excluded.updated>=acoustid_track.updated"
            else:
                id=pos(row.get("track_id"));m=guid(row.get("mbid"));disabled=row.get("disabled");require(id is not None and m is not None and disabled in (None,False,True,0,1),"AcoustID MBID link")
                rec=(id,m,pos(row.get("submission_count")),int(bool(disabled)),row.get("updated") or row.get("created"))
                sql="INSERT INTO acoustid_mbid VALUES(?,?,?,?,?) ON CONFLICT(track_id,mbid) DO UPDATE SET submission_count=excluded.submission_count,disabled=excluded.disabled,updated=excluded.updated WHERE excluded.updated>=acoustid_mbid.updated"
            require(isinstance(rec[-1],str) and len(rec[-1])<=80,"AcoustID update timestamp")
            batch.append(rec);n+=1
            if len(batch)>=5000:db.executemany(sql,batch);batch.clear()
    if batch:db.executemany(sql,batch)
    db.commit();return n
def main():
    p=argparse.ArgumentParser()
    p.add_argument("--kind",choices=("acousticbrainz","acoustid"),required=True)
    p.add_argument("--database",type=Path,required=True);p.add_argument("--manifest",type=Path,required=True)
    p.add_argument("--source-receipt",type=Path,required=True)
    p.add_argument("--track",type=Path);p.add_argument("--mapping",type=Path)
    p.add_argument("--mb",type=Path);p.add_argument("--mb-manifest",type=Path)
    a=p.parse_args();require(not a.database.exists(),"output exists")
    receipt=json.loads(a.source_receipt.read_text())
    with sqlite3.connect(a.database) as db:
        if a.kind=="acousticbrainz":
            counts=ab_scan(sys.stdin.buffer,db)
            require(counts["submissions"]==100000 and counts["with_selected_models"]>0,"incomplete sample")
            source_table="ab_model_evidence"
        else:
            db.executescript(AC_SCHEMA)
            counts={"track_update_rows":ac_scan(a.track,db,"track"),"mapping_update_rows":ac_scan(a.mapping,db,"map")}
            counts.update({"distinct_mbids":db.execute("SELECT COUNT(DISTINCT mbid) FROM acoustid_mbid WHERE disabled=0").fetchone()[0],"disabled_links":db.execute("SELECT COUNT(*) FROM acoustid_mbid WHERE disabled=1").fetchone()[0],"merged_track_updates":db.execute("SELECT COUNT(*) FROM acoustid_track WHERE new_id IS NOT NULL").fetchone()[0],"partial_track_ids_with_multiple_mbids":db.execute("SELECT COUNT(*) FROM (SELECT track_id FROM acoustid_mbid WHERE disabled=0 GROUP BY track_id HAVING COUNT(*)>1)").fetchone()[0]})
            require(counts["mapping_update_rows"]>0,"empty mapping export")
            source_table="acoustid_mbid"
        if a.mb:
            m=json.loads(a.mb_manifest.read_text())
            require(m["scope"]=="global_musicbrainz_unified_candidate_not_production" and digest(a.mb)==m["database_sha256"],"MB provenance")
            db.execute("ATTACH DATABASE ? AS mb",(a.mb.resolve().as_uri()+"?mode=ro&immutable=1",))
            counts["distinct_mbids_in_global_snapshot"]=db.execute("SELECT COUNT(DISTINCT s.mbid) FROM "+source_table+" s JOIN mb.disc_recording r ON r.mbid=s.mbid"+(" WHERE s.disabled=0" if a.kind=="acoustid" else "")).fetchone()[0]
        require(db.execute("PRAGMA main.quick_check").fetchone()==("ok",),"source integrity")
    doc={"scope":a.kind+"_open_metadata_pilot_not_recording_or_genre_grants","source":receipt,"counts":counts,"database_sha256":digest(a.database),"license":"CC0 for AcousticBrainz and AcoustID–MB mappings; AcoustID track redirects retained as separate attribution-bearing CC BY-SA data","limitations":["AcousticBrainz model outputs are probabilistic descriptor evidence, not human genre labels; multiple submission ordinals are retained","AcoustID pilot is a one-day update sample, not current full cluster state or unique musical recordings; disabled/merged/ambiguous identities are never recording grants","No audio or fingerprint content"]}
    a.manifest.write_text(json.dumps(doc,sort_keys=True)+"\n");print("ARIA_ACOUSTIC_SOURCE_PILOT",json.dumps(counts,sort_keys=True),flush=True)
if __name__=="__main__":main()
