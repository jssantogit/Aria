#!/usr/bin/env python3
"""Compact positive artwork identity hints from the pinned global AMS source plan.
No provider IDs, images, media, or availability claims. The full entity family
remains authoritative when the bounded hint window is insufficient.
"""
import argparse,json,sqlite3,tempfile
from pathlib import Path
from aria_source_index import digest,read,require
from aria_index_static_projection import selected,NEEDED

SCOPE="compact_genre_artwork_identity_hints_not_provider_matches"
ISRC_LIMIT=4
GTIN_LIMIT=3
SCHEMA="""
CREATE TABLE recording_hint(recording INTEGER NOT NULL,isrc TEXT NOT NULL,PRIMARY KEY(recording,isrc)) WITHOUT ROWID;
CREATE TABLE group_hint(release_group INTEGER NOT NULL,gtin TEXT NOT NULL,edition_mbid BLOB NOT NULL,
    title TEXT NOT NULL,credit_id INTEGER NOT NULL,barcode_raw TEXT NOT NULL,PRIMARY KEY(release_group,gtin)) WITHOUT ROWID;
"""
def build(db,output):
    require(not output.exists(),"immutable output")
    plan_path=next(r[2] for r in db.execute("PRAGMA database_list") if r[1]=="plan")
    with sqlite3.connect(output) as out:
        out.execute("ATTACH DATABASE ? AS plan",(Path(plan_path).resolve().as_uri()+"?mode=ro&immutable=1",))
        out.executescript("PRAGMA journal_mode=OFF;PRAGMA synchronous=OFF;"+SCHEMA)
        out.execute("""INSERT INTO recording_hint SELECT recording,isrc FROM (
          SELECT recording,isrc,ROW_NUMBER() OVER(PARTITION BY recording ORDER BY isrc) n
          FROM plan.ams_source_unique_isrc) WHERE n<=?""",(ISRC_LIMIT,))
        # Only GTINs with a single verified release group across the snapshot.
        # Reused editions within that group are collapsed deterministically:
        # the exact edition UUID/credit/title stays attached to each hint.
        out.execute("""INSERT INTO group_hint
          WITH edition AS (
            SELECT e.release_group,e.gtin,e.mbid,e.title,e.credit_id,e.barcode_raw,
              ROW_NUMBER() OVER(PARTITION BY e.release_group,e.gtin ORDER BY e.id) duplicate
            FROM plan.ams_source_edition e JOIN plan.ams_source_gtin_status s ON s.gtin=e.gtin
            WHERE s.release_groups=1),
          ranked AS (
            SELECT *,ROW_NUMBER() OVER(PARTITION BY release_group ORDER BY gtin,mbid) n
            FROM edition WHERE duplicate=1)
          SELECT release_group,gtin,mbid,title,credit_id,barcode_raw FROM ranked WHERE n<=?""",(GTIN_LIMIT,))
        out.commit()
        stats={k:out.execute(q).fetchone()[0] for k,q in {
            "recording_hints":"SELECT count(*) FROM recording_hint",
            "recordings":"SELECT count(DISTINCT recording) FROM recording_hint",
            "group_hints":"SELECT count(*) FROM group_hint",
            "release_groups":"SELECT count(DISTINCT release_group) FROM group_hint",
            "all_unique_codes":"SELECT count(*) FROM plan.ams_source_unique_isrc",
            "all_unique_group_codes":"SELECT count(DISTINCT e.gtin) FROM plan.ams_source_edition e JOIN plan.ams_source_gtin_status s ON s.gtin=e.gtin WHERE s.release_groups=1",
        }.items()}
        want=out.execute("SELECT sum(min(n,?)) FROM (SELECT count(*) n FROM plan.ams_source_unique_isrc GROUP BY recording)",(ISRC_LIMIT,)).fetchone()[0]
        want_groups=out.execute("""SELECT sum(min(n,?)) FROM (
            SELECT count(DISTINCT e.gtin) n FROM plan.ams_source_edition e
            JOIN plan.ams_source_gtin_status s ON s.gtin=e.gtin WHERE s.release_groups=1 GROUP BY release_group)""",(GTIN_LIMIT,)).fetchone()[0]
        require(stats["recording_hints"]==want and stats["group_hints"]==want_groups,"independent bounded hint accounting")
        require(out.execute("""SELECT count(*) FROM recording_hint h LEFT JOIN plan.ams_source_unique_isrc u
           ON u.recording=h.recording AND u.isrc=h.isrc WHERE u.isrc IS NULL""").fetchone()[0]==0,"ISRC mismatch")
        require(out.execute("""SELECT count(*) FROM group_hint h LEFT JOIN plan.ams_source_edition e
           ON e.mbid=h.edition_mbid AND e.release_group=h.release_group AND e.gtin=h.gtin AND e.credit_id=h.credit_id
           LEFT JOIN plan.ams_source_gtin_status s ON s.gtin=h.gtin
           WHERE e.id IS NULL OR s.release_groups!=1 OR s.gtin IS NULL""").fetchone()[0]==0,"GTIN mismatch")
        require(out.execute("PRAGMA main.quick_check").fetchone()[0]=="ok","hint integrity")
    return stats

def main():
    p=argparse.ArgumentParser();p.add_argument("--work",type=Path,required=True);p.add_argument("--output",type=Path,required=True);a=p.parse_args()
    here=Path(__file__).parent;a.work.mkdir(parents=True,exist_ok=True);a.output.mkdir(parents=True,exist_ok=True)
    NEEDED["artwork_hints"]=("plan",)
    with tempfile.TemporaryDirectory(dir=a.work) as td:
        db,m,proof=selected(Path(td),"artwork_hints",read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"))
        try:
            output=a.output/"artwork-hints.sqlite";stats=build(db,output)
            receipt=dict(scope=SCOPE,generation=m["generation"],full_proof_sha256=proof,source_components={k:m["components"][k] for k in ("base","plan")},
                database_sha256=digest(output),counts=stats,limits=dict(isrc=ISRC_LIMIT,gtin=GTIN_LIMIT))
            (a.output/"manifest.json").write_text(json.dumps(receipt,sort_keys=True)+"\n")
            print("ARIA_ARTWORK_HINTS "+json.dumps(receipt,sort_keys=True),flush=True)
            print("ARIA_ARTWORK_HINTS_MANIFEST "+digest(a.output/"manifest.json"),flush=True)
        finally:db.close()
if __name__=="__main__":main()
