#!/usr/bin/env python3
"""Extract verified MusicBrainz release-format evidence independently of genre.
Keep secondary types and explicit edition relationships separate. The core
snapshot's distinct release UUIDs, not title or date heuristics, identify editions.
No playback, artwork, or new genre assignments are created.
"""
import argparse,collections,json,sqlite3,shutil,tempfile
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,require
from catalog_recording_tag_global_eligibility import tables,ident,fields
from aria_index_depth import clean,batched

WIDTH={"release_group_secondary_type":6,"release_group_secondary_type_join":3,
       "l_release_release":9,"release_country":5,"release_unknown_country":4}
TARGETS={"compilation","live","remix"}
def shaped(stream,name):
    for ix,raw in enumerate(stream,1):
        p=raw.rstrip(b"\n").split(b"\t")
        require(len(p)==WIDTH[name],f"schema {name} #{ix}")
        yield p
def uid(raw):return UUID(raw.decode("ascii")).bytes
def optional(raw):return None if raw==b"\\N" else int(raw)
def classify_types(labels):
    # Independently typed shelves, with overlap allowed where officially multi-typed.
    # Standard albums/singles must not admit any explicit special type.
    return sorted(set(x.casefold() for x in labels)&TARGETS)
def relation_kind(name):
    # Preserve exact source vocabulary as evidence. A remaster is not by itself
    # proof of a reissue. Do not assign direction until observed phrases are checked.
    value=name.casefold().strip()
    return value if value in {"reissue","remaster"} else None

SCHEMA="""
CREATE TABLE group_identity(id INTEGER PRIMARY KEY,mbid BLOB NOT NULL UNIQUE,primary_type INTEGER);
CREATE TABLE type(id INTEGER PRIMARY KEY,label TEXT NOT NULL);
CREATE TABLE group_type(group_id INTEGER NOT NULL,type_id INTEGER NOT NULL,PRIMARY KEY(group_id,type_id)) WITHOUT ROWID;
CREATE TABLE relationship_type(id INTEGER PRIMARY KEY,name TEXT,forward_phrase TEXT,reverse_phrase TEXT,gid BLOB);
CREATE TABLE edge(link_id INTEGER NOT NULL,entity0 INTEGER NOT NULL,entity1 INTEGER NOT NULL,PRIMARY KEY(link_id,entity0,entity1)) WITHOUT ROWID;
CREATE TABLE edition(id INTEGER PRIMARY KEY,mbid BLOB NOT NULL UNIQUE,group_id INTEGER,status INTEGER,title TEXT,credit INTEGER);
CREATE TABLE status(id INTEGER PRIMARY KEY,name TEXT);
CREATE TABLE edition_date(edition INTEGER NOT NULL,year INTEGER,month INTEGER,day INTEGER);
CREATE VIEW explicit_group_forms AS SELECT g.mbid group_mbid,t.label type FROM group_type j JOIN group_identity g ON g.id=j.group_id JOIN type t ON t.id=j.type_id;
"""
def run(core,db,stage):
    wanted={"release_group","release_group_secondary_type","release_group_secondary_type_join","link_type","link","l_release_release","release","release_status","release_country","release_unknown_country"}
    saved={"link","l_release_release","release","release_country","release_unknown_country"}
    db.executescript(SCHEMA)
    for name,stream in tables(core,wanted):
        if name in saved:
            with (stage/name).open("wb") as out:shutil.copyfileobj(stream,out,1024*1024)
        elif name=="release_group":
            batched(db,"INSERT INTO group_identity VALUES(?,?,?)",((ident(p[0]),uid(p[1]),optional(p[4])) for p in fields(stream,name)))
        elif name=="release_group_secondary_type":
            batched(db,"INSERT INTO type VALUES(?,?)",((ident(p[0]),clean(p[1])) for p in shaped(stream,name)))
        elif name=="release_group_secondary_type_join":
            batched(db,"INSERT INTO group_type VALUES(?,?)",((ident(p[0]),ident(p[1])) for p in shaped(stream,name)))
        elif name=="release_status":
            batched(db,"INSERT INTO status VALUES(?,?)",((ident(p[0]),clean(p[1])) for p in fields(stream,name)))
        elif name=="link_type":
            inventory=[]
            for raw in stream:
                p=raw.rstrip(b"\n").split(b"\t")
                require(len(p)>=11,"link type schema")
                if p[4]==p[5]==b"release":
                    inventory.append((ident(p[0]),clean(p[6]),clean(p[8]),clean(p[9]),uid(p[3])))
            db.executemany("INSERT INTO relationship_type VALUES(?,?,?,?,?)",inventory)
        db.commit()
        print("ARIA_RELEASE_EVIDENCE_TABLE",name,flush=True)
    forms=dict(db.execute("SELECT t.label,count(*) FROM group_type j JOIN type t ON t.id=j.type_id GROUP BY t.label"))
    require(TARGETS.issubset({s.casefold() for s in forms}),"missing secondary form evidence")
    require(db.execute("SELECT count(*) FROM group_type j LEFT JOIN group_identity g ON g.id=j.group_id LEFT JOIN type t ON t.id=j.type_id WHERE g.id IS NULL OR t.id IS NULL").fetchone()[0]==0,"orphan group/type")
    relation_types={i:relation_kind(n) for i,n in db.execute("SELECT id,name FROM relationship_type") if relation_kind(n)}
    # Link rows can occur before link types in the tar; defer selection.
    db.execute("CREATE TABLE selected_link(id INTEGER PRIMARY KEY,type_id INTEGER NOT NULL)")
    with (stage/"link").open("rb") as f:
        def selected():
            for raw in f:
                p=raw.rstrip(b"\n").split(b"\t")
                require(len(p)>=2,"link schema")
                typ=ident(p[1])
                if typ in relation_types:yield ident(p[0]),typ
        batched(db,"INSERT INTO selected_link VALUES(?,?)",selected())
    (stage/"link").unlink()
    link_ids={i for i, in db.execute("SELECT id FROM selected_link")}
    with (stage/"l_release_release").open("rb") as f:
        batched(db,"INSERT INTO edge VALUES(?,?,?)",((ident(p[1]),ident(p[2]),ident(p[3])) for p in shaped(f,"l_release_release") if ident(p[1]) in link_ids))
    (stage/"l_release_release").unlink()
    editions={i for i, in db.execute("SELECT entity0 FROM edge UNION SELECT entity1 FROM edge")}
    with (stage/"release").open("rb") as f:
        batched(db,"INSERT INTO edition VALUES(?,?,?,?,?,?)",((ident(p[0]),uid(p[1]),ident(p[4]),optional(p[5]),clean(p[2]),ident(p[3])) for p in fields(f,"release") if ident(p[0]) in editions))
    (stage/"release").unlink()
    for name,index in (("release_country",2),("release_unknown_country",1)):
        with (stage/name).open("rb") as f:
            batched(db,"INSERT INTO edition_date VALUES(?,?,?,?)",((ident(p[0]),optional(p[index]),optional(p[index+1]),optional(p[index+2])) for p in shaped(f,name) if ident(p[0]) in editions))
        (stage/name).unlink()
    db.execute("CREATE INDEX edition_date_owner ON edition_date(edition)")
    db.execute("""CREATE VIEW typed_edition_relations AS SELECT t.name,t.forward_phrase,t.reverse_phrase,
      a.mbid entity0_mbid,b.mbid entity1_mbid,ga.mbid entity0_group_mbid,gb.mbid entity1_group_mbid,
      sa.name entity0_status,sb.name entity1_status,a.title entity0_title,b.title entity1_title
      FROM edge e JOIN selected_link l ON l.id=e.link_id JOIN relationship_type t ON t.id=l.type_id
      JOIN edition a ON a.id=e.entity0 JOIN edition b ON b.id=e.entity1
      JOIN group_identity ga ON ga.id=a.group_id JOIN group_identity gb ON gb.id=b.group_id
      LEFT JOIN status sa ON sa.id=a.status LEFT JOIN status sb ON sb.id=b.status""")
    db.commit()
    counts=dict(forms=forms,group_identities=db.execute("SELECT count(*) FROM group_identity").fetchone()[0],
        typed_groups=db.execute("SELECT count(DISTINCT group_id) FROM group_type").fetchone()[0],
        relationship_inventory=[dict(name=n,forward=f,reverse=r) for n,f,r in db.execute("SELECT name,forward_phrase,reverse_phrase FROM relationship_type ORDER BY name")],
        edition_relations=[dict(name=n,forward=f,reverse=r,total=c,same_group=s) for n,f,r,c,s in db.execute("SELECT name,forward_phrase,reverse_phrase,count(*),sum(entity0_group_mbid=entity1_group_mbid) FROM typed_edition_relations GROUP BY name,forward_phrase,reverse_phrase")],
        edition_dates=db.execute("SELECT count(*) FROM edition_date").fetchone()[0])
    require(db.execute("PRAGMA quick_check").fetchone()==("ok",),"format evidence integrity")
    return counts
def main():
    p=argparse.ArgumentParser()
    p.add_argument("--snapshot",required=True);p.add_argument("--core",type=Path,required=True);p.add_argument("--sha256",required=True);p.add_argument("--database",type=Path,required=True);p.add_argument("--manifest",type=Path,required=True)
    a=p.parse_args()
    require(digest(a.core)==a.sha256 and not a.database.exists(),"snapshot lineage or output")
    with tempfile.TemporaryDirectory(dir=a.database.parent) as td,sqlite3.connect(a.database) as db:
        db.executescript("PRAGMA journal_mode=OFF;PRAGMA synchronous=OFF;PRAGMA temp_store=FILE;PRAGMA cache_size=-131072;")
        counts=run(a.core,db,Path(td))
    proof=dict(scope="explicit_release_format_metadata_not_genre_assignments",snapshot=a.snapshot,core_sha256=a.sha256,database_sha256=digest(a.database),counts=counts)
    a.manifest.write_text(json.dumps(proof,ensure_ascii=True,sort_keys=True)+"\n")
    print("ARIA_RELEASE_FORMAT_EVIDENCE "+json.dumps(counts,ensure_ascii=True,sort_keys=True),flush=True)
if __name__=="__main__":main()
