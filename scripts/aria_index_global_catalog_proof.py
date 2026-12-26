#!/usr/bin/env python3
"""Actual global catalog page proof against exact full-package base and editions."""
import argparse,json,sqlite3
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,read,require
from aria_index_global_catalog_query import page_catalog,get_catalog_entity
from aria_index_query_bank import stable_json

SOURCES={
 "recordings":("base.disc_recording","id","is_video=0"),
 "videos":("base.disc_recording","id","is_video=1"),
 "artists":("base.disc_artist","id","1"),
 "release_groups":("base.disc_group","id","1"),
 "discogs_artists":("base.dc_artist","id","1"),
 "discogs_releases":("base.dc_release","id","1"),
 "discogs_titles":("base.dc_candidate","artist_id,title_key","1"),
 "official_editions":("editions.edition","id","1")
}
def main():
    p=argparse.ArgumentParser()
    for k in ("root","receipt","report"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args();m=read(a.receipt)
    require(m["scope"]=="ten_component_logical_source_package_proof_not_deployed" and m["complete"],"full package receipt")
    db=sqlite3.connect(":memory:");db.row_factory=sqlite3.Row
    try:
        for k in ("base","editions"):
            c=m["components"][k];folder=a.root/k;path=folder/c["filename"]
            require(digest(path)==c["database_sha256"] and digest(folder/"manifest.json")==c["manifest_sha256"],"exact full package component: "+k)
            db.execute("ATTACH DATABASE ? AS "+k,(path.resolve().as_uri()+"?mode=ro&immutable=1",))
        db.execute("PRAGMA query_only=ON")
        checks={}
        for section,(table,key,where) in SOURCES.items():
            n=db.execute(f"SELECT COUNT(*) FROM {table} WHERE {where}").fetchone()[0]
            require(n>200,"actual catalog control absent")
            first=page_catalog(db,m,section,100);second=page_catalog(db,m,section,100,first["next"])
            rows=first["rows"]+second["rows"]
            require(len(rows)==200 and len({stable_json(r["identity"]) for r in rows})==200,"first pages")
            order=" DESC,".join(key.split(","))+" DESC"
            tail_keys=[list(r) for r in db.execute(f"SELECT {key} FROM {table} WHERE {where} ORDER BY {order} LIMIT 24")]
            tail_key=tail_keys[-1];cursor=dict(generation=m["generation"],catalog_section=section,key=tail_key)
            last=page_catalog(db,m,section,100,cursor)
            require(last["next"] is None and len(last["rows"])==23,"deep cursor tail not exhausted")
            require(get_catalog_entity(db,m,rows[0]["identity"])==rows[0] and get_catalog_entity(db,m,last["rows"][-1]["identity"])==last["rows"][-1],"native identity lookup")
            require(len({stable_json(r["identity"]) for r in last["rows"]})==23,"duplicate tail identity")
            checks[section]=dict(source_rows=n,first_rows=len(rows),deep_tail_rows=23,deep_tail_exhausted=True)
        v=db.execute("""SELECT r.mbid FROM base.disc_recording r WHERE r.is_video=0 AND NOT EXISTS(
          SELECT 1 FROM base.global_direct_genre g WHERE g.entity='recording' AND g.entity_id=r.id AND g.votes>0) LIMIT 1""").fetchone()
        require(v is not None,"missing unclassified control")
        # Verify a row without positive genre evidence is discoverable even though it has no route.
        identity=dict(namespace="musicbrainz_recording",id=str(UUID(bytes=v[0])))
        row=get_catalog_entity(db,m,identity);require(row is not None,"unclassified recording not accessible")
        doc=dict(scope="global_native_catalog_access_proof_not_deployed",generation=m["generation"],components={k:m["components"][k] for k in ("base","editions")},
          checks=checks,unclassified_recording_identity=identity,full_package_proof_sha256=digest(a.receipt))
        a.report.write_text(json.dumps(doc,sort_keys=True)+"\n")
        print("ARIA_GLOBAL_CATALOG_PROOF",json.dumps(doc,sort_keys=True),flush=True)
    finally:db.close()
if __name__=="__main__":main()
