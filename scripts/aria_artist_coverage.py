"""Read-only audit of a bounded cohort. Emit counts only, never indexes."""
import collections
import hashlib
import io
import subprocess
from zipfile import ZipFile

from aria_chart_positions import snapshot
from aria_chart_queue import chart_index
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


# Private replay only. Keep national ranks separate from artist-relative
# measurements and never infer YouTube Music ranks from AMS matches.
def verified_br(raw, report, generation):
    require(report["generation"] == generation and
            report["chart_digest"] == hashlib.sha256(raw).hexdigest(), "chart lineage")
    charts = json.loads(raw)
    ranks = snapshot(charts)["br"]["songs"]
    pending = chart_index(charts)
    grouped = collections.defaultdict(list)
    for row in report["rows"]:
        key = row["market"], row["ams"]
        require(key in pending, "unknown or repeated chart key")
        pending.pop(key)
        if key[0] != "br" or row["status"] != "verified_isrc":
            continue
        rid = row["recording"]
        require(row["isrc_owners"] == 1 and str(UUID(rid)) == rid and UUID(rid).int,
                "invalid recording evidence")
        grouped[rid].append(ranks[key[1]]["rank"])
    require(not pending, "incomplete reverse audit")
    # Exclude multiple chart entries for the same recording.
    return {rid: positions[0] for rid, positions in grouped.items() if len(positions) == 1}


def replay(generation):
    repo = os.environ["GITHUB_REPOSITORY"]
    archive = subprocess.check_output(
        ["gh", "api", f"repos/{repo}/actions/artifacts/18373391514/zip"])
    require(hashlib.sha256(archive).hexdigest() ==
            "409bc567e29fc6a61a0e67ae0c4562b9177711cfa9d9d4e6c99973b714acb96b",
            "wrong chart archive")
    with ZipFile(io.BytesIO(archive)) as z:
        return verified_br(z.read("charts.json"), json.loads(z.read("reverse-report.json")), generation)


def audit(db, generation, sample, ranks):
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
    # Freeze the cohort before adding any chart-only recordings.
    original = {r["recording_mbid"]: r for r in sample["rows"]}
    require(len(original) == len(sample["rows"]), "duplicate sample recording")
    merged = dict(original)
    for rid, pos in ranks.items():
        row = original.get(rid, dict(recording_mbid=rid))
        require(row.get("ams") is None, "baseline already has AMS data")
        merged[rid] = dict(row, ams=dict(position=pos, size=100, market="BR", chart="ams_top_songs_br"))
    trial = dict(sample, rows=list(merged.values()))
    impact = collections.Counter(verified_unique=len(ranks), in_sample=len(ranks.keys() & original.keys()),
                                 gained=0, lost=0, changed=0, in_pool=0, selected=0)
    totals=collections.Counter()
    checked=collections.Counter()
    recovered=collections.Counter()
    outcomes=collections.Counter()
    stages=collections.Counter()
    sources=collections.Counter()
    from aria_artist_signals import observe, overlay
    pools = [pool for _,pool in evidence_stream(db,generation,trial)]
    require(len(pools)==24, "cohort changed")
    prior, baseline_live, live = observe(Path(os.environ["RUNNER_TEMP"]), pools, sample, db)
    effects = collections.defaultdict(collections.Counter)
    calibration = collections.Counter()
    for pool in pools:
        artist=pool[0]["artist"]
        scope=f"entity/musicbrainz_artist/{artist}/artist_recordings"
        totals["artists"]+=1
        totals["rows"]+=len(pool)
        seen=set()
        detail={}
        before = pool
        def essentials(items):
            return [r["identity"]["id"] for kind, _, rows in items
                    if kind == "artist_essentials" for r in rows]
        old = essentials(compile_artist(artist, scope, before))
        for label, subset in (("cached", {}), ("ams", {"ams"}), ("ytm", {"ytm"}), ("spotify", {"spotify"})):
            updates = {rid:{k:v for k,v in data.items() if k in subset} for rid,data in live.items()}
            variant = overlay(before, prior if label=="cached" else {}, updates)
            ids = essentials(compile_artist(artist, scope, variant))
            effects[label]["eligible"] += bool(ids)
            effects[label]["changed"] += ids != old
        direct = essentials(compile_artist(artist, scope, overlay(before,prior,baseline_live)))
        pool = overlay(before, prior, live)
        result = list(compile_artist(artist, scope, pool, diagnostics=detail))
        new = essentials(result)
        calibration["baseline_eligible"] += bool(direct)
        calibration["calibrated_eligible"] += bool(new)
        calibration["gained"] += bool(new) and not direct
        calibration["lost"] += bool(direct) and not new
        if not new:
            print("REMAINING_ARTIST",artist,pool[0]["credit"],detail["outcome"],detail["stages"],detail["sources"])
        impact["gained"] += bool(new) and not old
        impact["lost"] += bool(old) and not new
        impact["changed"] += old != new
        impact["in_pool"] += sum(r["rid"] in ranks for r in pool)
        impact["selected"] += sum(rid in ranks for rid in new)
        for kind,pid,rows in result:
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
    print("CALIBRATION_LIFT",json.dumps(dict(calibration),sort_keys=True))
    print("ARTIST_LIFT", json.dumps(dict(combined=impact, isolated=effects), sort_keys=True))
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
            ranks = replay(manifest["generation"])
            fmt=read(ref/"aria_index_editorial_format_pins.json")
            editions=manifest["components"]["editions"]
            require(fmt["snapshot"]==editions["edition_snapshot"] and fmt["core_sha256"]==editions["core_sha256"],"format lineage")
            db.execute("PRAGMA temp_store=FILE")
            attach_formats(db,stage,fmt)
            prepare_years(db,keep_formats=True)
            audit(db,manifest["generation"],read(root/"combined.json"),ranks)
        finally:
            db.close()
