#!/usr/bin/env python3
"""Precompute source-aware recording review queue from one official MB snapshot.
A specialist identity link only nominates a recording or its exact lead artist.
Every row independently requires positive recording and official-group genre
tags, an eligible non-video recording, and no observed group tag veto.
The private workspace and full join never leave the runner.
"""
import argparse, hashlib, json, sqlite3, struct, tempfile, time
from collections import Counter
from pathlib import Path
from uuid import UUID
from aria_source_index import digest, require, read
from catalog_recording_tag_global_eligibility import tables, ident
from catalog_musicbrainz_compact_shard import MAX_BYTES,MAX_ROWS,MAX_CREDIT_ARTISTS
from stage_musicbrainz_index_assets import stage,decode_manifest,read_bounded

def baseline(bundle, on_recording=None):
    now=int(time.time())
    data=read_bounded(bundle/"manifest.bin",4_000_000)
    entries=decode_manifest(data,now,allow_aged=True)
    _,_,generation,snapshot,_=struct.unpack_from(">8sHqqH",data)
    known=set();artists=set();credits={}
    for i,e in enumerate(entries):
        blob=read_bounded(bundle/f"shard-{i}.bin",e.size)
        require(len(blob)==e.size and len(blob)<=MAX_BYTES and hashlib.sha256(blob).digest()==e.digest,"shard identity")
        off=0
        def take(fmt):
            nonlocal off
            value=struct.unpack_from(fmt,blob,off);off+=struct.calcsize(fmt);return value
        def uid():
            u=UUID(bytes=take(">16s")[0]);require(u.int!=0,"nil UUID");return str(u)
        magic,ver,stamp=take(">8sHq");genre=uid();length,=take(">H")
        require(1<=length<=256,"tag width");tag=take(f">{length}s")[0].decode("utf-8")
        target,eligible,cut,above,tied,count=take(">HiiHHH")
        require((magic,ver,stamp,genre,tag,target)==(b"ARIAMBTG",1,snapshot,str(e.genre),e.tag,e.target) and count<=MAX_ROWS and eligible>=count,"shard scope")
        seen=set();previous=None
        for _ in range(count):
            r=uid();votes,n=take(">iH");require(votes>0 and 1<=n<=MAX_CREDIT_ARTISTS,"credit width")
            a=tuple(uid() for _ in range(n));require(r not in seen and credits.setdefault(r,a)==a,"duplicate or inconsistent credit")
            order=(-votes,UUID(r).bytes);require(previous is None or previous<order,"shard order");previous=order
            seen.add(r);known.add(r);artists.update(a)
            if on_recording is not None: on_recording(str(genre),tag,r,votes,a)
        require(off==len(blob),"shard trailing")
    return {"generation":generation,"snapshot":snapshot,"manifest_sha256":hashlib.sha256(data).hexdigest(),
            "shards":len(entries),"artists":len(artists),"recordings":len(known)},known

def tables_needed(db):
    db.executescript("""
    CREATE TEMP TABLE group_tag(gid INTEGER NOT NULL,tag INTEGER NOT NULL,votes INTEGER NOT NULL,PRIMARY KEY(gid,tag)) WITHOUT ROWID;
    CREATE TEMP TABLE source_member(kind TEXT NOT NULL,gid TEXT NOT NULL,source TEXT NOT NULL,PRIMARY KEY(kind,gid,source)) WITHOUT ROWID;
    CREATE TEMP TABLE existing(gid TEXT PRIMARY KEY) WITHOUT ROWID;
    """)
def add_source_members(db,src,registry):
    sources={s["id"]:s for s in registry["sources"]}
    batch=[];n=0
    for kind,gid,source in src.execute("SELECT kind,mbid,source FROM usable_edge WHERE kind IN ('artist','recording') GROUP BY kind,mbid,source"):
        spec=sources[source]
        if kind=="artist" and spec.get("role","").endswith("only"):continue
        batch.append((kind,str(UUID(bytes=gid)),source));n+=1
        if len(batch)>=20000:
            db.executemany("INSERT INTO source_member VALUES(?,?,?)",batch);batch.clear()
    db.executemany("INSERT INTO source_member VALUES(?,?,?)",batch)
    return n
def load_groups(db,derived):
    ids={r[0] for r in db.execute("SELECT DISTINCT release_group FROM recording_release_group")}
    tags={r[0] for r in db.execute("SELECT id FROM tag")}
    n=0;batch=[]
    for _,stream in tables(derived,{"release_group_tag"}):
        for raw in stream:
            p=raw.rstrip(b"\n").split(b"\t")
            require(len(p)==4,"release_group_tag schema width")
            group,tag=ident(p[0]),ident(p[1])
            if group not in ids or tag not in tags:continue
            votes=int(p[2])
            if not votes:continue
            batch.append((group,tag,votes));n+=1
            if len(batch)>=20000:
                db.executemany("INSERT INTO group_tag VALUES(?,?,?)",batch);batch.clear()
        db.executemany("INSERT INTO group_tag VALUES(?,?,?)",batch)
    return n
def project(db,cap=8):
    require(1<=cap<=32,"review cap")
    # fast_association already proves non-video + positive direct recording tag
    # and official audio release eligibility from the same workspace.
    db.executescript("""
    CREATE TEMP TABLE joint(recording INTEGER NOT NULL,tag INTEGER NOT NULL,votes INTEGER NOT NULL,lead INTEGER NOT NULL,PRIMARY KEY(recording,tag)) WITHOUT ROWID;
    INSERT INTO joint SELECT f.recording,f.tag,f.votes,n.artist
      FROM fast_association f JOIN artist_credit_name n ON n.artist_credit=f.artist_credit AND n.position=0
      WHERE f.votes>0 AND EXISTS (
         SELECT 1 FROM recording_release_group g JOIN group_tag t ON t.gid=g.release_group
         WHERE g.recording=f.recording AND t.tag=f.tag AND t.votes>0)
      AND NOT EXISTS (
         SELECT 1 FROM recording_release_group g JOIN group_tag t ON t.gid=g.release_group
         WHERE g.recording=f.recording AND t.tag=f.tag AND t.votes<0);
    CREATE TEMP TABLE linked(source TEXT NOT NULL,tag INTEGER NOT NULL,recording INTEGER NOT NULL,votes INTEGER NOT NULL,lead INTEGER NOT NULL,origin TEXT NOT NULL,
      PRIMARY KEY(source,tag,recording)) WITHOUT ROWID;
    INSERT INTO linked SELECT m.source,j.tag,j.recording,j.votes,j.lead,'direct_recording_identity'
      FROM joint j JOIN recording_identity i ON i.id=j.recording
      JOIN source_member m ON m.kind='recording' AND m.gid=i.gid;
    INSERT OR IGNORE INTO linked SELECT m.source,j.tag,j.recording,j.votes,j.lead,'exact_lead_artist_identity_only'
      FROM joint j JOIN artist a ON a.id=j.lead JOIN source_member m ON m.kind='artist' AND m.gid=a.gid;
    CREATE TEMP TABLE missing AS SELECT l.* FROM linked l JOIN recording_identity i ON i.id=l.recording
      WHERE NOT EXISTS(SELECT 1 FROM existing e WHERE e.gid=i.gid);
    CREATE INDEX missing_order ON missing(source,tag,lead,votes DESC,recording);
    """)
    rows=db.execute("""
      WITH per_artist AS (
        SELECT m.*,row_number() OVER(PARTITION BY source,tag,lead ORDER BY origin,votes DESC,recording) AS choice
        FROM missing m
      ), ranked AS (
        SELECT p.*,row_number() OVER(PARTITION BY source,tag ORDER BY origin,votes DESC,recording) AS choice2
        FROM per_artist p WHERE choice=1
      ) SELECT r.source,t.name,i.gid,a.gid,r.votes,r.origin
        FROM ranked r JOIN tag t ON t.id=r.tag JOIN recording_identity i ON i.id=r.recording JOIN artist a ON a.id=r.lead
        WHERE r.choice2<=? ORDER BY r.source,t.name,r.choice2
    """,(cap,))
    queue=[{"source":s,"exact_tag":tag,"mbid":gid,"lead_mbid":lead,"votes":votes,"source_origin":origin,
            "genre_scope":"direct_recording_plus_official_release_group_positive_no_observed_negative",
            "status":"snapshot_review_candidate_not_runtime_admission"} for s,tag,gid,lead,votes,origin in rows]
    counts=dict(db.execute("SELECT source,COUNT(DISTINCT recording) FROM missing GROUP BY source"))
    summary={"joint_recording_genre_pairs":db.execute("SELECT COUNT(*) FROM joint").fetchone()[0],
             "source_linked_recordings":db.execute("SELECT COUNT(DISTINCT recording) FROM linked").fetchone()[0],
             "missing_distinct_recordings":db.execute("SELECT COUNT(DISTINCT recording) FROM missing").fetchone()[0],
             "missing_distinct_recording_tag_pairs":db.execute("SELECT COUNT(*) FROM(SELECT recording,tag FROM missing GROUP BY recording,tag)").fetchone()[0],
             "sources_with_missing":len(counts),"routes_with_missing":db.execute("SELECT COUNT(DISTINCT tag) FROM missing").fetchone()[0],
             "missing_by_source":counts,"queue_rows":len(queue),"queue_distinct_recordings":len({r["mbid"] for r in queue}),
             "queue_distinct_leads":len({r["lead_mbid"] for r in queue}),"queue_origins":dict(Counter(r["source_origin"] for r in queue))}
    return summary,queue
def main():
    p=argparse.ArgumentParser()
    for f in ("workspace","derived","source-index","source-manifest","registry","bundle","trusted-key","output"):p.add_argument("--"+f,type=Path,required=True)
    a=p.parse_args()
    m=read(a.source_manifest);r=read(a.workspace/"receipt.json");db_path=a.workspace/"projection.sqlite"
    require(m["schema"]==1 and m["census_snapshot"]==r["snapshot"] and r["scope"]=="private_scratch_workspace_not_release","source/workspace snapshot mismatch")
    require(digest(a.source_index)==m["database_sha256"] and digest(db_path)==r["database_sha256"],"workspace or source index digest")
    # The workspace preparation independently checked core and derived archive digests.
    # Confirm this exact derived archive against its receipt rather than trusting a path.
    require(digest(a.derived)==r["sources"].get("mbdump-derived.tar.bz2"),"derived receipt digest")
    with tempfile.TemporaryDirectory() as td:
        dst=Path(td)/"verified";stage(a.bundle,a.trusted_key,dst,now=int(time.time()),allow_aged=True)
        b,existing=baseline(dst/"musicbrainz-index")
    require(b==m["base"],"signed baseline changed")
    db=sqlite3.connect(db_path.resolve().as_uri()+"?mode=ro&immutable=1",uri=True)
    src=sqlite3.connect(a.source_index.resolve().as_uri()+"?mode=ro&immutable=1",uri=True)
    try:
        db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-65536")
        tables_needed(db);db.executemany("INSERT INTO existing VALUES(?)",((x,) for x in existing))
        source_members=add_source_members(db,src,read(a.registry));print("SOURCE_PLAN_MEMBERS",source_members,flush=True)
        group_rows=load_groups(db,a.derived);print("SOURCE_PLAN_GROUP_TAGS",group_rows,flush=True)
        summary,rows=project(db)
    finally:db.close();src.close()
    payload={"schema":1,"snapshot":r["snapshot"],"base":b,"source_index_sha256":m["database_sha256"],
        "scope":"precomputed_review_candidates_not_production","attribution":"MusicBrainz contributors; derived metadata CC BY-NC-SA 3.0; core CC0",
        "license_url":"https://creativecommons.org/licenses/by-nc-sa/3.0/","summary":summary,"rows":rows}
    a.output.write_text(json.dumps(payload,ensure_ascii=False,indent=2)+"\n")
    print("ARIA_SOURCE_RECORDING_PLAN",json.dumps(summary,sort_keys=True))
if __name__=="__main__":main()
