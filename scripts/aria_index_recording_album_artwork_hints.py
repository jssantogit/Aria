#!/usr/bin/env python3
"""Candidate album art for a canonical recording, using only exact official
track-in-edition occurrences from the authenticated source plan.
Never changes recording identity, grants playback, or stores provider images.
"""
import argparse,json,sqlite3,tempfile
from pathlib import Path
from aria_source_index import digest,read,require
from aria_index_static_projection import selected,NEEDED

SCOPE="recording_official_edition_artwork_candidates_not_provider_matches"
SCHEMA="""
CREATE TABLE recording_album_hint(recording INTEGER PRIMARY KEY,edition INTEGER NOT NULL);
CREATE TABLE edition_hint(edition INTEGER PRIMARY KEY,edition_mbid BLOB NOT NULL UNIQUE,release_group INTEGER NOT NULL,
    gtin TEXT NOT NULL,title TEXT NOT NULL,credit_id INTEGER NOT NULL,barcode_raw TEXT NOT NULL);
"""
# Require the barcode to name just one actual edition globally. Match the
# album credit to the occurrence credit; compilation-only associations are
# not picked. These are exact occurrence links, not title similarity.
CANDIDATES="""FROM plan.ams_source_edition_track t
 JOIN plan.ams_source_edition e ON e.id=t.edition_id AND e.credit_id=t.credit_id
 JOIN plan.ams_source_gtin_status s ON s.gtin=e.gtin
 WHERE s.editions=1 AND s.release_groups=1"""
def build(db,output):
    require(not output.exists(),"immutable output")
    plan_path=next(r[2] for r in db.execute("PRAGMA database_list") if r[1]=="plan")
    with sqlite3.connect(output) as out:
        out.execute("ATTACH DATABASE ? AS plan",(Path(plan_path).resolve().as_uri()+"?mode=ro&immutable=1",))
        out.executescript("PRAGMA journal_mode=OFF;PRAGMA synchronous=OFF;PRAGMA temp_store=FILE;PRAGMA cache_size=-131072;"+SCHEMA)
        out.execute("INSERT INTO recording_album_hint SELECT t.recording,MIN(e.id) "+CANDIDATES+" GROUP BY t.recording")
        out.execute("""INSERT INTO edition_hint SELECT e.id,e.mbid,e.release_group,e.gtin,e.title,e.credit_id,e.barcode_raw
            FROM plan.ams_source_edition e JOIN (SELECT DISTINCT edition FROM recording_album_hint) h ON h.edition=e.id""")
        out.commit()
        stats={k:out.execute(q).fetchone()[0] for k,q in {
            "recordings":"SELECT COUNT(*) FROM recording_album_hint",
            "editions":"SELECT COUNT(*) FROM edition_hint",
            "without_globally_unique_isrc":"SELECT count(*) FROM recording_album_hint h LEFT JOIN plan.ams_source_unique_isrc_preferred i ON i.recording=h.recording WHERE i.recording IS NULL",
            "recordings_with_globally_unique_isrc":"SELECT count(*) FROM recording_album_hint h JOIN plan.ams_source_unique_isrc_preferred i ON i.recording=h.recording",
            "source_candidate_recordings":"SELECT count(DISTINCT t.recording) "+CANDIDATES,
        }.items()}
        require(stats["recordings"]==stats["source_candidate_recordings"]==stats["without_globally_unique_isrc"]+stats["recordings_with_globally_unique_isrc"],"independent occurrence counts")
        require(out.execute("""SELECT count(*) FROM recording_album_hint h
            LEFT JOIN edition_hint e ON e.edition=h.edition
            LEFT JOIN plan.ams_source_gtin_status s ON s.gtin=e.gtin
            WHERE e.edition IS NULL OR s.editions!=1 OR s.release_groups!=1 OR s.gtin IS NULL
            OR NOT EXISTS(SELECT 1 FROM plan.ams_source_edition_track t WHERE t.edition_id=h.edition AND t.recording=h.recording AND t.credit_id=e.credit_id)""").fetchone()[0]==0,"unproven recording edition")
        require(out.execute("PRAGMA main.quick_check").fetchone()[0]=="ok","hint integrity")
    return stats
def main():
    p=argparse.ArgumentParser();p.add_argument("--work",type=Path,required=True);p.add_argument("--output",type=Path,required=True);a=p.parse_args()
    here=Path(__file__).parent;a.work.mkdir(parents=True,exist_ok=True);a.output.mkdir(parents=True,exist_ok=True)
    NEEDED["recording_album_hints"]=("plan",)
    with tempfile.TemporaryDirectory(dir=a.work) as td:
        db,m,proof=selected(Path(td),"recording_album_hints",read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"))
        try:
            output=a.output/"recording-album-hints.sqlite";stats=build(db,output)
            receipt=dict(scope=SCOPE,generation=m["generation"],full_proof_sha256=proof,source_components={k:m["components"][k] for k in ("base","plan")},
                database_sha256=digest(output),counts=stats,policy="unique_edition_gtin_exact_occurrence_same_credit_v1")
            (a.output/"manifest.json").write_text(json.dumps(receipt,sort_keys=True)+"\n")
            print("ARIA_RECORDING_ALBUM_HINTS "+json.dumps(receipt,sort_keys=True),flush=True)
            print("ARIA_RECORDING_ALBUM_HINTS_MANIFEST "+digest(a.output/"manifest.json"),flush=True)
        finally:db.close()
if __name__=="__main__":main()
