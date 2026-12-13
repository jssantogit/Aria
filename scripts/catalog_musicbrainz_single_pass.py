#!/usr/bin/env python3
"""Single streaming pass per input for the reusable workspace projection.

Archive order is not a contract. Only dependency-blocked tables are spooled
to private temporary files, with a shared hard byte ceiling. No raw table
is persisted in the finished workspace.
"""
from contextlib import ExitStack
from pathlib import Path
import tempfile
import time
from uuid import UUID

from catalog_recording_tag_global_eligibility import (
    CORE,INSERTS,fields,ident,boolean,projected,tables,
)
from catalog_recording_tag_taxonomy_capacity import copy_name,read_genre_table

DEFAULT_SPOOL_LIMIT=4*1024**3
CHUNK=1024*1024

def spool(stack,stream,scratch,used,limit):
    out=stack.enter_context(tempfile.TemporaryFile(dir=scratch))
    while True:
        block=stream.read(CHUNK)
        if not block:
            break
        used+=len(block)
        if used>limit:
            raise ValueError("deferred archive table spool exceeds byte budget")
        out.write(block)
    out.seek(0)
    return out,used

def report(name,scanned,kept,started):
    print(f"MB_FAST_IMPORT table={name} scanned={scanned} projected={kept} seconds={time.perf_counter()-started:.3f}",flush=True)

def load_taxonomy_single_pass(db,derived,names,scratch,spool_limit=DEFAULT_SPOOL_LIMIT):
    if type(spool_limit) is not int or spool_limit<0:
        raise ValueError("invalid spool budget")
    tag_ids=set()
    candidates=set()
    ready=False
    deferred=None
    used=0
    def load_recording_tags(stream):
        started=time.perf_counter()
        batch=[]
        scanned=kept=0
        for p in fields(stream,"recording_tag"):
            scanned+=1
            tag_id=ident(p[1])
            if tag_id not in tag_ids:
                continue
            recording=ident(p[0])
            candidates.add(recording)
            batch.append((recording,tag_id,int(p[2])))
            kept+=1
            if len(batch)>=20000:
                db.executemany(INSERTS["recording_tag"],batch)
                batch.clear()
        db.executemany(INSERTS["recording_tag"],batch)
        db.commit()
        report("recording_tag",scanned,kept,started)
    with ExitStack() as stack:
        for name,stream in tables(derived,{"tag","recording_tag"}):
            if name=="tag":
                started=time.perf_counter()
                scanned=0
                for p in fields(stream,name):
                    scanned+=1
                    label=copy_name(p[1]) if b"\\" in p[1] else p[1].decode("utf-8")
                    if label not in names:
                        continue
                    tag_id=ident(p[0])
                    db.execute(INSERTS[name],(tag_id,label))
                    tag_ids.add(tag_id)
                db.commit()
                ready=True
                report(name,scanned,len(tag_ids),started)
                if deferred is not None:
                    load_recording_tags(deferred)
                    deferred.close()
                    deferred=None
            elif ready:
                load_recording_tags(stream)
            else:
                deferred,used=spool(stack,stream,scratch,used,spool_limit)
    print(f"MB_FAST_IMPORT archive=derived passes=1 deferred_bytes={used}",flush=True)
    return candidates

def load_core_single_pass(db,core,candidates,scratch,spool_limit=DEFAULT_SPOOL_LIMIT,
                          include_recording_identity=True,expected_taxonomy=None):
    if type(spool_limit) is not int or spool_limit<0:
        raise ValueError("invalid spool budget")
    if include_recording_identity:
        db.execute("CREATE TABLE recording_identity(id INTEGER PRIMARY KEY,gid TEXT NOT NULL UNIQUE)")
    credits=set()
    ready=False
    deferred={}
    used=0
    def load_recordings(stream):
        started=time.perf_counter()
        scanned=kept=0
        recordings=[]
        identities=[]
        def flush():
            db.executemany(INSERTS["recording"],recordings)
            if include_recording_identity:
                db.executemany("INSERT INTO recording_identity VALUES (?,?)",identities)
            recordings.clear()
            identities.clear()
        for p in fields(stream,"recording"):
            scanned+=1
            rid=ident(p[0])
            if rid not in candidates:
                continue
            credit=ident(p[3])
            recordings.append((rid,credit,boolean(p[8])))
            if include_recording_identity:
                gid=p[1].decode("ascii")
                try:
                    parsed=UUID(gid)
                except ValueError:
                    raise ValueError("invalid recording identity in core projection") from None
                if parsed.int==0 or str(parsed)!=gid:
                    raise ValueError("noncanonical recording identity in core projection")
                identities.append((rid,gid))
            credits.add(credit)
            kept+=1
            if len(recordings)>=20000:
                flush()
        flush()
        db.commit()
        report("recording",scanned,kept,started)
    def load_other(name,stream):
        started=time.perf_counter()
        batch=[]
        scanned=kept=0
        for p in fields(stream,name):
            scanned+=1
            row=projected(name,p,candidates,credits)
            if row is None:
                continue
            kept+=1
            batch.append(row)
            if len(batch)>=20000:
                db.executemany(INSERTS[name],batch)
                batch.clear()
        db.executemany(INSERTS[name],batch)
        db.commit()
        report(name,scanned,kept,started)
    wanted=CORE if expected_taxonomy is None else CORE|{"genre"}
    with ExitStack() as stack:
        for name,stream in tables(core,wanted):
            if name=="genre":
                actual=read_genre_table(stream,include_ids=True)
                if actual!=expected_taxonomy:
                    missing=len(actual.keys()-expected_taxonomy.keys())
                    extra=len(expected_taxonomy.keys()-actual.keys())
                    changed=sum(actual[k]!=expected_taxonomy[k] for k in actual.keys()&expected_taxonomy.keys())
                    raise ValueError(f"taxonomy seed differs from verified snapshot: missing={missing} extra={extra} changed={changed}")
                print(f"MB_FAST_TAXONOMY seed_verified genres={len(actual)}",flush=True)
            elif name=="recording":
                load_recordings(stream)
                ready=True
                for deferred_name,handle in deferred.items():
                    load_other(deferred_name,handle)
                    handle.close()
                deferred.clear()
            elif name in ("artist_credit","artist_credit_name") and not ready:
                handle,used=spool(stack,stream,scratch,used,spool_limit)
                deferred[name]=handle
            else:
                load_other(name,stream)
    print(f"MB_FAST_IMPORT archive=core passes=1 deferred_bytes={used}",flush=True)
