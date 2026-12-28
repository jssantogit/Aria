#!/usr/bin/env python3
"""Materialize exact artist playlist members from the full pinned snapshot.
Three independent modes keep peak storage bounded. Membership is editorial
selection, not popularity or audio availability. Each recipe is addressable
by its stable ID; the existing artist profile supplies the artist and scope."""
import argparse,collections,heapq,itertools,json,os,shutil,subprocess,tempfile,zipfile
from pathlib import Path
from uuid import UUID
from aria_source_index import read,require,digest
from aria_index_static_projection import selected,NEEDED
from aria_index_static_v2 import build,get_page
from aria_authorial_bank_projection import stable_id,identity,enc,sha
from aria_full_authorial_composition import ARTIST,GEN,PROOF,REPO,gh

LIMIT=40
EXPECTED={"artist_panorama":953319,"artist_collaborations":270713,"artist_year":1596416,"artist_decade":988543}
MODES={"career":("artist_panorama","artist_collaborations"),"year":("artist_year",),"decade":("artist_decade",)}

def datebank(stage):
    run,head,aid,h=ARTIST
    run_meta=json.loads(gh(f"repos/{REPO}/actions/runs/{run}"))
    a=json.loads(gh(f"repos/{REPO}/actions/artifacts/{aid}"))
    require(run_meta["head_sha"]==head and run_meta["status"]=="completed" and run_meta["conclusion"]=="success" and a["workflow_run"]["id"]==run and not a["expired"] and a["digest"]=="sha256:"+h and a["size_in_bytes"]<=4*1024**3,"datebank pin")
    archive=stage/"artist-dates.zip"
    with archive.open("wb") as out:subprocess.run(["gh","api",f"repos/{REPO}/actions/artifacts/{aid}/zip"],stdout=out,check=True)
    require(archive.stat().st_size<=4*1024**3 and digest(archive)==h,"datebank archive hash")
    dest=stage/"recording-year.sqlite"
    with zipfile.ZipFile(archive) as z:
        names=z.namelist();require(len(names)==len(set(names)) and z.getinfo("recording-year.sqlite").file_size<=4*1024**3,"datebank size")
        proof=json.loads(z.read("artist-authorial-proof.json"))
        require(proof["generation"]==GEN and proof["full_proof"]==PROOF and proof["recording_year_rows"]==22924068,"datebank proof")
        with z.open("recording-year.sqlite") as src,dest.open("wb") as out:shutil.copyfileobj(src,out,1024*1024)
    archive.unlink();return dest

def prepare(db,dates):
    db.execute("PRAGMA query_only=OFF")
    db.execute("ATTACH DATABASE ? AS datebank",(dates.resolve().as_uri()+"?mode=ro&immutable=1",))
    require(tuple(db.execute("SELECT generation,policy FROM datebank.info").fetchone())==(GEN,"earliest_known_ordinary_group_year"),"date policy")
    require(db.execute("SELECT count(*) FROM datebank.recording_year").fetchone()[0]==22924068,"date row count")
    require(db.execute("""SELECT count(*) FROM datebank.recording_year y LEFT JOIN base.disc_recording r
      ON r.id=y.recording AND r.mbid=y.mbid AND r.is_video=0 WHERE r.id IS NULL OR y.year NOT BETWEEN 1900 AND 2026""").fetchone()[0]==0,"date identity")
    db.executescript("""
      CREATE TEMP TABLE ca(artist INTEGER,credit INTEGER,PRIMARY KEY(artist,credit)) WITHOUT ROWID;
      INSERT INTO ca SELECT DISTINCT artist,credit FROM base.disc_credit_artist;
      CREATE TEMP TABLE cs(credit INTEGER PRIMARY KEY,n INTEGER NOT NULL);
      INSERT INTO cs SELECT credit,count(*) FROM ca GROUP BY credit;
    """)
    db.commit();db.execute("PRAGMA query_only=ON")

class Pool:
    def __init__(self):self.n=0;self.heap=[]
    def add(self,r):
        self.n+=1
        # A reproducible shuffle, not an invented popularity score.
        n=r["recording"];rank=(n*1103515245+12345)%2147483647
        key=(-rank,-n)
        if len(self.heap)<LIMIT:heapq.heappush(self.heap,(key,r))
        elif key>self.heap[0][0]:heapq.heapreplace(self.heap,(key,r))
    def selected(self):return [r for _,r in sorted(self.heap,reverse=True)]
def balanced(pools):
    # Give different periods a turn; unknown dates remain last.
    selected=[p.selected() for _,p in sorted(pools.items(),key=lambda kv:(kv[0] is None,kv[0] or 0))]
    return list(itertools.islice((rows[i] for i in range(LIMIT) for rows in selected if i<len(rows)),LIMIT))

def playlist(artist,recipe,bucket,rows):
    scope=f"entity/musicbrainz_artist/{artist}/artist_recordings"
    if bucket is not None:scope+=":"+recipe.removeprefix("artist_")+":"+str(bucket)
    pid=stable_id("aria_editorial_playlist",recipe,scope)
    evidence="exact_small_credit_collaboration" if recipe=="artist_collaborations" else "exact_direct_nonvideo_artist_credit"
    members=[]
    for i,r in enumerate(rows):
        row=dict(identity=identity("musicbrainz_recording",str(UUID(bytes=r["mbid"]))),
            title=r["title"],credit=r["credit"],duration_ms=r["duration_ms"],position=i,origin="index",
            artist_id=artist,recipe_id=pid,evidence=evidence,credit_artist_count=r["credit_size"],
            original_year=r["year"],year_evidence="earliest_known_ordinary_group_year" if r["year"] else None)
        require(row["title"].strip() and row["credit"].strip() and r["credit_size"]>0,"member credit")
        members.append(row)
    require(6<=len(members)<=LIMIT and len({r["identity"]["id"] for r in members})==len(members),"recipe selection")
    return f"entity/aria_editorial_playlist/{pid}/members",members

def routes(db,mode,coverage,omitted,samples):
    # CROSS JOIN fixes the outer scan at the artist/credit index. All records
    # are visited; only the final editorial lists are bounded to 40.
    sql="""SELECT ca.artist,a.mbid artist_mbid,r.id recording,r.mbid,r.title,c.name credit,r.duration_ms,cs.n credit_size,y.year
      FROM ca CROSS JOIN base.disc_recording r ON r.credit_id=ca.credit
      JOIN base.disc_artist a ON a.id=ca.artist
      JOIN cs ON cs.credit=ca.credit JOIN base.disc_credit c ON c.id=ca.credit
      LEFT JOIN datebank.recording_year y ON y.recording=r.id
      WHERE r.is_video=0 AND trim(r.title)<>'' ORDER BY ca.artist"""
    for artist_id,group in itertools.groupby(db.execute(sql),key=lambda r:r["artist"]):
        career={};collab=Pool();buckets={};elig=collections.Counter();artist=None
        for r in group:
            artist=str(UUID(bytes=r["artist_mbid"]));year=r["year"];size=r["credit_size"]
            if mode=="career":
                elig["artist_panorama"]+=1
                if 2<=size<=5:elig["artist_collaborations"]+=1
            elif year is not None:elig[year if mode=="year" else year//10*10]+=1
            if not r["credit"].strip():continue
            if mode=="career":
                career.setdefault(year,Pool()).add(r)
                if 2<=size<=5:collab.add(r)
            elif year is not None:
                b=year if mode=="year" else year//10*10
                buckets.setdefault(b,Pool()).add(r)
        defs=[]
        if mode=="career":
            defs=[("artist_panorama",None,elig["artist_panorama"],balanced(career)),("artist_collaborations",None,elig["artist_collaborations"],collab.selected())]
        else:
            kind="artist_"+mode
            defs=[(kind,b,n,buckets[b].selected() if b in buckets else []) for b,n in sorted(elig.items())]
        for recipe,b,n,rows in defs:
            if n<6:continue
            coverage[recipe+"_eligible"]+=1
            if len(rows)<6:
                omitted[recipe]+=1;continue
            route,members=playlist(artist,recipe,b,rows)
            coverage[recipe]+=1;coverage[recipe+"_members"]+=len(members)
            if artist_id%997==0:samples[route]=(len(members),sha(enc(members)))
            yield route,members

def main():
    p=argparse.ArgumentParser();p.add_argument("--mode",choices=MODES,required=True);p.add_argument("--reference",type=Path,required=True);p.add_argument("--output",type=Path,required=True);a=p.parse_args()
    a.output.mkdir(parents=True,exist_ok=False)
    with tempfile.TemporaryDirectory(dir=os.environ.get("RUNNER_TEMP")) as td:
        stage=Path(td);dates=datebank(stage);NEEDED["artist_members"]=("base",)
        db,m,fsha=selected(stage,"artist_members",read(a.reference/"aria_index_full_package_pins.json"),read(a.reference/"aria_index_restore_proof_pins.json"))
        try:
            require(m["generation"]==GEN and fsha==PROOF,"base lineage")
            db.execute("PRAGMA temp_store=FILE");prepare(db,dates)
            coverage=collections.Counter();omitted=collections.Counter();samples={}
            dest=a.output/"entities"
            root=build(dest,GEN,routes(db,a.mode,coverage,omitted,samples),dict(family="entities",scope="artist_direct_materialized_members_v1",mode=a.mode,full_proof_sha256=PROOF))
            for recipe in MODES[a.mode]:
                require(coverage[recipe+"_eligible"]==EXPECTED[recipe] and coverage[recipe]+omitted[recipe]==EXPECTED[recipe],"profile eligibility reconciliation "+recipe)
            require(root["route_count"]==sum(coverage[r] for r in MODES[a.mode]),"member route reconciliation")
            for route,(n,d) in samples.items():
                page=get_page(dest,root,route);require(page["total"]==n and page["next"] is None and sha(enc(page["rows"]))==d,"sample identity")
            proof=dict(scope="unsigned_artist_direct_members_not_published",generation=GEN,full_proof=PROOF,mode=a.mode,
              source_artist_artifact=ARTIST[2],source_artist_digest=ARTIST[3],coverage=dict(coverage),omitted=dict(omitted),probes=len(samples),
              root_sha256=digest(dest/"catalog-root-v2.json"),routes=root["route_count"],pack_count=len(root["assets"]),pack_bytes=sum(x["size"] for x in root["assets"].values()))
            (a.output/"artist-members-proof.json").write_bytes(enc(proof))
            print("ARIA_ARTIST_MEMBERS_COMPLETE",json.dumps(proof,sort_keys=True),flush=True)
        finally:db.close()
if __name__=="__main__":main()
