#!/usr/bin/env python3
"""Measure coverage on the authenticated baseline genre bank and test a small
exact CAA nomination sample WITHOUT ISRC/unique-GTIN artwork paths. No media."""
import argparse,json,tempfile
from pathlib import Path
from uuid import UUID
from aria_index_static_projection import selected,NEEDED
from aria_index_editorial_revision import attach_artwork_hints,attach_recording_album_hints,attach_caa_front_hints
from aria_source_index import read,require

def main():
    ap=argparse.ArgumentParser()
    ap.add_argument("--work",type=Path,required=True);ap.add_argument("--output",type=Path,required=True)
    ap.add_argument("--pins",type=Path,required=True);a=ap.parse_args();pins=read(a.pins)
    here=Path(__file__).parent;a.work.mkdir(parents=True,exist_ok=True)
    NEEDED["caa_genre_sample"]=("base","bank")
    with tempfile.TemporaryDirectory(dir=a.work) as td:
        stage=Path(td);db,m,fsha=selected(stage,"caa_genre_sample",read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"))
        try:
            attach_artwork_hints(db,m,fsha,stage,pins["artwork_hints"])
            attach_recording_album_hints(db,m,fsha,stage,pins["recording_album_hints"])
            attach_caa_front_hints(db,m,fsha,stage,pins["caa_front_hints"])
            result={}
            for genre in ("k-pop","progressive metal","technical death metal"):
                routes=db.execute("SELECT id FROM bank.route WHERE lower(title)=?",(genre,)).fetchall()
                require(len(routes)==1,"ambiguous genre source: "+genre)
                rid=routes[0][0]
                base="""FROM bank.route_recording x JOIN base.disc_recording b ON b.id=x.recording AND b.mbid=x.recording_mbid
                    JOIN base.disc_credit c ON c.id=b.credit_id
                    LEFT JOIN caahints.recording_hint h ON h.recording_mbid=b.mbid
                    LEFT JOIN caahints.edition_hint e ON h.edition_id=e.edition_id AND e.credit=c.name
                    WHERE x.route=? AND b.is_video=0"""
                no_isrc="NOT EXISTS(SELECT 1 FROM hints.recording_hint i WHERE i.recording=b.id)"
                no_gtin="NOT EXISTS(SELECT 1 FROM recalbum.recording_album_hint i WHERE i.recording=b.id)"
                count=db.execute("SELECT count(*),count(e.edition_id),sum(CASE WHEN e.edition_id IS NOT NULL AND "+no_isrc+" AND "+no_gtin+" THEN 1 ELSE 0 END) "+base,(rid,)).fetchone()
                print("ARIA_CAA_GENRE_COVERAGE "+json.dumps(dict(genre=genre,scope="baseline_bank_not_latest_revision",recordings=count[0],exact_caa_candidates=count[1],caa_candidates_without_isrc_or_gtin=count[2] or 0)),flush=True)
                sql="""SELECT b.mbid,b.title,c.name credit,b.duration_ms,e.edition_mbid
                    """+base+""" AND e.edition_id IS NOT NULL AND length(b.title) BETWEEN 1 AND 512 AND length(c.name) BETWEEN 1 AND 512
                    AND """+no_isrc+" AND "+no_gtin+""" ORDER BY x.direct_votes DESC,b.id"""
                result[genre]=[];seen=set()
                for r in db.execute(sql,(rid,)):
                    uid=str(UUID(bytes=r["mbid"]));edition=str(UUID(bytes=r["edition_mbid"]))
                    if edition in seen:continue
                    seen.add(edition)
                    result[genre].append(dict(identity=dict(namespace="musicbrainz_recording",id=uid),title=r["title"],credit=r["credit"],duration_ms=r["duration_ms"],
                        artwork_identity_hint=dict(scope="source_identity_hint_v1",namespace="musicbrainz_recording",id=uid,
                        recording_caa=dict(recording_id=uid,edition_id=edition,credit=r["credit"],evidence="official_recording_occurrence_caa_front_type_candidate"))))
                    if len(seen)==4:break
                require(len(seen)==4,"insufficient additional exact CAA candidates: "+genre)
            a.output.write_text(json.dumps(dict(scope="pinned_official_occurrence_artwork_sample",generation=m["generation"],genres=result),ensure_ascii=False))
        finally:db.close()
if __name__=="__main__":main()
