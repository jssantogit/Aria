#!/usr/bin/env python3
"""Fixed-size sample of authenticated source genre candidates with exact
edition sleeves and no globally unique recording ISRC. No service calls."""
import argparse,json,tempfile
from pathlib import Path
from uuid import UUID
from aria_index_static_projection import selected,NEEDED
from aria_index_editorial_revision import attach_artwork_hints,attach_recording_album_hints
from aria_source_index import read,require

def main():
    ap=argparse.ArgumentParser()
    ap.add_argument("--work",type=Path,required=True);ap.add_argument("--output",type=Path,required=True)
    ap.add_argument("--pins",type=Path,required=True);a=ap.parse_args();pins=read(a.pins)
    here=Path(__file__).parent;a.work.mkdir(parents=True,exist_ok=True)
    NEEDED["recording_album_sample"]=("base","bank")
    with tempfile.TemporaryDirectory(dir=a.work) as td:
        stage=Path(td);db,m,fsha=selected(stage,"recording_album_sample",read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"))
        try:
            attach_artwork_hints(db,m,fsha,stage,pins["artwork_hints"])
            attach_recording_album_hints(db,m,fsha,stage,pins["recording_album_hints"])
            result={}
            for genre in ("k-pop","progressive metal"):
                routes=db.execute("SELECT id FROM bank.route WHERE lower(title)=?",(genre,)).fetchall()
                require(len(routes)==1,"ambiguous genre source: "+genre)
                rows=db.execute("""SELECT b.mbid,b.title track_title,c.name credit,b.duration_ms,e.edition_mbid,e.gtin,e.title album_title
                    FROM bank.route_recording x JOIN base.disc_recording b ON b.id=x.recording AND b.mbid=x.recording_mbid
                    JOIN recalbum.recording_album_hint h ON h.recording=b.id JOIN recalbum.edition_hint e ON e.edition=h.edition
                    JOIN base.disc_credit c ON c.id=b.credit_id AND c.id=e.credit_id
                    WHERE x.route=? AND b.is_video=0 AND length(b.title) BETWEEN 1 AND 512
                      AND length(e.title) BETWEEN 1 AND 512 AND length(c.name) BETWEEN 1 AND 512
                      AND NOT EXISTS(SELECT 1 FROM hints.recording_hint i WHERE i.recording=b.id)
                    ORDER BY x.direct_votes DESC,b.id LIMIT 20""",(routes[0][0],)).fetchall()
                require(len(rows)==20,"insufficient source candidates: "+genre)
                result[genre]=[]
                for r in rows:
                    uid=str(UUID(bytes=r["mbid"]));edition=str(UUID(bytes=r["edition_mbid"]))
                    result[genre].append(dict(identity=dict(namespace="musicbrainz_recording",id=uid),title=r["track_title"],
                        credit=r["credit"],duration_ms=r["duration_ms"],artwork_identity_hint=dict(scope="source_identity_hint_v1",
                        namespace="musicbrainz_recording",id=uid,recording_album=dict(recording_id=uid,edition_id=edition,
                        title=r["album_title"],credit=r["credit"],gtin=r["gtin"],evidence="official_track_in_unique_gtin_edition_same_credit"))))
                require(len({r["identity"]["id"] for r in result[genre]})==20,"recording sample duplicates")
            a.output.write_text(json.dumps(dict(scope="pinned_official_occurrence_artwork_sample",generation=m["generation"],genres=result),ensure_ascii=False))
            print("ARIA_INHERITED_ARTWORK_SAMPLE "+json.dumps({k:len(v) for k,v in result.items()}))
        finally:db.close()
if __name__=="__main__":main()
