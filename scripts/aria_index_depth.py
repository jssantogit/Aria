#!/usr/bin/env python3
"""Expand the unified candidate using all jointly supported recording/genre pairs.
No per-route row cap, no artist->track genre inheritance, no media or live API."""
import argparse,json,sqlite3,shutil,tempfile
from pathlib import Path
from aria_source_index import digest,require,guid,safe_text,read
from aria_source_recording_plan import load_groups
from catalog_recording_tag_global_eligibility import tables,ident
from aria_index_catalog_mb_evidence import decode_text
from aria_index_catalog_matching import normalized_isrc

SCHEMA="""
CREATE TABLE full_genre(id INTEGER PRIMARY KEY,mbid BLOB NOT NULL UNIQUE,tag TEXT NOT NULL UNIQUE);
CREATE TABLE full_recording(id INTEGER PRIMARY KEY,mbid BLOB NOT NULL UNIQUE,title TEXT,credit_id INTEGER,duration_ms INTEGER);
CREATE TABLE full_group(id INTEGER PRIMARY KEY,mbid BLOB UNIQUE,title TEXT,credit_id INTEGER,primary_type TEXT NOT NULL,first_year INTEGER,first_month INTEGER,first_day INTEGER);
CREATE TABLE full_artist(id INTEGER PRIMARY KEY,mbid BLOB UNIQUE,name TEXT);
CREATE TABLE full_credit(id INTEGER PRIMARY KEY,name TEXT,expected_artists INTEGER);
CREATE TABLE full_credit_artist(credit INTEGER NOT NULL,position INTEGER NOT NULL,artist INTEGER NOT NULL,printed_name TEXT NOT NULL,join_phrase TEXT NOT NULL,PRIMARY KEY(credit,position)) WITHOUT ROWID;
CREATE INDEX full_credit_by_artist ON full_credit_artist(artist,credit);
CREATE TABLE full_recording_genre(genre INTEGER NOT NULL,recording INTEGER NOT NULL,votes INTEGER NOT NULL,PRIMARY KEY(genre,recording)) WITHOUT ROWID;
CREATE INDEX full_recording_rank ON full_recording_genre(genre,votes DESC,recording);
CREATE TABLE full_group_genre(genre INTEGER NOT NULL,release_group INTEGER NOT NULL,votes INTEGER NOT NULL,PRIMARY KEY(genre,release_group)) WITHOUT ROWID;
CREATE INDEX full_group_rank ON full_group_genre(genre,votes DESC,release_group);
CREATE TABLE full_recording_group(recording INTEGER NOT NULL,release_group INTEGER NOT NULL,PRIMARY KEY(recording,release_group)) WITHOUT ROWID;
CREATE INDEX full_group_recordings ON full_recording_group(release_group,recording);
CREATE TABLE full_isrc(recording INTEGER NOT NULL,isrc TEXT NOT NULL,PRIMARY KEY(recording,isrc)) WITHOUT ROWID;
CREATE TABLE full_genre_quarantine(genre INTEGER NOT NULL,recording INTEGER NOT NULL,reason TEXT NOT NULL,PRIMARY KEY(genre,recording)) WITHOUT ROWID;
CREATE VIEW expanded_recording_catalog AS SELECT g.mbid AS genre_mbid,g.tag,r.mbid AS recording_mbid,r.title,c.name AS credit,r.duration_ms,f.votes,
 CASE WHEN s.recording IS NOT NULL THEN 'signed_baseline' ELSE 'joint_snapshot_candidate' END AS evidence_status
 FROM full_recording_genre f JOIN full_genre g ON g.id=f.genre JOIN full_recording r ON r.id=f.recording
 LEFT JOIN full_credit c ON c.id=r.credit_id
 LEFT JOIN signed_recording_genre s ON s.genre=g.mbid AND s.recording=r.mbid;
CREATE VIEW expanded_group_catalog AS SELECT g.mbid AS genre_mbid,g.tag,a.mbid AS release_group_mbid,a.title,c.name AS credit,a.primary_type,a.first_year,a.first_month,a.first_day,t.votes
 FROM full_group_genre t JOIN full_genre g ON g.id=t.genre JOIN full_group a ON a.id=t.release_group LEFT JOIN full_credit c ON c.id=a.credit_id;
CREATE VIEW expanded_recording_source AS SELECT r.id AS recording,e.source,'direct_recording_identity' AS origin FROM full_recording r JOIN usable_edge e ON e.kind='recording' AND e.mbid=r.mbid
 UNION SELECT r.id,e.source,'exact_lead_artist_identity_only' FROM full_recording r JOIN full_credit_artist c ON c.credit=r.credit_id AND c.position=0 JOIN full_artist a ON a.id=c.artist JOIN usable_edge e ON e.kind='artist' AND e.mbid=a.mbid;
CREATE VIEW expanded_artist_context AS SELECT DISTINCT f.genre,n.artist
 FROM full_recording_genre f JOIN full_recording r ON r.id=f.recording JOIN full_credit_artist n ON n.credit=r.credit_id;
"""
WIDTH={"recording":9,"release_group":8,"artist":19,"artist_credit":7,"artist_credit_name":5,"isrc":5,"release_group_meta":7}
def rows(stream,name):
    for raw in stream:
        p=raw.rstrip(b"\n").split(b"\t")
        require(len(p)==WIDTH[name],"snapshot schema "+name)
        yield p
def optint(b):return None if b==b"\\N" else int(b)
def clean(b):return decode_text(b) if b!=b"\\N" else ""
def batched(db,sql,records):
    batch=[]
    for record in records:
        if record is None:continue
        batch.append(record)
        if len(batch)>=20000:
            db.executemany(sql,batch);batch.clear()
    db.executemany(sql,batch)
def count(db,sql):return db.execute(sql).fetchone()[0]
def materialize(db,derived):
    # w is the already verified compact workspace for the identical snapshot.
    db.create_function("uuid_blob",1,guid,deterministic=True)
    db.execute("CREATE TEMP TABLE group_tag(gid INTEGER NOT NULL,tag INTEGER NOT NULL,votes INTEGER NOT NULL,PRIMARY KEY(gid,tag)) WITHOUT ROWID")
    load_groups(db,derived)
    db.executescript("""
    INSERT INTO full_genre SELECT t.id,uuid_blob(g.gid),t.name FROM w.tag t JOIN w.workspace_genre g ON g.tag=t.name;
    CREATE TEMP TABLE joint(genre INTEGER NOT NULL,recording INTEGER NOT NULL,votes INTEGER NOT NULL,PRIMARY KEY(genre,recording)) WITHOUT ROWID;
    INSERT INTO joint SELECT f.tag,f.recording,f.votes FROM w.fast_association f
     WHERE f.votes>0 AND EXISTS(SELECT 1 FROM w.recording_release_group g JOIN group_tag t ON t.gid=g.release_group WHERE g.recording=f.recording AND t.tag=f.tag AND t.votes>0)
     AND NOT EXISTS(SELECT 1 FROM w.recording_release_group g JOIN group_tag t ON t.gid=g.release_group WHERE g.recording=f.recording AND t.tag=f.tag AND t.votes<0);
    INSERT INTO full_recording(id,mbid) SELECT i.id,uuid_blob(i.gid) FROM w.recording_identity i
     JOIN (SELECT DISTINCT recording FROM joint UNION SELECT i2.id FROM w.recording_identity i2 JOIN (SELECT DISTINCT recording FROM signed_recording_genre) s ON s.recording=uuid_blob(i2.gid)) a ON a.recording=i.id;
    INSERT INTO full_genre_quarantine SELECT j.genre,j.recording,'explicit genre contradiction: Transmission / acid house' FROM joint j JOIN full_genre g ON g.id=j.genre JOIN full_recording r ON r.id=j.recording
      WHERE g.tag='acid house' AND r.mbid=uuid_blob('4356bba2-853c-4ac0-b43f-c6e8f6bc9735');
    INSERT INTO full_recording_genre SELECT j.* FROM joint j WHERE NOT EXISTS(SELECT 1 FROM full_genre_quarantine q WHERE q.genre=j.genre AND q.recording=j.recording);
    -- Original signed rows are retained; do not turn expansion into a destructive change.
    INSERT OR IGNORE INTO full_recording_genre
      SELECT g.id,r.id,s.votes FROM signed_recording_genre s JOIN full_genre g ON g.mbid=s.genre JOIN full_recording r ON r.mbid=s.recording
      WHERE NOT EXISTS(SELECT 1 FROM full_genre_quarantine q WHERE q.genre=g.id AND q.recording=r.id);
    INSERT INTO full_recording_group SELECT w.recording,w.release_group FROM w.recording_release_group w JOIN full_recording r ON r.id=w.recording;
    INSERT INTO full_group(id,primary_type) SELECT g.release_group,g.primary_type FROM w.recording_release_group g JOIN full_recording r ON r.id=g.recording GROUP BY g.release_group,g.primary_type;
    -- Album/release group gets only its own direct positive tag, never a credit-derived tag.
    INSERT INTO full_group_genre SELECT t.tag,t.gid,t.votes FROM group_tag t JOIN full_genre g ON g.id=t.tag JOIN full_group a ON a.id=t.gid WHERE t.votes>0;
    """)
    return count(db,"SELECT COUNT(*) FROM joint")
def enrich(db,core,derived,scratch):
    rec={i:m for i,m in db.execute("SELECT id,mbid FROM full_recording")}
    groups={r[0] for r in db.execute("SELECT id FROM full_group")}
    # First scan retains only selected recordings/groups; spill credit and artist tables
    # because dump table order is not a dependency.
    for name,stream in tables(core,{"recording","release_group","artist_credit","artist_credit_name","artist","isrc"}):
        if name=="recording":
            def records():
                for p in rows(stream,name):
                    i=ident(p[0])
                    if i not in rec:continue
                    require(guid(p[1].decode("ascii"))==rec[i],"recording snapshot mismatch")
                    yield (clean(p[2]),ident(p[3]),optint(p[4]),i)
            batched(db,"UPDATE full_recording SET title=?,credit_id=?,duration_ms=? WHERE id=?",records())
        elif name=="release_group":
            def records():
                for p in rows(stream,name):
                    i=ident(p[0])
                    if i in groups:yield (guid(p[1].decode("ascii")),clean(p[2]),ident(p[3]),i)
            batched(db,"UPDATE full_group SET mbid=?,title=?,credit_id=? WHERE id=?",records())
        elif name=="isrc":
            def records():
                for p in rows(stream,name):
                    i=ident(p[1])
                    if i in rec and (code:=normalized_isrc(clean(p[2]))):yield(i,code)
            batched(db,"INSERT OR IGNORE INTO full_isrc VALUES(?,?)",records())
        else:
            with (scratch/name).open("wb") as f:shutil.copyfileobj(stream,f,1<<20)
        print("ARIA_DEPTH_CORE_TABLE",name,flush=True)
    require(count(db,"SELECT COUNT(*) FROM full_recording WHERE title IS NULL OR credit_id IS NULL")==0,"missing recording metadata")
    require(count(db,"SELECT COUNT(*) FROM full_group WHERE mbid IS NULL OR title IS NULL OR credit_id IS NULL")==0,"missing group metadata")
    db.execute("INSERT INTO full_credit(id) SELECT credit_id FROM full_recording UNION SELECT credit_id FROM full_group")
    credits={r[0] for r in db.execute("SELECT id FROM full_credit")}
    with (scratch/"artist_credit").open("rb") as stream:
        batched(db,"UPDATE full_credit SET name=?,expected_artists=? WHERE id=?",((clean(p[1]),int(p[2]),ident(p[0])) for p in rows(stream,"artist_credit") if ident(p[0]) in credits))
    (scratch/"artist_credit").unlink()
    with (scratch/"artist_credit_name").open("rb") as stream:
        batched(db,"INSERT INTO full_credit_artist VALUES(?,?,?,?,?)",((ident(p[0]),int(p[1]),ident(p[2]),clean(p[3]),clean(p[4])) for p in rows(stream,"artist_credit_name") if ident(p[0]) in credits))
    (scratch/"artist_credit_name").unlink()
    require(count(db,"SELECT COUNT(*) FROM full_credit WHERE name IS NULL OR expected_artists IS NULL")==0,"missing credit")
    require(not db.execute("SELECT 1 FROM full_credit c LEFT JOIN full_credit_artist a ON a.credit=c.id GROUP BY c.id HAVING COUNT(a.artist)!=c.expected_artists OR MIN(a.position)!=0 OR MAX(a.position)!=c.expected_artists-1 LIMIT 1").fetchone(),"incomplete full credit")
    db.execute("INSERT INTO full_artist(id) SELECT DISTINCT artist FROM full_credit_artist")
    artists={r[0] for r in db.execute("SELECT id FROM full_artist")}
    with (scratch/"artist").open("rb") as stream:
        batched(db,"UPDATE full_artist SET mbid=?,name=? WHERE id=?",((guid(p[1].decode("ascii")),clean(p[2]),ident(p[0])) for p in rows(stream,"artist") if ident(p[0]) in artists))
    (scratch/"artist").unlink()
    require(count(db,"SELECT COUNT(*) FROM full_artist WHERE mbid IS NULL OR name IS NULL")==0,"missing artist")
    for _,stream in tables(derived,{"release_group_meta"}):
        batched(db,"UPDATE full_group SET first_year=?,first_month=?,first_day=? WHERE id=?",((optint(p[2]),optint(p[3]),optint(p[4]),ident(p[0])) for p in rows(stream,"release_group_meta") if ident(p[0]) in groups))
    db.executescript("CREATE INDEX full_recording_credit_idx ON full_recording(credit_id); CREATE INDEX full_group_credit_idx ON full_group(credit_id);")
def build(a):
    m=read(a.manifest);receipt=read(a.workspace/"receipt.json")
    require(m["scope"]=="unified_offline_candidate_not_production" and m["snapshot"]==receipt["snapshot"]=="20261216-002810" and digest(a.database)==m["database_sha256"],"unified scope/digest")
    require(receipt["scope"]=="private_scratch_workspace_not_release" and digest(a.workspace/"projection.sqlite")==receipt["database_sha256"] and digest(a.core)==receipt["sources"]["mbdump.tar.bz2"] and digest(a.derived)==receipt["sources"]["mbdump-derived.tar.bz2"],"workspace evidence")
    require(not a.output.exists(),"output exists")
    shutil.copyfile(a.database,a.output)
    with sqlite3.connect(a.output) as db, tempfile.TemporaryDirectory(dir=a.output.parent) as td:
        db.execute("PRAGMA journal_mode=OFF");db.execute("PRAGMA synchronous=OFF");db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-65536")
        db.execute("ATTACH DATABASE ? AS w",((a.workspace/"projection.sqlite").resolve().as_uri()+"?mode=ro&immutable=1",))
        db.executescript(SCHEMA)
        joint=materialize(db,a.derived)
        print("ARIA_DEPTH_JOINT",joint,flush=True)
        enrich(db,a.core,a.derived,Path(td))
        stats={"joint_pairs_before_quarantine":joint,"full_recordings":count(db,"SELECT COUNT(*) FROM full_recording"),"full_artists":count(db,"SELECT COUNT(*) FROM full_artist"),"recording_genre_pairs":count(db,"SELECT COUNT(*) FROM full_recording_genre"),"recording_genres":count(db,"SELECT COUNT(DISTINCT genre) FROM full_recording_genre"),
        "release_groups":count(db,"SELECT COUNT(*) FROM full_group"),"group_genre_pairs":count(db,"SELECT COUNT(*) FROM full_group_genre"),"recording_group_pairs":count(db,"SELECT COUNT(*) FROM full_recording_group"),"recordings_with_isrc":count(db,"SELECT COUNT(DISTINCT recording) FROM full_isrc"),"genre_quarantine":count(db,"SELECT COUNT(*) FROM full_genre_quarantine")}
        require(joint==3476477 and stats["full_recordings"]>1500000 and stats["recording_genres"]>=997 and stats["release_groups"]>0 and stats["full_artists"]>10659,"unexpected incomplete full depth")
        require(count(db,"SELECT COUNT(*) FROM signed_recording_genre s JOIN full_genre g ON g.mbid=s.genre JOIN full_recording r ON r.mbid=s.recording")==count(db,"SELECT COUNT(*) FROM signed_recording_genre"),"missing signed baseline identity")
        # Genre-specific counts are actual database rows, not samples.
        controls=[dict(tag=t,recordings=n) for t,n in db.execute("SELECT g.tag,COUNT(*) FROM full_recording_genre f JOIN full_genre g ON g.id=f.genre GROUP BY g.tag ORDER BY g.tag")]
        group_counts=dict(db.execute("SELECT g.tag,COUNT(*) FROM full_group_genre f JOIN full_genre g ON g.id=f.genre GROUP BY g.tag"))
        artist_counts=dict(db.execute("SELECT g.tag,COUNT(*) FROM expanded_artist_context a JOIN full_genre g ON g.id=a.genre GROUP BY g.tag"))
        for r in controls:r.update(release_groups=group_counts.get(r["tag"],0),credited_artists=artist_counts.get(r["tag"],0))
        manifest={"schema":1,"scope":"expanded_unified_offline_candidate_not_production","snapshot":m["snapshot"],"unified_sha256":m["database_sha256"],"inputs":receipt["sources"],"counts":stats,"per_genre":controls,"attribution":m["attribution"],"limitations":["No new provider availability verification; source identities and genre claims retain provenance","Joint recording and official group positive tags for new recording candidates, signed baseline retained separately","Artist context is a recording credit, not a genre admission","No playback or production publication"]}
        db.execute("INSERT INTO meta VALUES(?,?)",("expanded_manifest",json.dumps(manifest,sort_keys=True)))
        db.commit()
        require(db.execute("PRAGMA main.quick_check").fetchone()==("ok",),"database integrity")
    manifest["database_sha256"]=digest(a.output)
    a.summary.write_text(json.dumps(manifest,ensure_ascii=False,sort_keys=True)+"\n")
    print("ARIA_EXPANDED_INDEX",json.dumps(stats,sort_keys=True))
    print("ARIA_EXPANDED_CONTROLS",json.dumps([r for r in controls if r["tag"] in {"death metal","technical death metal","progressive death metal","progressive metal","djent","v-pop","vocal jazz","thrash metal","melodic death metal"}],sort_keys=True))
def main():
    p=argparse.ArgumentParser()
    for k in ("database","manifest","workspace","core","derived","output","summary"):p.add_argument("--"+k,type=Path,required=True)
    build(p.parse_args())
if __name__=="__main__":main()
