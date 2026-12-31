#!/usr/bin/env python3
import argparse,json
from pathlib import Path
from uuid import UUID
from aria_source_index import require,read,digest
from aria_index_title_lookup import open_lookup,artists_by_name,recordings_by_artist_title

def all_pages(fn):
    seen=set();rows=[];cursor=None
    while True:
        p=fn(cursor)
        for row in p["rows"]:
            k=row["identity"]["id"];require(k not in seen,"duplicate candidate");seen.add(k);rows.append(row)
        old=cursor;cursor=p["next"]
        require(cursor is None or cursor!=old,"nonadvancing cursor")
        if cursor is None:return rows

def main():
    p=argparse.ArgumentParser()
    for k in ("root","receipt","database","manifest","report"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args();db,m=open_lookup(a.root,a.receipt,a.database,a.manifest)
    try:
        haken=all_pages(lambda c:artists_by_name(db,m,"Haken",10,c))
        mbid="0246a3fd-a254-416d-8cd2-e31da4ac6f59"
        require(any(x["identity"]["id"]==mbid for x in haken),"Haken exact source artist absent")
        r=db.execute("""SELECT r.mbid,r.title FROM base.disc_recording r JOIN base.disc_credit_artist ca ON ca.credit=r.credit_id
         JOIN base.disc_artist a ON a.id=ca.artist WHERE a.mbid=? AND r.is_video=0 AND r.title!='' ORDER BY r.id LIMIT 1""",(UUID(mbid).bytes,)).fetchone()
        require(r is not None,"direct recording control")
        rid=str(UUID(bytes=r["mbid"]));title=r["title"]
        direct=all_pages(lambda c:recordings_by_artist_title(db,m,mbid,title,10,c))
        prefixed=all_pages(lambda c:recordings_by_artist_title(db,m,mbid,"Haken "+title,10,c))
        require(any(x["identity"]["id"]==rid and x["matched_original_normalized_title"] for x in direct),"canonical title source absent")
        require(any(x["identity"]["id"]==rid for x in prefixed),"artist prefix variant lost exact source recording")
        newjeans=all_pages(lambda c:artists_by_name(db,m,"NewJeans",10,c))
        example=[]
        for v in newjeans:
            aid=v["identity"]["id"]
            original=all_pages(lambda c:recordings_by_artist_title(db,m,aid,"Get Up",10,c))
            repeated=all_pages(lambda c:recordings_by_artist_title(db,m,aid,"NewJeans NewJeans Get Up",10,c))
            example.append(dict(artist=aid,source_name=v["name"],direct_candidates=len(original),repeated_prefix_candidates=len(repeated),intersection=len({x["identity"]["id"] for x in original}&{x["identity"]["id"] for x in repeated})))
        doc=dict(scope="title_lookup_real_source_candidate_proof_not_identity_grant",generation=m["generation"],lookup_manifest_sha256=digest(a.manifest),
           counts=read(a.manifest)["counts"],haken_artist_candidates=len(haken),haken_recording_candidates=len(direct),haken_prefixed_candidates=len(prefixed),newjeans_controls=example)
        a.report.write_text(json.dumps(doc,sort_keys=True)+"\n");print("ARIA_TITLE_LOOKUP_PROOF",json.dumps(doc,sort_keys=True),flush=True)
    finally:db.close()
if __name__=="__main__":main()
