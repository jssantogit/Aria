#!/usr/bin/env python3
"""Audit locally unique ISRCs against the identical complete MB snapshot."""
import argparse,json,sqlite3
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,read,require
from catalog_recording_tag_global_eligibility import tables,fields,ident
from aria_index_catalog_matching import normalized_isrc
def run(db,core,plan,output):
    local={code:rid for code,rid in db.execute("SELECT isrc,MIN(recording) FROM full_isrc GROUP BY isrc HAVING COUNT(*)=1")}
    expected=set();collisions=set();global_rows=0
    for name,stream in tables(core,{"isrc"}):
        for p in fields(stream,name):
            global_rows+=1
            code=normalized_isrc(p[2].decode("ascii",errors="ignore"))
            if code not in local:continue
            rid=ident(p[1])
            if rid==local[code]:expected.add(code)
            else:collisions.add(code)
    require(len(expected)==len(local),"snapshot mismatch: selected ISRC missing expected recording")
    usable={}
    for code,rid in sorted(local.items()):
        if code not in collisions:usable.setdefault(rid,[]).append(code)
    mbids={str(UUID(bytes=m)):rid for rid,m in db.execute("SELECT id,mbid FROM full_recording")}
    old_total=0;new_total=0;changed=0;discarded=0
    with plan.open(encoding="utf-8") as inp,output.open("w",encoding="utf-8") as out:
        for line in inp:
            row=json.loads(line);old_total+=1;rid=mbids[row["mbid"]]
            require(local.get(row["isrc"])==rid,"wrong preferred code ownership")
            options=usable.get(rid,[])
            if not options:discarded+=1;continue
            if row["isrc"] not in options:
                row["isrc"]=options[0];changed+=1
            row["globally_unique_code_count"]=len(options)
            row["isrc_scope"]="unique_across_complete_musicbrainz_snapshot"
            out.write(json.dumps(row,ensure_ascii=False,separators=(",",":"))+"\n");new_total+=1
    require(new_total+discarded==old_total,"plan accounting")
    return {"global_isrc_rows_scanned":global_rows,"locally_unique_codes":len(local),"global_collision_codes":len(collisions),"globally_unique_codes":len(local)-len(collisions),"recordings_with_global_unique_code":len(usable),"old_plan":old_total,"new_plan":new_total,"preferred_code_replaced":changed,"recordings_with_no_global_unique_code":discarded}
def main():
    p=argparse.ArgumentParser()
    for k in ("database","manifest","core","plan","plan-manifest","output","summary"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args();m=read(a.manifest);q=read(a.plan_manifest)
    require(m["scope"]=="expanded_unified_offline_candidate_not_production" and digest(a.database)==m["database_sha256"] and digest(a.core)==m["inputs"]["mbdump.tar.bz2"],"snapshot input")
    require(q["scope"]=="locally_unique_isrc_provider_query_plan_not_verified_availability" and q["snapshot"]==m["snapshot"] and q["source_database_sha256"]==m["database_sha256"] and digest(a.plan)==q["plan_sha256"],"plan provenance")
    with sqlite3.connect(a.database.resolve().as_uri()+"?mode=ro&immutable=1",uri=True) as db:stats=run(db,a.core,a.plan,a.output)
    require(stats["old_plan"]==q["coverage"]["planned_recordings"] and stats["new_plan"]>0,"plan count mismatch")
    receipt={"schema":1,"scope":"globally_unique_musicbrainz_isrc_query_plan_not_provider_verified","snapshot":m["snapshot"],"source_database_sha256":m["database_sha256"],"source_core_sha256":m["inputs"]["mbdump.tar.bz2"],"previous_plan_sha256":q["plan_sha256"],"plan_sha256":digest(a.output),"coverage":stats}
    a.summary.write_text(json.dumps(receipt,sort_keys=True)+"\n");print("ARIA_GLOBAL_ISRC_AUDIT",json.dumps(stats,sort_keys=True))
if __name__=="__main__":main()
