#!/usr/bin/env python3
"""Add authenticated artist inference to a single expanded discography DB."""
import argparse,json,sqlite3
from pathlib import Path
from aria_source_index import read,digest,require
from aria_index_artist_genre import SCHEMA
def main():
    p=argparse.ArgumentParser()
    for k in ("database","manifest","inference","inference-manifest"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args();m=read(a.manifest);i=read(a.inference_manifest)
    require(m["scope"]=="expanded_unified_discographies_offline_candidate_not_production" and digest(a.database)==m["database_sha256"],"invalid discography candidate")
    require(i["scope"]=="artist_genre_inference_from_recording_evidence_not_recording_grants" and digest(a.inference)==i["database_sha256"] and i["source_database_sha256"]==m["expanded_sha256"] and i["snapshot"]==m["snapshot"],"inference provenance")
    before=m["database_sha256"]
    with sqlite3.connect(a.database) as db:
        db.execute("PRAGMA journal_mode=OFF");db.execute("PRAGMA synchronous=OFF")
        db.execute("ATTACH DATABASE ? AS inf",(a.inference.resolve().as_uri()+"?mode=ro&immutable=1",))
        db.executescript(SCHEMA)
        db.execute("INSERT INTO inferred_artist_genre SELECT * FROM inf.inferred_artist_genre")
        expected=i["counts"]["predominant_pairs"]+i["counts"]["secondary_pairs"]
        require(db.execute("SELECT COUNT(*) FROM inferred_artist_genre").fetchone()[0]==expected,"inference count")
        require(db.execute("SELECT COUNT(*) FROM inferred_artist_genre i JOIN full_artist a ON a.id=i.artist_id AND a.mbid=i.artist_mbid JOIN full_genre g ON g.id=i.genre_id AND g.mbid=i.genre_mbid").fetchone()[0]==expected,"exact ID join")
        require(db.execute("SELECT COUNT(*) FROM full_recording_genre").fetchone()[0]==m["counts"]["recording_genre_pairs_unchanged"],"genre associations changed")
        db.execute("INSERT INTO meta VALUES(?,?)",("artist_genre_inference_manifest",json.dumps(i,sort_keys=True)))
        db.commit();require(db.execute("PRAGMA main.quick_check").fetchone()==("ok",),"database integrity")
    m["discography_pre_inference_sha256"]=before;m["inference"]=i;m["database_sha256"]=digest(a.database)
    a.manifest.write_text(json.dumps(m,sort_keys=True)+"\n")
    print("ARIA_SINGLE_DISCOGRAPHY_DB",json.dumps({"database_sha256":m["database_sha256"],"counts":m["counts"],"inference_pairs":expected},sort_keys=True))
if __name__=="__main__":main()
