"""Read-only audit of a bounded cohort. Emit counts only, never indexes."""
import collections
import json
import os
import tempfile
from pathlib import Path
from uuid import UUID

from aria_index_static_projection import selected, NEEDED
from aria_index_editorial_revision import attach_formats
from aria_authorial_bank_projection import prepare_years
from aria_artist_collections import compile_artist, evidence_stream
from aria_source_index import read, require


def audit(db, generation, sample):
    require(sample["generation"] == generation, "wrong sample generation")
    db.execute("PRAGMA query_only=OFF")
    db.execute("CREATE TEMP TABLE measured(mbid BLOB PRIMARY KEY)")
    db.executemany("INSERT OR IGNORE INTO measured VALUES(?)",
                   [(UUID(row["recording_mbid"]).bytes,) for row in sample["rows"]])
    chart_rows={k:sum(r.get(k) is not None for r in sample["rows"]) for k in ("ams","ytm")}
    # Select by coverage, not by artist name. Keep full credit sizes before restricting ca.
    db.executescript("""
        CREATE TEMP TABLE cohort(artist INTEGER PRIMARY KEY);
        INSERT INTO cohort
          SELECT c.artist FROM measured m JOIN base.disc_recording r ON r.mbid=m.mbid
          JOIN base.disc_credit_artist c ON c.credit=r.credit_id
          WHERE r.is_video=0 GROUP BY c.artist
          ORDER BY count(DISTINCT r.id) DESC,c.artist LIMIT 24;
        CREATE TEMP TABLE ca(artist INTEGER,credit INTEGER,PRIMARY KEY(artist,credit)) WITHOUT ROWID;
        INSERT INTO ca SELECT DISTINCT artist,credit FROM base.disc_credit_artist
            WHERE artist IN (SELECT artist FROM cohort);
        CREATE INDEX by_credit ON ca(credit);
        CREATE TEMP TABLE cs(credit INTEGER PRIMARY KEY,n INTEGER NOT NULL);
        INSERT INTO cs SELECT credit,count(DISTINCT artist) FROM base.disc_credit_artist
            WHERE credit IN (SELECT credit FROM ca) GROUP BY credit;
    """)
    totals=collections.Counter()
    checked=collections.Counter()
    recovered=collections.Counter()
    outcomes=collections.Counter()
    stages=collections.Counter()
    sources=collections.Counter()
    for _,pool in evidence_stream(db,generation,sample):
        artist=pool[0]["artist"]
        scope=f"entity/musicbrainz_artist/{artist}/artist_recordings"
        totals["artists"]+=1
        totals["rows"]+=len(pool)
        seen=set()
        detail={}
        for kind,pid,rows in compile_artist(artist,scope,pool,diagnostics=detail):
            ids={r["identity"]["id"] for r in rows}
            require(6<=len(rows)<=40 and len(ids)==len(rows),"invalid membership")
            require(all(r["artist_id"]==artist and r["recipe_id"]==pid and
                        r["position"]==i and r["is_video"] is False for i,r in enumerate(rows)),
                    "wrong identity, position or format")
            if kind in ("artist_essentials","artist_deep_cuts"):
                require(not seen.intersection(ids),"overlap in complementary lists")
                seen.update(ids)
            if kind=="artist_career":
                years=[r["original_year"] for r in rows]
                require(years==sorted(years) and len(set(years))>=2,"invalid timeline")
            checked[kind]+=1
            totals["members"]+=len(rows)
        if detail["recovered"]:
            recovered[detail["groups"]]+=1
        outcomes[detail["outcome"]]+=1
        stages.update(detail["stages"])
        sources.update(detail["sources"])
    require(outcomes["eligible"]==checked["artist_essentials"] and
            sum(outcomes.values())==totals["artists"], "essentials accounting mismatch")
    print("ESSENTIALS_AUDIT",json.dumps(dict(chart_rows_in_snapshot=chart_rows,recovered_by_album_count=recovered,first_below_six=outcomes,rows=stages,
                                              single_credit_observations=sources),sort_keys=True))
    print("ARTIST_AUDIT",json.dumps(dict(totals=totals,recipes=checked,published=False),sort_keys=True))
    require(totals["artists"] and checked,"no verifiable artist collections")


if __name__=="__main__":
    ref=Path("index-ref/scripts")
    NEEDED["artist_coverage"]=("base",)
    root=Path(os.environ["RUNNER_TEMP"])
    with tempfile.TemporaryDirectory(dir=root) as temp:
        stage=Path(temp)
        db,manifest,_=selected(stage,"artist_coverage",read(ref/"aria_index_full_package_pins.json"),
                               read(ref/"aria_index_restore_proof_pins.json"))
        try:
            fmt=read(ref/"aria_index_editorial_format_pins.json")
            editions=manifest["components"]["editions"]
            require(fmt["snapshot"]==editions["edition_snapshot"] and fmt["core_sha256"]==editions["core_sha256"],"format lineage")
            db.execute("PRAGMA temp_store=FILE")
            attach_formats(db,stage,fmt)
            prepare_years(db,keep_formats=True)
            audit(db,manifest["generation"],read(root/"combined.json"))
        finally:
            db.close()
