#!/usr/bin/env python3
"""Audit every official genre from matching signed core and derived snapshots.
Only aggregate per-genre statistics leave the ephemeral database."""
import argparse
import json
import re
import sqlite3
from collections import defaultdict
from pathlib import Path
from uuid import UUID
from catalog_recording_tag_global_eligibility import (
    TAGS, SCHEMA, INSERTS, tables, fields, ident, load_core
)
from catalog_recording_tag_index_capacity import TARGETS, CAPS, tier_plan

# PostgreSQL COPY text escaping. Decode names, never infer aliases or synonyms.
ESCAPES = {b"b": b"\b", b"f": b"\f", b"n": b"\n", b"r": b"\r",
           b"t": b"\t", b"v": b"\v", b"\\": b"\\"}
COPY_ESCAPE = re.compile(rb"\\(x[0-9a-fA-F]{1,2}|[0-7]{1,3}|.)")

def copy_name(raw):
    if raw == b"\\N":
        raise ValueError("null name")
    def decode(m):
        value=m.group(1)
        if value.startswith(b"x") and len(value)>1:
            return bytes([int(value[1:],16)])
        if value[:1] in b"01234567":
            return bytes([int(value,8)])
        return ESCAPES.get(value,value)
    name=COPY_ESCAPE.sub(decode,raw).decode("utf-8")
    if not name or name!=name.strip() or any(ord(c)<32 for c in name):
        raise ValueError("invalid taxonomy name")
    return name

def read_genre_table(stream, *, include_ids=False):
    names={}
    gids=set()
    ids=set()
    for number,raw in enumerate(stream,1):
        p=raw.rstrip(b"\n").split(b"\t")
        if len(p)!=6:
            raise ValueError(f"unexpected genre schema at row {number}")
        genre_id=ident(p[0])
        gid=p[1].decode("ascii")
        parsed=UUID(gid)
        if parsed.int==0 or str(parsed)!=gid:
            raise ValueError("noncanonical genre identity")
        name=copy_name(p[2])
        key=name.lower()
        if key in names or genre_id in ids or gid in gids:
            raise ValueError("ambiguous canonical genre")
        names[key]=(name,gid) if include_ids else name
        ids.add(genre_id)
        gids.add(gid)
    if not names:
        raise ValueError("empty official taxonomy")
    return names

def taxonomy(core, *, include_ids=False):
    for _,stream in tables(core,{"genre"}):
        names=read_genre_table(stream,include_ids=include_ids)
    return names

def load_taxonomy_tags(db,derived,names):
    tag_ids=set()
    for _,stream in tables(derived,{"tag"}):
        with db:
            for p in fields(stream,"tag"):
                # Most community tags are unrelated. Decode only for exact
                # lower-case matches, without folding punctuation or aliases.
                name=copy_name(p[1]) if b"\\" in p[1] else p[1].decode("utf-8")
                if name not in names:
                    continue
                tag_id=ident(p[0])
                db.execute(INSERTS["tag"],(tag_id,name))
                tag_ids.add(tag_id)
    candidates=set()
    for _,stream in tables(derived,{"recording_tag"}):
        batch=[]
        with db:
            for p in fields(stream,"recording_tag"):
                tag_id=ident(p[1])
                if tag_id not in tag_ids:
                    continue
                recording=ident(p[0])
                candidates.add(recording)
                batch.append((recording,tag_id,int(p[2])))
                if len(batch)>=20000:
                    db.executemany(INSERTS["recording_tag"],batch)
                    batch.clear()
            db.executemany(INSERTS["recording_tag"],batch)
    return candidates

def taxonomy_query(fixed_query):
    start="WITH corpus(tag_name) AS ("
    marker="), tag_matches AS ("
    if fixed_query.count(start)!=1 or fixed_query.count(marker)!=1:
        raise ValueError("unexpected base eligibility query")
    prefix,tail=fixed_query.split(start,1)
    _,rest=tail.split(marker,1)
    return prefix+start+"SELECT tag_name FROM taxonomy_genre"+marker+rest

def summarize(names,rows):
    grouped=defaultdict(list)
    for row in rows:
        grouped[row["tag_name"]].append(row)
    if set(grouped)!=set(names):
        raise ValueError("taxonomy accounting mismatch")
    scenarios=[]
    capacity=[]
    for tag,name in sorted(names.items()):
        buckets=grouped[tag]
        if len({b["status"] for b in buckets})!=1:
            raise ValueError("inconsistent genre status")
        positive=[b for b in buckets if b["net_votes"] is not None and b["net_votes"]>0]
        eligible=[b for b in positive if b["eligibility"]=="eligible_official_nonvideo"]
        total=sum(b["recording_tag_rows"] for b in positive)
        tiers={}
        for b in eligible:
            vote=b["net_votes"]
            if vote in tiers or b["recording_tag_rows"]<=0:
                raise ValueError("invalid eligible vote tier")
            tiers[vote]=b["recording_tag_rows"]
        valid=sum(tiers.values())
        top=tier_plan(tiers,12,128)
        scenarios.append({"tag":tag,"official_name":name,"status":buckets[0]["status"],
            "positive":total,"eligible_positive":valid,
            "eligible_two_or_more":sum(n for v,n in tiers.items() if v>=2),
            "cutoff_12":top["cutoff_votes"],"strictly_above_cutoff":top["strictly_above_cutoff"],
            "tied_at_cutoff":top["tied_at_cutoff"]})
        for target in TARGETS:
            for cap in CAPS:
                capacity.append({"tag":tag,**tier_plan(tiers,target,cap)})
    summary=[]
    for target in TARGETS:
        for cap in CAPS:
            subset=[r for r in capacity if r["target"]==target and r["cap"]==cap]
            complete=[r for r in subset if r["status"]=="fits"]
            summary.append({"target":target,"cap":cap,
                "fits":len(complete),"underfilled":sum(r["status"]=="underfilled" for r in subset),
                "tie_overflow":sum(r["status"]=="tie_overflow" for r in subset),
                "complete_tier_associations_all":sum(r["complete_tier_candidates"] for r in subset),
                "complete_tier_associations_fitting_cap":sum(r["complete_tier_candidates"] for r in complete),
                "minimal_fixed_fields_bytes_fitting_cap":36*sum(r["complete_tier_candidates"] for r in complete)})
    return scenarios,summary,capacity

def check_controls(scenarios,reference,snapshot):
    if reference.get("snapshot")!=snapshot or reference.get("scope")!="complete_fixed_corpus_recording_tag_join_to_core_snapshot":
        raise ValueError("reference snapshot/scope mismatch")
    fields=("positive","eligible_positive","eligible_two_or_more","cutoff_12","strictly_above_cutoff","tied_at_cutoff")
    actual={s["tag"]:s for s in scenarios}
    expected={s["tag"]:s for s in reference["scenarios"]}
    if set(expected)!=set(TAGS) or len(reference["scenarios"])!=len(TAGS):
        raise ValueError("reference corpus mismatch")
    for tag in TAGS:
        if tag not in actual or any(actual[tag][k]!=expected[tag][k] for k in fields):
            raise ValueError("fixed-corpus control mismatch: "+tag)

def audit(core,derived,database,query,snapshot,reference=None):
    names=taxonomy(core)
    print("MB_TAXONOMY official_genres="+str(len(names)),flush=True)
    with sqlite3.connect(database) as db:
        db.execute("PRAGMA journal_mode=OFF")
        db.execute("PRAGMA synchronous=OFF")
        db.execute("PRAGMA temp_store=FILE")
        db.executescript(SCHEMA)
        db.execute("CREATE TABLE taxonomy_genre(tag_name TEXT PRIMARY KEY) WITHOUT ROWID")
        db.executemany("INSERT INTO taxonomy_genre VALUES (?)",((tag,) for tag in names))
        db.commit()
        candidates=load_taxonomy_tags(db,derived,names)
        print("MB_TAXONOMY distinct_candidate_recordings="+str(len(candidates)),flush=True)
        load_core(db,core,candidates)
        db.execute("CREATE INDEX recording_tag_tag ON recording_tag(tag)")
        db.row_factory=sqlite3.Row
        rows=[dict(r) for r in db.execute(taxonomy_query(query))]
        if sum(r["recording_tag_rows"] for r in rows)!=db.execute("SELECT count(*) FROM recording_tag").fetchone()[0]:
            raise ValueError("association accounting mismatch")
        scenarios,summary,capacity=summarize(names,rows)
        if reference is not None:
            check_controls(scenarios,reference,snapshot)
        return {"scope":"official_taxonomy_snapshot_eligible_capacity_aggregate",
            "snapshot":snapshot,"attribution":"MusicBrainz contributors",
            "source_url":"https://musicbrainz.org/doc/MusicBrainz_Database/Download",
            "source_license":"Core CC0; supplementary CC BY-NC-SA 3.0",
            "report_license":"CC BY-NC-SA 3.0","report_license_url":"https://creativecommons.org/licenses/by-nc-sa/3.0/",
            "modifications":"Exact official genre-name join to recording tags; eligibility filtering and aggregate capacity estimates.",
            "official_genres":len(names),"distinct_candidate_recordings":len(candidates),
            "fixed_corpus_control_verified":reference is not None,
            "limitations":["no exported recording IDs","no live retrieval or playback proof","no aliases inferred",
                "byte estimate excludes storage overhead and complete artist credits",
                "scope is one signed snapshot, not the current API taxonomy"],
            "scenarios":scenarios,"summary":summary,"capacity":capacity}

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("core",type=Path)
    p.add_argument("derived",type=Path)
    p.add_argument("--database",type=Path,required=True)
    p.add_argument("--sql",type=Path,required=True)
    p.add_argument("--snapshot",required=True)
    p.add_argument("--reference",type=Path,required=True)
    p.add_argument("--output",type=Path,required=True)
    a=p.parse_args()
    if a.database.exists() or a.output.exists():
        raise ValueError("scratch and output must be new")
    result=audit(a.core,a.derived,a.database,a.sql.read_text(encoding="utf-8"),a.snapshot,
                 json.loads(a.reference.read_text(encoding="utf-8")))
    with a.output.open("x",encoding="utf-8") as out:
        json.dump(result,out,indent=2,allow_nan=False)
        out.write("\n")
    rows=result["scenarios"]
    print("MB_TAXONOMY_RESULT",json.dumps({"genres":result["official_genres"],
        "tag_absent":sum(r["status"]=="tag_absent" for r in rows),
        "no_recording_tags":sum(r["status"]=="no_recording_tags" for r in rows),
        "at_least_12_eligible":sum(r["eligible_positive"]>=12 for r in rows),
        "positive":sum(r["positive"] for r in rows),"eligible":sum(r["eligible_positive"] for r in rows),
        "multi":sum(r["eligible_two_or_more"] for r in rows),"controls_verified":result["fixed_corpus_control_verified"]},sort_keys=True),flush=True)
    for row in result["summary"]:
        print("MB_TAXONOMY_CAPACITY",json.dumps(row,sort_keys=True),flush=True)

if __name__=="__main__":
    main()
