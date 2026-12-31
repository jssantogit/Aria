#!/usr/bin/env python3
"""Full exact collaboration-derived related pool. Each selected recording is
credited solely to a different artist who shares a 2..5 artist recording
credit with the seed. No similarity/popularity inference, no audio."""
import argparse,collections,functools,itertools,json,os,tempfile
from pathlib import Path
from uuid import UUID
from aria_source_index import read,require,digest
from aria_index_static_projection import selected,NEEDED
from aria_index_static_v2 import build,get_page
from aria_authorial_bank_projection import stable_id,identity,enc,sha
from aria_full_authorial_composition import GEN,PROOF

LIMIT=40
def prepare(db):
    db.execute("PRAGMA query_only=OFF")
    db.executescript("""
    CREATE TEMP TABLE ca(credit INTEGER,artist INTEGER,PRIMARY KEY(credit,artist)) WITHOUT ROWID;
    INSERT INTO ca SELECT DISTINCT credit,artist FROM base.disc_credit_artist;
    CREATE INDEX ca_artist ON ca(artist,credit);
    CREATE TEMP TABLE cs(credit INTEGER PRIMARY KEY,n INTEGER);
    INSERT INTO cs SELECT credit,count(*) FROM ca GROUP BY credit;
    CREATE TEMP TABLE cp(credit INTEGER PRIMARY KEY,n INTEGER);
    INSERT INTO cp SELECT credit_id,count(*) FROM base.disc_recording WHERE is_video=0 AND trim(title)<>'' GROUP BY credit_id;
    CREATE TEMP TABLE solo(artist INTEGER PRIMARY KEY,n INTEGER);
    INSERT INTO solo SELECT ca.artist,sum(cp.n) FROM ca JOIN cs USING(credit) JOIN cp USING(credit) WHERE cs.n=1 GROUP BY ca.artist;
    CREATE TEMP TABLE pair(artist INTEGER,neighbor INTEGER,PRIMARY KEY(artist,neighbor)) WITHOUT ROWID;
    INSERT INTO pair SELECT DISTINCT a.artist,b.artist FROM cs JOIN ca a ON a.credit=cs.credit
      JOIN ca b ON b.credit=cs.credit JOIN cp ON cp.credit=cs.credit WHERE cs.n BETWEEN 2 AND 5 AND a.artist<>b.artist;
    CREATE TEMP TABLE ar(artist INTEGER PRIMARY KEY,neighbors INTEGER,solo_candidates INTEGER);
    INSERT INTO ar SELECT p.artist,count(*),sum(s.n) FROM pair p JOIN solo s ON s.artist=p.neighbor GROUP BY p.artist;
    CREATE TEMP TABLE chosen_neighbor(artist INTEGER,neighbor INTEGER,ord INTEGER,PRIMARY KEY(artist,ord)) WITHOUT ROWID;
    INSERT INTO chosen_neighbor
      SELECT artist,neighbor,ord FROM
      (SELECT p.artist,p.neighbor,row_number() OVER(PARTITION BY p.artist ORDER BY (p.neighbor*1103515245+12345)%2147483647,p.neighbor) ord
       FROM pair p JOIN solo s ON s.artist=p.neighbor) WHERE ord<=40;
    CREATE TEMP TABLE solo_pick(artist INTEGER,ord INTEGER,recording INTEGER,PRIMARY KEY(artist,ord)) WITHOUT ROWID;
    INSERT INTO solo_pick
      SELECT artist,ord,recording FROM
      (SELECT ca.artist,r.id recording,row_number() OVER(PARTITION BY ca.artist ORDER BY (r.id*1103515245+12345)%2147483647,r.id) ord
       FROM ca JOIN cs USING(credit) JOIN base.disc_recording r ON r.credit_id=ca.credit
       JOIN base.disc_credit c ON c.id=r.credit_id
       WHERE cs.n=1 AND r.is_video=0 AND trim(r.title)<>'' AND trim(c.name)<>'' AND ca.artist IN(SELECT DISTINCT neighbor FROM chosen_neighbor))
      WHERE ord<=40;
    """)
    n=dict(artists_with_related=db.execute("SELECT count(*) FROM ar").fetchone()[0],
        discovery_eligible=db.execute("SELECT count(*) FROM ar WHERE solo_candidates>=6").fetchone()[0],
        neighbors=db.execute("SELECT sum(neighbors) FROM ar").fetchone()[0],
        chosen_neighbors=db.execute("SELECT count(*) FROM chosen_neighbor").fetchone()[0])
    db.commit();db.execute("PRAGMA query_only=ON")
    print("ARIA_RELATED_COVERAGE",json.dumps(n,sort_keys=True),flush=True)
    return n

def routes(db,counts,samples):
    # At most 40 sparse neighbor row pointers per seed; one indexed lookup
    # per admitted neighbor, never a Cartesian product of full discographies.
    sql="""SELECT cn.artist,cn.neighbor,cn.ord,ar.solo_candidates,a.mbid seed_mbid,b.mbid neighbor_mbid
      FROM chosen_neighbor cn JOIN ar ON ar.artist=cn.artist
      JOIN base.disc_artist a ON a.id=cn.artist JOIN base.disc_artist b ON b.id=cn.neighbor
      ORDER BY cn.artist,cn.ord"""
    @functools.lru_cache(maxsize=8192)
    def tracks_for(neighbor_id):
        return [dict(identity=identity("musicbrainz_recording",str(UUID(bytes=t["mbid"]))),title=t["title"],
            credit=t["credit"],duration_ms=t["duration_ms"]) for t in db.execute("""SELECT r.mbid,r.title,r.duration_ms,c.name credit
            FROM solo_pick p JOIN base.disc_recording r ON r.id=p.recording
            JOIN base.disc_credit c ON c.id=r.credit_id WHERE p.artist=? ORDER BY p.ord""",(neighbor_id,))]
    for aid,group in itertools.groupby(db.execute(sql),key=lambda r:r["artist"]):
        seed=None;pools=[];elig=0
        for r in group:
            seed=str(UUID(bytes=r["seed_mbid"]));neighbor=str(UUID(bytes=r["neighbor_mbid"]));elig=r["solo_candidates"]
            require(seed!=neighbor,"self related")
            tracks=[dict(t,artist_id=seed,related_artist_id=neighbor,credit_artist_count=1,
                evidence="exact_collaborator_solo_nonvideo",origin="index") for t in tracks_for(r["neighbor"])]
            if tracks:pools.append(tracks)
        # Round-robin across actual collaborators, no repeated recording IDs.
        chosen=list(itertools.islice((rows[i] for i in range(LIMIT) for rows in pools if i<len(rows)),LIMIT))
        if not chosen:
            counts["empty_after_credit_filter"]+=1;continue
        scope=f"entity/musicbrainz_artist/{seed}/artist_recordings"
        pid=stable_id("aria_editorial_playlist","artist_discovery",scope)
        members=[dict(x,recipe_id=pid,position=i) for i,x in enumerate(chosen)]
        require(len({x["identity"]["id"] for x in members})==len(members) and len(members)<=elig,"related exact membership")
        counts["seed_routes"]+=1;counts["members"]+=len(members)
        if elig>=6:
            counts["discovery_eligible_seen"]+=1
            if len(members)>=6:counts["discovery_materialized"]+=1
            else:counts["discovery_omitted"]+=1
        route=f"entity/musicbrainz_artist/{seed}/aria_related_station_seed"
        if aid%997==0:samples[route]=(len(members),sha(enc(members)))
        yield route,members

def main():
    p=argparse.ArgumentParser();p.add_argument("--reference",type=Path,required=True);p.add_argument("--output",type=Path,required=True);a=p.parse_args();a.output.mkdir(parents=True,exist_ok=False)
    NEEDED["artist_related"]=("base",)
    with tempfile.TemporaryDirectory(dir=os.environ.get("RUNNER_TEMP")) as td:
        db,m,fsha=selected(Path(td),"artist_related",read(a.reference/"aria_index_full_package_pins.json"),read(a.reference/"aria_index_restore_proof_pins.json"))
        try:
            require(m["generation"]==GEN and fsha==PROOF,"base lineage")
            db.execute("PRAGMA temp_store=FILE");coverage=prepare(db)
            require(coverage["discovery_eligible"]==693394,"profile discovery reconciliation")
            counts=collections.Counter();samples={};dest=a.output/"entities"
            root=build(dest,GEN,routes(db,counts,samples),dict(family="entities",scope="artist_related_solo_seed_v1",full_proof_sha256=PROOF))
            require(root["route_count"]==counts["seed_routes"] and counts["seed_routes"]+counts["empty_after_credit_filter"]==coverage["artists_with_related"],"related route count")
            require(counts["discovery_materialized"]+counts["discovery_omitted"]<=coverage["discovery_eligible"],"discovery count")
            for route,(n,h) in samples.items():
                p=get_page(dest,root,route);require(p["total"]==n and p["next"] is None and sha(enc(p["rows"]))==h,"related sample")
            proof=dict(scope="unsigned_artist_related_seed_not_published",generation=GEN,full_proof=PROOF,coverage=coverage,counts=dict(counts),
              routes=root["route_count"],probes=len(samples),root_sha256=digest(dest/"catalog-root-v2.json"),pack_count=len(root["assets"]),pack_bytes=sum(x["size"] for x in root["assets"].values()))
            (a.output/"artist-related-proof.json").write_bytes(enc(proof))
            print("ARIA_ARTIST_RELATED_COMPLETE",json.dumps(proof,sort_keys=True),flush=True)
        finally:db.close()
if __name__=="__main__":main()
