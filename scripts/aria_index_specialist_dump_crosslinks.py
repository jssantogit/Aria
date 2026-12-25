#!/usr/bin/env python3
"""Bulk specialist identity edges from a verified MusicBrainz core snapshot.

Only existing non-ended equivalence URL relationships are used. The external
sites are never fetched. No recording genre, playback, artwork or access grant
is inferred. Output is an unsigned research sidecar, not production.
"""
import argparse
import gzip
import hashlib
import json
import os
import sqlite3
import tempfile
from array import array
from bisect import bisect_left
from collections import Counter, defaultdict
from pathlib import Path
from urllib.parse import urlsplit
from uuid import UUID

from catalog_recording_tag_global_eligibility import tables, ident, boolean
from aria_index_specialist_registry import validate_registry, source_id
from aria_index_specialist_metadata_pilot import specialist_id

# Official CreateTables.sql; validate widths instead of silently guessing new schemas.
REL = {"l_artist_url":("artist",2,3),"l_recording_url":("recording",2,3),
       "l_release_url":("release",2,3),"l_release_group_url":("release_group",2,3),
       "l_url_work":("work",3,2)}
WIDTH = {"url":5,"link":11,"link_type":16,
         **{r:9 for r in REL},"artist":19,"recording":9,"release":14,"release_group":8,"work":7}
ENTITIES = set(t[0] for t in REL.values())
BATCH=20000
SPECIALIZED_TYPES={"discogs":"discogs","vgmdb":"vgmdb"}
DB_SCHEMA="""
CREATE TABLE url(id INTEGER PRIMARY KEY, source TEXT NOT NULL, hash TEXT NOT NULL, exact_id TEXT);
CREATE TABLE lt(id INTEGER PRIMARY KEY, kind TEXT NOT NULL, entity TEXT NOT NULL);
CREATE TABLE link(id INTEGER PRIMARY KEY, type INTEGER NOT NULL);
CREATE TABLE rel(entity TEXT NOT NULL, native INTEGER NOT NULL, url INTEGER NOT NULL, link INTEGER NOT NULL);
CREATE TABLE identity(entity TEXT NOT NULL, native INTEGER NOT NULL, mbid TEXT NOT NULL,
 PRIMARY KEY(entity,native)) WITHOUT ROWID;
"""


def rows(stream, table):
    for n,line in enumerate(stream,1):
        p=line.rstrip(b"\n").split(b"\t")
        if len(p)!=WIDTH[table]:
            raise ValueError(f"schema width mismatch {table} row={n}: expected {WIDTH[table]}, got {len(p)}")
        yield p


def canonical_uuid(raw):
    value=raw.decode("ascii")
    uid=UUID(value)
    if uid.int==0 or str(uid)!=value: raise ValueError("invalid MBID")
    return value


def hosts_for(registry):
    by_host=defaultdict(list)
    for s in validate_registry(registry):
        # Illustrative demo records do not represent real catalogue facts.
        if s["id"]=="vietnam_culture_demo":continue
        p=urlsplit(s["home"])
        home_host=p.hostname.removeprefix("www.")
        # Subpath-owned sites such as atwiki and institutional archives are
        # only matched under their explicit source prefix.
        root=p.path.rstrip("/")
        for host in {home_host,*s.get("hosts",[])}:
            by_host[host].append((s, root if host==home_host else ""))
    return by_host


def classify_url(raw, by_host):
    try:
        value=raw.decode("utf-8")
        parts=urlsplit(value)
        if (parts.scheme not in {"http","https"} or parts.username or parts.password or parts.port or
                any(ord(c)<32 or ord(c)==127 for c in value) or len(value)>4096):
            return None
        host=(parts.hostname or "").removeprefix("www.")
        candidates=[]
        for s, root in by_host.get(host,[]):
            if root and not (parts.path==root or parts.path.startswith(root+"/")):
                continue
            if parts.path.rstrip("/") in {"", root} and not parts.query and not parts.fragment:
                continue
            exact=source_id(s,value) if s.get("pilot")=="wave1" else specialist_id(s["id"],value)
            # Known source IDs must parse exactly; nonmatching URLs may be other
            # entity types, so keep a link hash only, never infer an external ID.
            candidates.append((s["id"],hashlib.sha256(raw).hexdigest(),exact))
        return candidates[0] if len(candidates)==1 else None
    except (ValueError,UnicodeError,TypeError):
        return None


def load_relationships(db,core,by_host):
    for table,stream in tables(core,{"url","link_type","link",*REL}):
        batch=[]
        if table=="url":
            sql="INSERT INTO url VALUES (?,?,?,?)"
        elif table=="link_type":
            sql="INSERT INTO lt VALUES (?,?,?)"
        elif table=="link":
            sql="INSERT INTO link VALUES (?,?)"
        else:
            sql="INSERT INTO rel VALUES (?,?,?,?)"
        for p in rows(stream,table):
            if table=="url":
                hit=classify_url(p[2],by_host)
                item=(ident(p[0]),*hit) if hit else None
            elif table=="link_type":
                # Require entity pair, equivalence relation, nondeprecated.
                kind=p[6].decode("utf-8").lower()
                sides={p[4].decode("ascii"),p[5].decode("ascii")}
                entity=next(iter(sides-{"url"}),None)
                item=(ident(p[0]),kind,entity) if "url" in sides and len(sides)==2 and entity in ENTITIES and (
                    kind=="other databases" or kind in SPECIALIZED_TYPES) and boolean(p[12])==0 else None
            elif table=="link":
                item=(ident(p[0]),ident(p[1])) if boolean(p[10])==0 else None
            else:
                entity,i,j=REL[table]
                item=(entity,ident(p[i]),ident(p[j]),ident(p[1]))
            if item is not None:
                batch.append(item)
                if len(batch)==BATCH:
                    db.executemany(sql,batch);batch.clear()
        if batch: db.executemany(sql,batch)
        db.commit()
        print("SPECIALIST_DUMP_PROJECT",table,flush=True)
    if not db.execute("SELECT count(*) FROM lt WHERE kind='other databases'").fetchone()[0]:
        raise ValueError("no recognized equivalence relation types in snapshot")


def select_edges(db, registry):
    # Materialize only exact entity types scoped by the registry and relation.
    db.execute("""CREATE TABLE selected AS SELECT DISTINCT r.entity,r.native,u.source,u.hash,u.exact_id,t.kind
      FROM rel r JOIN url u ON r.url=u.id JOIN link l ON r.link=l.id JOIN lt t ON l.type=t.id
      WHERE r.entity=t.entity AND (t.kind='other databases' OR
      (t.kind='discogs' AND u.source='discogs') OR (t.kind='vgmdb' AND u.source='vgmdb'))""")
    db.execute("CREATE TABLE scopes(source TEXT,entity TEXT,PRIMARY KEY(source,entity)) WITHOUT ROWID")
    allow=[(s["id"],e) for s in registry["sources"] for e in s["scope"] if e in ENTITIES]
    db.executemany("INSERT INTO scopes VALUES (?,?)",allow)
    db.execute("DELETE FROM selected WHERE NOT EXISTS (SELECT 1 FROM scopes WHERE scopes.source=selected.source AND scopes.entity=selected.entity)")
    # No two MB entities may be merged by the same URL or exact source ID.
    # Remove conflicts entirely from candidate edge output, keep counts.
    db.execute("CREATE INDEX selected_url ON selected(entity,source,hash)")
    db.execute("CREATE INDEX selected_ext ON selected(entity,source,exact_id)")
    db.execute("CREATE TABLE bad_url AS SELECT entity,source,hash FROM selected GROUP BY entity,source,hash HAVING count(DISTINCT native)>1")
    db.execute("CREATE TABLE bad_ext AS SELECT entity,source,exact_id FROM selected WHERE exact_id IS NOT NULL GROUP BY entity,source,exact_id HAVING count(DISTINCT native)>1")
    db.execute("CREATE UNIQUE INDEX bad_url_key ON bad_url(entity,source,hash)")
    db.execute("CREATE UNIQUE INDEX bad_ext_key ON bad_ext(entity,source,exact_id)")
    pre=db.execute("SELECT count(*) FROM selected").fetchone()[0]
    db.execute("""DELETE FROM selected WHERE EXISTS (SELECT 1 FROM bad_url b WHERE b.entity=selected.entity AND b.source=selected.source AND b.hash=selected.hash)
                OR EXISTS (SELECT 1 FROM bad_ext b WHERE b.entity=selected.entity AND b.source=selected.source AND b.exact_id=selected.exact_id)""")
    count=db.execute("SELECT count(*) FROM selected").fetchone()[0]
    # Census is not a sample: retain all qualifying edges on disk, and log
    # scope counts before the second pass so a later failure is diagnosable.
    print("SPECIALIST_DUMP_SELECTED", json.dumps({
        "total": count, "conflicts": pre-count,
        "by_source_entity": [
            [source, entity, n] for source, entity, n in db.execute(
                "SELECT source,entity,count(*) FROM selected GROUP BY source,entity ORDER BY source,entity")
        ]
    }, sort_keys=True), flush=True)
    db.execute("CREATE INDEX selected_entity ON selected(entity,native)")
    db.commit()
    return pre-count,count


def load_identities(db,core):
    for table,stream in tables(core,ENTITIES):
        # Store only one entity's sorted integer keys, eight bytes each.
        # Avoid Python sets of millions of boxed IDs for every entity type.
        wanted=array("Q", (r[0] for r in db.execute(
            "SELECT DISTINCT native FROM selected WHERE entity=? ORDER BY native",(table,))))
        batch=[]
        for p in rows(stream,table):
            native=ident(p[0])
            i=bisect_left(wanted,native)
            if i==len(wanted) or wanted[i]!=native:
                continue
            # A music-video link is not an audio recording candidate.
            if table=="recording" and boolean(p[8])!=0:
                continue
            batch.append((table,native,canonical_uuid(p[1])))
            if len(batch)==BATCH:
                db.executemany("INSERT INTO identity VALUES (?,?,?)",batch);batch.clear()
        if batch: db.executemany("INSERT INTO identity VALUES (?,?,?)",batch)
        db.commit()
        print("SPECIALIST_DUMP_IDENTITY",table,"candidate_ids",len(wanted),flush=True)
        del wanted


def emit(db,output):
    counters=defaultdict(Counter)
    sql="""SELECT DISTINCT s.source,s.entity,i.mbid,s.hash,s.exact_id,s.kind
          FROM selected s JOIN identity i ON s.entity=i.entity AND s.native=i.native
          ORDER BY s.source,s.entity,i.mbid,s.hash,s.exact_id,s.kind"""
    n=0
    # Deterministic, compact JSONL evidence; no raw URLs or titles copied.
    with output.open("xb") as raw, gzip.GzipFile(fileobj=raw,mode="wb",mtime=0,filename="") as out:
        for source,entity,gid,digest,external,kind in db.execute(sql):
            item={"source":source,"entity":entity,"mbid":gid,"url_sha256":digest,
                  "external_id":external,"relationship":kind,"evidence":"mb_core_equivalence_link"}
            out.write((json.dumps(item,separators=(",",":"),sort_keys=True)+"\n").encode())
            counters[source][entity+"_edges"]+=1;n+=1
    for source,entity,amount in db.execute("""SELECT s.source,s.entity,count(DISTINCT i.mbid) FROM selected s
          JOIN identity i ON s.entity=i.entity AND s.native=i.native GROUP BY s.source,s.entity"""):
        counters[source][entity+"_distinct"]=amount
    distinct_by_entity=dict(db.execute("""SELECT i.entity,count(DISTINCT i.mbid) FROM selected s
      JOIN identity i ON s.entity=i.entity AND s.native=i.native GROUP BY i.entity"""))
    return n,sum(distinct_by_entity.values()),{k:dict(v) for k,v in sorted(counters.items())},distinct_by_entity


def file_sha256(path):
    digest=hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024*1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def run(core,registry,output,snapshot,scratch):
    with sqlite3.connect(scratch/"links.sqlite") as db:
        db.execute("PRAGMA journal_mode=OFF")
        db.execute("PRAGMA synchronous=OFF")
        db.execute("PRAGMA temp_store=FILE")
        db.execute("PRAGMA cache_size=-65536")
        db.executescript(DB_SCHEMA)
        load_relationships(db,core,hosts_for(registry))
        conflicts,selected=select_edges(db,registry)
        load_identities(db,core)
        n,distinct,counts,distinct_by_entity=emit(db,output)
    return {"snapshot":snapshot,"registry_sources":len(registry["sources"]),
            "sources_with_edges":len(counts),"selected_rows":selected,"conflict_rows":conflicts,
            "identity_edges":n,"distinct_entity_mbids":distinct,"distinct_by_entity":distinct_by_entity,"by_source":counts,
            "edge_sha256":file_sha256(output),
            "scope":"candidate_identity_edges_only_no_genre_or_runtime_admission",
            "license":"MusicBrainz contributors, core CC0; no external source content fetched."}


def main():
    p=argparse.ArgumentParser(description=__doc__)
    for name in ("core","registry","output","report"):
        p.add_argument("--"+name,type=Path,required=True)
    p.add_argument("--snapshot",required=True)
    a=p.parse_args()
    doc=json.loads(a.registry.read_text())
    with tempfile.TemporaryDirectory(dir=os.environ.get("RUNNER_TEMP")) as tmp:
        result=run(a.core,doc,a.output,a.snapshot,Path(tmp))
    a.report.write_text(json.dumps(result,indent=2)+"\n")
    print("SPECIALIST_DUMP_COVERAGE",json.dumps(result,sort_keys=True))


if __name__=="__main__":
    main()
