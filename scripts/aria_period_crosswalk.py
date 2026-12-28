#!/usr/bin/env python3
"""Bounded retrospective evidence reconciliation; no provider ordering or audio."""
import argparse,collections,json,os,re,sqlite3,subprocess,tempfile,unicodedata,zipfile
from pathlib import Path
from uuid import UUID
from aria_period_ranking import rank_period

PIN=(52201512426,"11b677ac2f9e564f941ab21f91a14317b2377c75",18011638810,"bf3d2b1e8ce073c855173fe6f05a1768fca6220ebf878c338bb4f46d29e0c356")
DATE_POLICY="earliest_known_ordinary_group_year"
def norm(s):
    return " ".join(unicodedata.normalize("NFKC",s or "").casefold().split())
def code(s):
    s=(s or "").upper().replace("-","")
    return s if re.fullmatch(r"[A-Z]{2}[A-Z0-9]{3}[0-9]{7}",s) else None
def supported(o):
    return o.get("verified_source") is True and o.get("kind")=="retrospective_editorial" and o.get("provider") in {"ams","spotify","ytm"} and bool(o.get("native_id") and o.get("source_id") and norm(o.get("title")) and norm(o.get("credit"))) and type(o.get("duration_ms")) is int and o["duration_ms"]>0 and (o.get("period_start"),o.get("period_end")) in {(1990,1999),(2010,2019)}
def corroborates(o,r):
    return not r["is_video"] and norm(o["title"])==norm(r["title"]) and norm(o["credit"])==norm(r["credit"]) and type(r["duration_ms"]) is int and abs(o["duration_ms"]-r["duration_ms"])<=2000
FIELDS="r.id,r.mbid,r.title,c.name credit,r.duration_ms,r.is_video"
def reconcile(db,observations):
    valid=[o for o in observations if supported(o)]
    codes={code(o.get("isrc")) for o in valid}-{None}
    isrc=collections.defaultdict(set)
    # One scan of the native ISRC table, including video and old editions:
    # an ambiguous ISRC cannot become unique by a period or title filter.
    if codes:
        for r in db.execute("SELECT recording,isrc FROM base.disc_isrc WHERE isrc IN ("+",".join("?" for _ in codes)+")",list(sorted(codes))):
            isrc[r["isrc"]].add(r["recording"])
    credit_keys={norm(o["credit"]) for o in valid}
    credit_ids=collections.defaultdict(list)
    for r in db.execute("SELECT id,name FROM base.disc_credit"):
        k=norm(r["name"])
        if k in credit_keys:credit_ids[k].append(r["id"])
    # Bounded candidate search by exact normalized credit, then exact title
    # and duration; no transliteration or edition-marker stripping.
    by_credit={}
    canonical={};votes=[];stats=collections.defaultdict(collections.Counter)
    for o in observations:
        p=o.get("provider","unknown");s=stats[p];s["observations"]+=1
        if not supported(o):s["invalid_metadata"]+=1;continue
        ids=isrc.get(code(o.get("isrc")),set())
        if len(ids)>1:s["ambiguous_isrc"]+=1;continue
        match="unique_isrc_verified"
        if ids:
            r=db.execute("SELECT "+FIELDS+" FROM base.disc_recording r JOIN base.disc_credit c ON c.id=r.credit_id WHERE r.id=?",(next(iter(ids)),)).fetchone()
            if r is None or not corroborates(o,r):s["divergent_isrc"]+=1;continue
        else:
            k=norm(o["credit"])
            if k not in by_credit:
                targets={norm(x["title"]) for x in valid if norm(x["credit"])==k}
                by_credit[k]=[]
                for cid in credit_ids[k]:
                    for q in db.execute("SELECT "+FIELDS+" FROM base.disc_recording r JOIN base.disc_credit c ON c.id=r.credit_id WHERE r.credit_id=?",(cid,)):
                        if norm(q["title"]) in targets:by_credit[k].append(q)
            matches=[q for q in by_credit[k] if corroborates(o,q)]
            if len(matches)!=1:s["ambiguous_title_duration" if matches else "unmatched"]+=1;continue
            r=matches[0];match="exact_artist_title_duration_unique"
        s[match]+=1
        y=db.execute("SELECT mbid,year FROM datebank.recording_year WHERE recording=?",(r["id"],)).fetchone()
        if not y or y["mbid"]!=r["mbid"]:s["no_exact_original_year"]+=1;continue
        if not o["period_start"]<=y["year"]<=o["period_end"]:s["outside_period"]+=1;continue
        rid=str(UUID(bytes=r["mbid"]))
        canonical[rid]=dict(recording_id=rid,year=y["year"],date_evidence=DATE_POLICY,credit=r["credit"],title=r["title"],video=False)
        votes.append({k:o[k] for k in ("provider","kind","period_start","period_end","verified_source","source_id","market") if k in o}|dict(recording_id=rid,match=match))
        s["qualified"]+=1
    return list(canonical.values()),votes,{k:dict(v) for k,v in stats.items()}
def main():
    from aria_source_index import read,require,digest
    from aria_index_static_projection import selected,NEEDED
    from aria_full_authorial_composition import GEN,PROOF,REPO,gh
    from aria_artist_member_projection import datebank
    p=argparse.ArgumentParser();p.add_argument("--reference",type=Path,required=True);p.add_argument("--output",type=Path,required=True);a=p.parse_args()
    a.output.mkdir(parents=True,exist_ok=False)
    with tempfile.TemporaryDirectory(dir=os.environ.get("RUNNER_TEMP")) as td:
        stage=Path(td);run,head,aid,h=PIN
        m=json.loads(gh(f"repos/{REPO}/actions/runs/{run}"));art=json.loads(gh(f"repos/{REPO}/actions/artifacts/{aid}"))
        require(m["head_sha"]==head and m["status"]=="completed" and m["conclusion"]=="success" and art["workflow_run"]["id"]==run and art["workflow_run"]["head_sha"]==head and not art["expired"] and art["digest"]=="sha256:"+h and art["size_in_bytes"]<1024*1024,"reference pin")
        archive=stage/"references.zip"
        with archive.open("wb") as out:subprocess.run(["gh","api",f"repos/{REPO}/actions/artifacts/{aid}/zip"],stdout=out,check=True)
        require(archive.stat().st_size<1024*1024 and digest(archive)==h,"reference hash")
        with zipfile.ZipFile(archive) as z:
            require(z.namelist()==["aria-period-reference.json"] and z.getinfo("aria-period-reference.json").file_size<1024*1024,"reference inventory")
            payload=json.loads(z.read("aria-period-reference.json"))
        require(payload["scope"]=="bounded_retrospective_metadata_reference_not_playback" and len(payload["observations"])==80,"reference scope")
        dates=datebank(stage)
        NEEDED["period_crosswalk"]=("base",)
        db,m,full=selected(stage,"period_crosswalk",read(a.reference/"aria_index_full_package_pins.json"),read(a.reference/"aria_index_restore_proof_pins.json"))
        try:
            require(m["generation"]==GEN and full==PROOF,"base lineage")
            db.execute("PRAGMA query_only=OFF")
            db.execute("ATTACH DATABASE ? AS datebank",(dates.resolve().as_uri()+"?mode=ro&immutable=1",))
            require(tuple(db.execute("SELECT generation,policy FROM datebank.info").fetchone())==(GEN,DATE_POLICY),"date policy")
            require(db.execute("SELECT count(*) FROM datebank.recording_year").fetchone()[0]==22924068,"date count")
            db.execute("PRAGMA query_only=ON")
            canon,votes,stats=reconcile(db,payload["observations"])
            results=[]
            for start,end in [(1990,1999),(2010,2019)]+[(y,y) for y in range(1990,2000)]+[(y,y) for y in range(2010,2020)]:
                r=rank_period(canon,votes,start,end,100)
                results.append(dict(start=start,end=end,eligible=r["eligible"],selected=len(r["selected"]),consensus=sum(x["provider_count"]>=2 for x in r["selected"]),distinct_credits=len({norm(x["credit"]) for x in r["selected"]})))
            proof=dict(scope="bounded_retro_metadata_crosswalk_not_global_chart",generation=GEN,full_proof=PROOF,source_artifact=aid,source_digest=h,counts=stats,distinct_qualified=len(canon),qualified_votes=len(votes),periods=results)
            # Store canonical identities and provenance only, never the source playlist/order.
            (a.output/"period-crosswalk-proof.json").write_text(json.dumps(proof,sort_keys=True))
            (a.output/"period-qualified-evidence.json").write_text(json.dumps(dict(generation=GEN,canonical=canon,votes=votes),sort_keys=True))
            print("ARIA_PERIOD_CROSSWALK_COMPLETE",json.dumps(proof,sort_keys=True),flush=True)
        finally:db.close()
if __name__=="__main__":main()
