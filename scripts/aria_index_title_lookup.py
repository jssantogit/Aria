#!/usr/bin/env python3
"""Precomputed exact title/credit lookup for all source recordings.
No automatic equivalence, no genre inference, no provider or playback calls.
The auxiliary lookup is bound to the proven ten-component generation, and uses
a separate read-only connection with base/aliases/lookup, not an 11th attachment.
"""
import argparse,hashlib,json,sqlite3
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,read,require
from aria_index_recording_aliases import title_key
from aria_index_entity_query import parse_uuid
from aria_index_query_bank import stable_json

SCHEMA="""
CREATE TABLE recording_search(recording INTEGER PRIMARY KEY,title_key TEXT NOT NULL);
CREATE TABLE artist_search(artist INTEGER PRIMARY KEY,name_key TEXT NOT NULL);
CREATE TABLE credit_search(credit INTEGER PRIMARY KEY,name_key TEXT NOT NULL);
"""
INDEXES="""
CREATE INDEX recording_search_title ON recording_search(title_key,recording);
CREATE INDEX artist_search_name ON artist_search(name_key,artist);
CREATE INDEX credit_search_name ON credit_search(name_key,credit);
"""
def rows(db,table,field):
    for r in db.execute(f"SELECT id,{field} FROM base.{table} ORDER BY id"):
        yield r[0],title_key(r[1] or "")
def materialize(db):
    db.executescript(SCHEMA)
    for table,field,target in (("disc_recording","title","recording_search"),("disc_artist","name","artist_search"),("disc_credit","name","credit_search")):
        db.executemany(f"INSERT INTO {target} VALUES(?,?)",rows(db,table,field))
        db.commit()
    db.executescript(INDEXES);db.commit()
    counts={}
    for table,target,key in (("disc_recording","recording_search","title_key"),("disc_artist","artist_search","name_key"),("disc_credit","credit_search","name_key")):
        n=db.execute(f"SELECT COUNT(*) FROM base.{table}").fetchone()[0]
        m=db.execute(f"SELECT COUNT(*) FROM {target}").fetchone()[0]
        require(n==m,"incomplete normalization")
        counts[target]=m;counts[target+"_empty"]=db.execute(f"SELECT COUNT(*) FROM {target} WHERE {key}=''").fetchone()[0]
    return counts
def attach_verified(db,root,receipt,k):
    c=receipt["components"][k];folder=root/k;path=folder/c["filename"]
    require(digest(path)==c["database_sha256"] and digest(folder/"manifest.json")==c["manifest_sha256"],"source lineage: "+k)
    db.execute("ATTACH DATABASE ? AS "+k,(path.resolve().as_uri()+"?mode=ro&immutable=1",))
def open_lookup(root,receipt_path,lookup_path,manifest_path):
    m=read(receipt_path);l=read(manifest_path)
    require(m["scope"]=="ten_component_logical_source_package_proof_not_deployed" and m["complete"],"full package proof")
    require(l["scope"]=="exact_title_credit_candidate_lookup_not_identity_grant" and l["generation"]==m["generation"] and
      l["full_package_proof_sha256"]==digest(receipt_path) and l["database_sha256"]==digest(lookup_path),"lookup lineage")
    db=sqlite3.connect(":memory:");db.row_factory=sqlite3.Row
    try:
        for k in ("base","aliases"):attach_verified(db,root,m,k)
        db.execute("ATTACH DATABASE ? AS search",(lookup_path.resolve().as_uri()+"?mode=ro&immutable=1",))
        db.execute("PRAGMA query_only=ON")
        return db,m
    except Exception:db.close();raise
def norm(value):
    require(type(value)==str and 0<len(value)<=1024,"invalid search text")
    k=title_key(value);require(bool(k),"empty normalized search");return k
def cursor_key(cursor,bound):
    if cursor is None:return 0
    require(isinstance(cursor,dict) and all(cursor.get(k)==v for k,v in bound.items()),"foreign or stale search cursor")
    k=cursor.get("key");require(type(k)==int and 0<k<2**63,"invalid search cursor");return k
def artists_by_name(db,m,name,limit=50,cursor=None):
    key=norm(name);require(type(limit)==int and 1<=limit<=100,"page size")
    bound=dict(generation=m["generation"],lookup="artist_name",name_key=key)
    after=cursor_key(cursor,bound)
    # Exact canonical name and source aliases; historical/search hints are evidence only.
    rs=db.execute("""WITH candidates AS (
      SELECT artist AS id,1 AS canonical,0 AS alias FROM search.artist_search WHERE name_key=? AND artist>?
      UNION ALL SELECT entity_id,0,1 FROM aliases.mb_explicit_alias WHERE kind='artist' AND title_key=? AND entity_id>?
    ), ranked AS (SELECT id,MAX(canonical) canonical,MAX(alias) alias FROM candidates GROUP BY id)
    SELECT a.id,a.mbid,a.name,r.canonical,r.alias FROM ranked r JOIN base.disc_artist a ON a.id=r.id ORDER BY a.id LIMIT ?""",
    (key,after,key,after,limit+1)).fetchall()
    return dict(bound,rows=[dict(identity=dict(namespace="musicbrainz_artist",id=str(UUID(bytes=x["mbid"]))),name=x["name"],canonical_name=bool(x["canonical"]),source_alias=bool(x["alias"]),evidence="name_candidate_not_artist_identity") for x in rs[:limit]],
      next=dict(bound,key=rs[limit-1]["id"]) if len(rs)>limit else None)
def recordings_by_artist_title(db,m,artist_mbid,title,limit=50,cursor=None):
    aid,raw=parse_uuid(artist_mbid);q=norm(title);require(type(limit)==int and 1<=limit<=100,"page size")
    artist=db.execute("SELECT id,name FROM base.disc_artist WHERE mbid=?",(raw,)).fetchone();require(artist is not None,"unknown artist")
    akey=title_key(artist["name"] or "")
    # A repeated artist prefix is a separate exact-query variant, never a destructive
    # rewrite of the original. Do not strip remaster/live/version or other qualifiers.
    keys=[q]
    variant=q
    for _ in range(2):
        if not akey or not variant.startswith(akey+" ") or len(variant)<=len(akey)+1:break
        variant=variant[len(akey)+1:];keys.append(variant)
    if akey and not q.startswith(akey+" "):keys.append(akey+" "+q)
    keys=list(dict.fromkeys(keys))
    bound=dict(generation=m["generation"],lookup="artist_title",artist=aid,title_key=q)
    after=cursor_key(cursor,bound)
    marks=",".join("?" for _ in keys)
    sql=f"""WITH candidates AS (
      SELECT recording AS id,title_key AS key,1 AS canonical,0 AS alias,0 AS edition FROM search.recording_search WHERE title_key IN ({marks}) AND recording>?
      UNION ALL SELECT entity_id,title_key,0,1,0 FROM aliases.mb_explicit_alias WHERE kind='recording' AND title_key IN ({marks}) AND entity_id>?
      UNION ALL SELECT recording,title_key,0,0,1 FROM aliases.mb_recording_edition_title WHERE title_key IN ({marks}) AND recording>?
    ), grouped AS (
      SELECT id,MAX(key=?) AS exact_query,MAX(canonical) AS canonical,MAX(alias) AS alias,MAX(edition) AS edition FROM candidates GROUP BY id
    )
    SELECT r.id,r.mbid,r.title,c.name AS credit,r.duration_ms,g.exact_query,g.canonical,g.alias,g.edition
    FROM grouped g JOIN base.disc_recording r ON r.id=g.id JOIN base.disc_credit c ON c.id=r.credit_id
    WHERE r.is_video=0 AND EXISTS(SELECT 1 FROM base.disc_credit_artist ca WHERE ca.credit=r.credit_id AND ca.artist=?)
    ORDER BY r.id LIMIT ?"""
    rs=db.execute(sql,(*keys,after,*keys,after,*keys,after,q,artist["id"],limit+1)).fetchall()
    result=[]
    for x in rs[:limit]:
        result.append(dict(identity=dict(namespace="musicbrainz_recording",id=str(UUID(bytes=x["mbid"]))),title=x["title"],credit=x["credit"],duration_ms=x["duration_ms"],
            matched_original_normalized_title=bool(x["exact_query"]),canonical_title_evidence=bool(x["canonical"]),source_alias_evidence=bool(x["alias"]),edition_title_evidence=bool(x["edition"]),
            evidence="exact_artist_credit_and_normalized_title_candidate_not_recording_equivalence"))
    return dict(bound,rows=result,next=dict(bound,key=rs[limit-1]["id"]) if len(rs)>limit else None)
def main():
    p=argparse.ArgumentParser()
    for k in ("root","receipt","database","manifest"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args();m=read(a.receipt)
    require(m["scope"]=="ten_component_logical_source_package_proof_not_deployed" and m["complete"],"full generation proof required")
    require(not a.database.exists(),"output already exists")
    with sqlite3.connect(a.database) as db:
        db.execute("PRAGMA journal_mode=OFF");db.execute("PRAGMA synchronous=OFF");db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-524288")
        for k in ("base","aliases"):attach_verified(db,a.root,m,k)
        counts=materialize(db)
        require(db.execute("PRAGMA main.quick_check").fetchone()==("ok",),"lookup integrity")
    doc=dict(scope="exact_title_credit_candidate_lookup_not_identity_grant",generation=m["generation"],full_package_proof_sha256=digest(a.receipt),
        database_sha256=digest(a.database),counts=counts,limitations=["Normalized NFKC/casefold source titles retain qualifiers; empty normalized keys kept in inventory, not searchable","Exact artist UUID credit required for recording candidates; artist name is candidate retrieval only","Source alias including historical and search hint is context, never equality; repeated artist prefix variant distinct from original title"])
    a.manifest.write_text(json.dumps(doc,sort_keys=True)+"\n");print("ARIA_TITLE_LOOKUP_COUNTS",json.dumps(doc,sort_keys=True),flush=True)
if __name__=="__main__":main()
