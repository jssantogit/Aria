#!/usr/bin/env python3
"""Private scratch workspace for a verified MusicBrainz snapshot.

Caller must verify the official checksum list's GPG signature first.
No GitHub artifacts, signing keys, production manifests or publication.
The workspace is reusable on trusted storage, not an authenticated release.
"""
import argparse
import hashlib
import json
import re
import sqlite3
import tempfile
import time
from contextlib import closing
from datetime import datetime,timezone
from pathlib import Path
from uuid import UUID

from catalog_recording_tag_global_eligibility import SCHEMA,TAGS,load_core,summarize as summarize_fixed
from catalog_recording_tag_taxonomy_capacity import (
    taxonomy,load_taxonomy_tags,taxonomy_query,summarize,check_controls,
)
from catalog_musicbrainz_fast_projection import materialize,tiers_for,from_materialized
from catalog_musicbrainz_single_pass import load_taxonomy_single_pass,load_core_single_pass
from catalog_musicbrainz_compact_workspace import compact
from catalog_musicbrainz_taxonomy_seed import parse_seed

VERSION=1
CONTROL_SCOPE="complete_fixed_corpus_recording_tag_join_to_core_snapshot"
CAPACITY_SCOPE="official_taxonomy_snapshot_eligible_capacity_aggregate"

def sha(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f,"sha256").hexdigest()

def dump(path,obj):
    with path.open("x",encoding="utf-8") as f:
        json.dump(obj,f,ensure_ascii=False,indent=2,allow_nan=False)
        f.write("\n")

def read(path):
    return json.loads(path.read_text(encoding="utf-8"))

def epoch(snapshot):
    stamp=datetime.strptime(snapshot,"%Y%m%d-%H%M%S").replace(tzinfo=timezone.utc)
    if stamp.strftime("%Y%m%d-%H%M%S")!=snapshot:
        raise ValueError("noncanonical snapshot")
    return int(stamp.timestamp())

def verify_sources(core,derived,checksums):
    wanted={"mbdump.tar.bz2":core,"mbdump-derived.tar.bz2":derived}
    expected={}
    for line in checksums.read_text(encoding="ascii").splitlines():
        m=re.fullmatch(r"([0-9a-fA-F]{64}) [ *](.+)",line)
        if m and m[2] in wanted:
            if m[2] in expected:
                raise ValueError("duplicate archive checksum")
            expected[m[2]]=m[1].lower()
    if set(expected)!=set(wanted):
        raise ValueError("missing archive checksums")
    for name,path in wanted.items():
        if sha(path)!=expected[name]:
            raise ValueError("archive checksum mismatch: "+name)
    return expected

def benchmark_controls(db,query,names,stamp):
    """Compare actual bytes for fixed controls, without retaining extra payloads."""
    from catalog_musicbrainz_shard_projection import from_projection
    elapsed_old=elapsed_fast=0.0
    encoded=0
    total_rows=0
    total_bytes=0
    for tag in TAGS:
        tiers=dict(db.execute("SELECT votes,n FROM workspace_tier WHERE tag=?",(tag,)))
        gid=UUID(names[tag][1])
        started=time.perf_counter()
        previous=from_projection(db,query,gid,tag,stamp,12,tiers)
        elapsed_old+=time.perf_counter()-started
        started=time.perf_counter()
        current=from_materialized(db,gid,tag,stamp,12,tiers)
        elapsed_fast+=time.perf_counter()-started
        if previous!=current:
            raise ValueError("fixed-control byte equivalence failure: "+tag)
        encoded+=current.payload is not None
        total_rows+=current.complete_rows
        total_bytes+=len(current.payload or b"")
    metrics={"genres":len(TAGS),"encoded":encoded,"rows":total_rows,
             "bytes":total_bytes,"old_seconds":round(elapsed_old,6),
             "fast_seconds":round(elapsed_fast,6),"byte_equivalent":True}
    print("MB_REAL_EXPORT_CONTROL "+json.dumps(metrics),flush=True)
    return metrics

def prepare(core,derived,checksums,snapshot,query_path,control_path,capacity_path,output,benchmark=False,taxonomy_seed=None):
    stamp=epoch(snapshot)
    if output.exists():
        raise ValueError("workspace must be new")
    control=read(control_path) if control_path is not None else None
    capacity=read(capacity_path) if capacity_path is not None else None
    if control is not None and (control.get("snapshot")!=snapshot or control.get("scope")!=CONTROL_SCOPE):
        raise ValueError("independent control snapshot/scope mismatch")
    if capacity is not None and (capacity.get("snapshot")!=snapshot
        or capacity.get("scope")!=CAPACITY_SCOPE
        or capacity.get("fixed_corpus_control_verified") is not True):
        raise ValueError("independent capacity report snapshot/scope mismatch")
    start=time.perf_counter()
    sources=verify_sources(core,derived,checksums)
    query=query_path.read_text(encoding="utf-8")
    names=taxonomy(core,include_ids=True) if taxonomy_seed is None else parse_seed(read(taxonomy_seed))
    if not set(TAGS)<=names.keys():
        raise ValueError("fixed controls absent")
    with tempfile.TemporaryDirectory(prefix=".mb-workspace-",dir=output.parent) as tmp:
        stage=Path(tmp)/"complete"
        stage.mkdir(mode=0o700)
        path=stage/"projection.sqlite"
        with closing(sqlite3.connect(path)) as db:
            db.execute("PRAGMA journal_mode=OFF")
            db.execute("PRAGMA synchronous=OFF")
            db.execute("PRAGMA temp_store=FILE")
            db.executescript(SCHEMA)
            db.execute("CREATE TABLE taxonomy_genre(tag_name TEXT PRIMARY KEY) WITHOUT ROWID")
            db.execute("CREATE TABLE workspace_genre(tag TEXT PRIMARY KEY,gid TEXT NOT NULL UNIQUE) WITHOUT ROWID")
            db.executemany("INSERT INTO taxonomy_genre VALUES (?)",((k,) for k in names))
            db.executemany("INSERT INTO workspace_genre VALUES (?,?)",((k,v[1]) for k,v in names.items()))
            db.commit()
            candidates=load_taxonomy_single_pass(db,derived,names,stage)
            load_core_single_pass(db,core,candidates,stage,expected_taxonomy=names if taxonomy_seed is not None else None)
            db.execute("CREATE INDEX recording_tag_tag ON recording_tag(tag)")
            db.row_factory=sqlite3.Row
            rows=[dict(r) for r in db.execute(taxonomy_query(query))]
            if sum(r["recording_tag_rows"] for r in rows)!=db.execute("SELECT count(*) FROM recording_tag").fetchone()[0]:
                raise ValueError("association accounting mismatch")
            scenarios,summary,plans=summarize({k:v[0] for k,v in names.items()},rows)
            # Execute the original fixed-corpus SQL against the SAME imported
            # snapshot. This preserves an independent query/control contract
            # without a second full dump import.
            fixed_rows=[dict(r) for r in db.execute(query)]
            projected_fixed=[r for r in rows if r["tag_name"] in TAGS]
            if fixed_rows!=projected_fixed:
                raise ValueError("fixed query disagrees with full taxonomy projection")
            generated_control={"scope":CONTROL_SCOPE,
                "source":"MusicBrainz signed core and supplementary database dumps",
                "source_license":"Core CC0; supplementary and derived report CC BY-NC-SA 3.0",
                "source_url":"https://musicbrainz.org/doc/MusicBrainz_Database/Download",
                "target":12,"not_measured":["semantic_precision","runtime_search_recall",
                    "live_api_identity_recall","playback_availability","popularity"],
                "scenarios":summarize_fixed(fixed_rows),"histogram":fixed_rows,
                "snapshot":snapshot}
            if control is None:
                control=generated_control
                control_evidence="same_snapshot_independent_fixed_query"
            else:
                control_evidence="external_exact_match"
                check_controls(scenarios,control,snapshot)
                if fixed_rows!=control.get("histogram"):
                    raise ValueError("external fixed histogram mismatch")
            check_controls(scenarios,control,snapshot)
            aggregate={"scope":CAPACITY_SCOPE,"snapshot":snapshot,
                "fixed_corpus_control_verified":True,"official_genres":len(names),
                "distinct_candidate_recordings":len(candidates),"scenarios":scenarios,
                "summary":summary,"capacity":plans,"attribution":"MusicBrainz contributors",
                "source_url":"https://musicbrainz.org/doc/MusicBrainz_Database/Download",
                "source_license":"Core CC0; supplementary CC BY-NC-SA 3.0",
                "report_license":"CC BY-NC-SA 3.0",
                "report_license_url":"https://creativecommons.org/licenses/by-nc-sa/3.0/",
                "modifications":"Exact genre-name join, eligibility and aggregate capacity estimates.",
                "limitations":["no live retrieval or playback proof","no inferred aliases",
                    "capacity byte estimates are not measured encoded package sizes",
                    "scope is one verified snapshot, not the current API taxonomy"]}
            if capacity is not None and any(capacity.get(k)!=aggregate[k] for k in (
                "scenarios","summary","capacity","official_genres","distinct_candidate_recordings")):
                raise ValueError("independent taxonomy capacity mismatch")
            db.execute("""CREATE TABLE workspace_tier(
                tag TEXT,votes INTEGER,n INTEGER,PRIMARY KEY(tag,votes)
            ) WITHOUT ROWID""")
            db.executemany("INSERT INTO workspace_tier VALUES (?,?,?)",(
                (r["tag_name"],r["net_votes"],r["recording_tag_rows"])
                for r in rows if r["eligibility"]=="eligible_official_nonvideo" and r["net_votes"]>0))
            materialize(db,query)
            # Compare every tier to the independent aggregate SQL, even for
            # unselected genres. Nothing is inferred from the bounded shards.
            actual=list(db.execute("""SELECT t.name,f.votes,COUNT(*) FROM fast_association f
                JOIN tag t ON t.id=f.tag GROUP BY t.name,f.votes ORDER BY t.name,f.votes"""))
            expected=list(db.execute("SELECT tag,votes,n FROM workspace_tier ORDER BY tag,votes"))
            if [tuple(r) for r in actual]!=[tuple(r) for r in expected]:
                raise ValueError("materialized full taxonomy histogram mismatch")
            control_benchmark=benchmark_controls(db,query,names,stamp) if benchmark else None
            db.commit()
            if db.execute("PRAGMA quick_check").fetchall()[0][0]!="ok":
                raise ValueError("workspace database failed integrity check")
        compact_path=stage/"compact.sqlite"
        compact(path,compact_path)
        original_bytes=path.stat().st_size
        path.unlink()
        compact_path.rename(path)
        dump(stage/"control.json",control)
        dump(stage/"capacity.json",aggregate)
        if control_benchmark is not None:
            dump(stage/"benchmark.json",control_benchmark)
        receipt={"version":VERSION,"snapshot":snapshot,"sources":sources,
                 "database_sha256":sha(path),"query_sha256":sha(query_path),
                 "control_sha256":sha(stage/"control.json"),
                 "external_control_sha256":sha(control_path) if control_path is not None else None,
                 "control_evidence":control_evidence,
                 "capacity_sha256":sha(stage/"capacity.json"),
                 "external_capacity_sha256":sha(capacity_path) if capacity_path is not None else None,
                 "capacity_evidence":"external_exact_match" if capacity_path is not None else "same_projection_independent_sql_and_fixed_control",
                 "taxonomy_evidence":"snapshot_table" if taxonomy_seed is None else "api_seed_exact_snapshot_match",
                 "genres":len(names),"full_projection_bytes":original_bytes,
                 "layout":"export_only_v1","scope":"private_scratch_workspace_not_release"}
        dump(stage/"receipt.json",receipt)
        if output.exists():
            raise ValueError("workspace appeared during preparation")
        stage.rename(output)
    print("MB_WORKSPACE_PREPARED "+json.dumps({"genres":len(names),"seconds":round(time.perf_counter()-start,3),"bytes":(output/"projection.sqlite").stat().st_size}),flush=True)
    return receipt

def export(workspace,snapshot,selection,output,target=12,cap=1024):
    if output.exists():
        raise ValueError("export directory must be new")
    if not isinstance(selection,list) or not selection or not all(isinstance(t,str) and t for t in selection) or len(set(selection))!=len(selection):
        raise ValueError("selection must contain distinct exact tags")
    stamp=epoch(snapshot)
    receipt=read(workspace/"receipt.json")
    path=workspace/"projection.sqlite"
    start=time.perf_counter()
    if (receipt.get("version")!=VERSION or receipt.get("snapshot")!=snapshot
        or receipt.get("scope")!="private_scratch_workspace_not_release"
        or sha(path)!=receipt.get("database_sha256")):
        raise ValueError("workspace snapshot/integrity mismatch")
    with tempfile.TemporaryDirectory(prefix=".mb-fast-export-",dir=output.parent) as tmp:
        stage=Path(tmp)/"complete"
        stage.mkdir(mode=0o700)
        report=[]
        with closing(sqlite3.connect(path.resolve().as_uri()+"?mode=ro&immutable=1",uri=True)) as db:
            if db.execute("SELECT count(*) FROM workspace_genre").fetchone()[0]!=receipt["genres"]:
                raise ValueError("workspace genre count mismatch")
            for i,tag in enumerate(sorted(selection)):
                identity=db.execute("SELECT gid FROM workspace_genre WHERE tag=?",(tag,)).fetchone()
                if identity is None:
                    raise ValueError("unknown exact official genre: "+tag)
                tiers=dict(db.execute("SELECT votes,n FROM workspace_tier WHERE tag=?",(tag,)))
                result=from_materialized(db,UUID(identity[0]),tag,stamp,target,tiers,cap)
                filename=None
                if result.payload is not None and result.complete_rows>0:
                    filename=f"shard-{i}.bin"
                    (stage/filename).write_bytes(result.payload)
                report.append({"tag":tag,"genre_mbid":identity[0],"target":target,
                    "status":result.status,"eligible":result.eligible,"cutoff":result.cutoff,
                    "above":result.above,"tied":result.tied,"rows":result.complete_rows,
                    "file":filename,"bytes":len(result.payload) if filename else 0,
                    "sha256":result.sha256 if filename else None})
        dump(stage/"export.json",{"snapshot":snapshot,"scope":"unsigned_scratch_candidates",
                                  "workspace_sha256":receipt["database_sha256"],"shards":report})
        if output.exists():
            raise ValueError("output appeared during export")
        stage.rename(output)
    print("MB_WORKSPACE_EXPORT "+json.dumps({"requested":len(selection),"encoded":sum(r["file"] is not None for r in report),"seconds":round(time.perf_counter()-start,3)}),flush=True)
    return report

def main():
    p=argparse.ArgumentParser(description=__doc__)
    sub=p.add_subparsers(dest="command",required=True)
    prep=sub.add_parser("prepare")
    for name in ("core","derived","checksums","query","output"):
        prep.add_argument("--"+name,type=Path,required=True)
    prep.add_argument("--control",type=Path,
                      help="optional independent fixed-corpus report; otherwise run the fixed SQL on the same imported snapshot")
    prep.add_argument("--capacity",type=Path,
                      help="optional independent full-taxonomy report; otherwise produce it in the reusable workspace")
    prep.add_argument("--snapshot",required=True)
    prep.add_argument("--benchmark-controls",action="store_true")
    prep.add_argument("--taxonomy-seed",type=Path,help="optional complete API seed, checked against the signed core during import; omit for snapshot-only mode")
    exp=sub.add_parser("export")
    for name in ("workspace","selection","output"):
        exp.add_argument("--"+name,type=Path,required=True)
    exp.add_argument("--snapshot",required=True)
    exp.add_argument("--target",type=int,default=12)
    exp.add_argument("--cap",type=int,default=1024)
    a=p.parse_args()
    if a.command=="prepare":
        prepare(a.core,a.derived,a.checksums,a.snapshot,a.query,a.control,a.capacity,a.output,a.benchmark_controls,a.taxonomy_seed)
    else:
        export(a.workspace,a.snapshot,read(a.selection),a.output,a.target,a.cap)

if __name__=="__main__":
    main()
