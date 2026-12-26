#!/usr/bin/env python3
"""Recover native Discogs artist IDs from already-proven MusicBrainz URL hashes.
Authenticated snapshot only; never query Discogs or match artist names."""
import argparse,hashlib,json,re,sqlite3
from pathlib import Path
from urllib.parse import urlsplit
from aria_source_index import digest,read,require
from catalog_recording_tag_global_eligibility import tables
PROOF_SCHEMA="""
CREATE TABLE dc_artist_link_proof(id INTEGER NOT NULL,mbid BLOB NOT NULL,link_hash BLOB NOT NULL,PRIMARY KEY(id,mbid,link_hash)) WITHOUT ROWID;
"""
def native_artist(raw):
    try:
        u=urlsplit(raw.decode("utf-8"))
        if u.scheme not in ("http","https") or u.hostname not in ("discogs.com","www.discogs.com") or u.username or u.password or u.port or u.query or u.fragment:return None
        if any(ord(c)<32 or ord(c)==127 for c in raw.decode("utf-8")):return None
        m=re.fullmatch(r"/(?:[a-z]{2}/)?artist/([1-9][0-9]{0,18})(?:-[^/]+)?/?",u.path)
        return int(m[1]) if m and int(m[1])<=2**63-1 else None
    except (ValueError,UnicodeError):return None
def recover(db,edges,stream):
    for line in stream:
        p=line.rstrip(b"\n").split(b"\t")
        require(len(p)==5,"MusicBrainz URL schema changed")
        raw=p[2]
        if b"discogs.com/" not in raw:continue
        h=hashlib.sha256(raw).digest()
        mbids=edges.get(h)
        if not mbids:continue
        aid=native_artist(raw)
        if aid is None:continue
        db.executemany("INSERT OR IGNORE INTO dc_artist_link_proof VALUES(?,?,?)",((aid,m,h) for m in mbids))
def resolve(db):
    db.execute("CREATE TABLE dc_artist_bridge(id INTEGER PRIMARY KEY,mbid BLOB NOT NULL)")
    db.execute("INSERT INTO dc_artist_bridge SELECT id,MIN(mbid) FROM dc_artist_link_proof GROUP BY id HAVING COUNT(DISTINCT mbid)=1")
def main():
    p=argparse.ArgumentParser()
    for key in ("base","base-manifest","core","database","manifest"):p.add_argument("--"+key,type=Path,required=True)
    a=p.parse_args();base=read(a.base_manifest);core=digest(a.core)
    require(base["scope"]=="expanded_unified_offline_candidate_not_production" and digest(a.base)==base["database_sha256"] and core==base["inputs"]["mbdump.tar.bz2"],"bridge input provenance")
    require(not a.database.exists(),"output exists")
    with sqlite3.connect(a.base.resolve().as_uri()+"?mode=ro&immutable=1",uri=True) as source:
        edges={}
        for h,m in source.execute("SELECT DISTINCT link_hash,mbid FROM edge WHERE source='discogs' AND kind='artist' AND origin IN ('mb_core_equivalence_link:discogs','mb_core_equivalence_link:other databases')"):
            edges.setdefault(h,set()).add(m)
    with sqlite3.connect(a.database) as out:
        out.executescript(PROOF_SCHEMA)
        for name,stream in tables(a.core,{"url"}):recover(out,edges,stream)
        resolve(out);out.commit()
        counts={"source_url_hashes":len(edges),"parsed_proofs":out.execute("SELECT COUNT(*) FROM dc_artist_link_proof").fetchone()[0],"unique_artist_links":out.execute("SELECT COUNT(*) FROM dc_artist_bridge").fetchone()[0],"conflicted_artist_ids":out.execute("SELECT COUNT(*) FROM (SELECT id FROM dc_artist_link_proof GROUP BY id HAVING COUNT(DISTINCT mbid)>1)").fetchone()[0]}
        require(counts["unique_artist_links"]>0 and out.execute("PRAGMA quick_check").fetchone()==("ok",),"no exact source links or invalid bridge")
    doc={"scope":"discogs_artist_url_hash_bridge_not_recording_identity","snapshot":base["snapshot"],"base_database_sha256":base["database_sha256"],"core_sha256":core,"database_sha256":digest(a.database),"counts":counts}
    a.manifest.write_text(json.dumps(doc,sort_keys=True)+"\n");print("ARIA_DISCOGS_ARTIST_BRIDGE",json.dumps(counts,sort_keys=True),flush=True)
if __name__=="__main__":main()
