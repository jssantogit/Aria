#!/usr/bin/env python3
"""Candidate exact official recording sleeves with source Front-type evidence.
Cover Art Archive dump is metadata only (CC BY-NC-SA 3.0), NOT images or an
assertion of current approval/availability. The app must verify current CAA
metadata under its artwork provider policy before displaying a sleeve."""
import argparse,json,sqlite3,tempfile
from pathlib import Path
from aria_source_index import digest,read,require
from aria_index_static_projection import selected,NEEDED
from catalog_recording_tag_global_eligibility import tables,ident
from aria_index_depth import clean,batched

SCOPE="caa_front_typed_official_recording_edition_candidates_not_approved_or_images"
WIDTH={"cover_art_archive.art_type":6,"cover_art_archive.cover_art":12,
       "cover_art_archive.cover_art_type":2,"cover_art_archive.release_group_cover_art":2}
SCHEMA="""
CREATE TABLE art_type(id INTEGER PRIMARY KEY,name TEXT NOT NULL);
CREATE TABLE art(id INTEGER PRIMARY KEY,release_id INTEGER NOT NULL,edits_pending INTEGER NOT NULL,mime TEXT NOT NULL);
CREATE TABLE art_link(id INTEGER NOT NULL,type_id INTEGER NOT NULL,PRIMARY KEY(id,type_id)) WITHOUT ROWID;
CREATE TABLE rep_group(group_id INTEGER PRIMARY KEY,release_id INTEGER NOT NULL);
CREATE TABLE front_release(release_id INTEGER PRIMARY KEY);
CREATE TABLE recording_hint(recording_mbid BLOB PRIMARY KEY,edition_id INTEGER NOT NULL) WITHOUT ROWID;
CREATE TABLE edition_hint(edition_id INTEGER PRIMARY KEY,edition_mbid BLOB NOT NULL UNIQUE,
    group_mbid BLOB NOT NULL,credit TEXT NOT NULL);
"""
def shaped(stream,name):
    for ix,raw in enumerate(stream,1):
        p=raw.rstrip(b"\n").split(b"\t")
        require(len(p)==WIDTH[name],f"schema {name} row {ix}")
        yield p
def load_art(out,dump):
    out.executescript("PRAGMA journal_mode=OFF;PRAGMA synchronous=OFF;PRAGMA temp_store=FILE;PRAGMA cache_size=-131072;"+SCHEMA)
    for name,stream in tables(dump,set(WIDTH)):
        if name.endswith(".art_type"):
            batched(out,"INSERT INTO art_type VALUES(?,?)",((ident(p[0]),clean(p[1])) for p in shaped(stream,name)))
        elif name.endswith(".cover_art"):
            batched(out,"INSERT INTO art VALUES(?,?,?,?)",((ident(p[0]),ident(p[1]),int(p[6]),clean(p[7])) for p in shaped(stream,name)))
        elif name.endswith(".cover_art_type"):
            batched(out,"INSERT INTO art_link VALUES(?,?)",((ident(p[0]),ident(p[1])) for p in shaped(stream,name)))
        elif name.endswith(".release_group_cover_art"):
            batched(out,"INSERT INTO rep_group VALUES(?,?)",((ident(p[0]),ident(p[1])) for p in shaped(stream,name)))
        else:raise ValueError("unknown table")
        out.commit()
        print("ARIA_CAA_SOURCE_TABLE "+name,flush=True)
    require(out.execute("SELECT count(*) FROM art_type WHERE lower(name)='front'").fetchone()[0]==1,"front type ambiguity")
    require(out.execute("SELECT count(*) FROM art_link l LEFT JOIN art a ON a.id=l.id LEFT JOIN art_type t ON t.id=l.type_id WHERE a.id IS NULL OR t.id IS NULL").fetchone()[0]==0,"orphan CAA type")
    # Pending-free Front metadata is only a positive nomination. Do not use
    # an image ID or declare approval without current CAA JSON verification.
    out.execute("""INSERT INTO front_release SELECT DISTINCT a.release_id FROM art a
        JOIN art_link l ON l.id=a.id JOIN art_type t ON t.id=l.type_id
        WHERE lower(t.name)='front' AND a.edits_pending=0 AND a.mime IN ('image/jpeg','image/png','image/webp')
        AND NOT EXISTS(SELECT 1 FROM art_link x JOIN art_type y ON y.id=x.type_id WHERE x.id=a.id AND lower(y.name)='poster')""")
    out.commit()
def prove(out):
    # The official-edition component is independently tied to the EXACT
    # same signed core snapshot; numeric edition IDs are safe only within it.
    # Prefer an explicit group representative, then the verified canonical
    # edition, then a deterministic exact recording occurrence with its own credit.
    require(out.execute("SELECT coalesce(max(id),0) FROM editions.edition").fetchone()[0]<1_000_000_000_000,"edition rank bounds")
    candidates="""FROM front_release f JOIN editions.edition e ON e.id=f.release_id
      JOIN editions.edition_track t ON t.edition=e.id AND t.credit_id=e.credit_id
      JOIN editions.edition_credit c ON c.id=e.credit_id
      LEFT JOIN rep_group g ON g.group_id=e.release_group AND g.release_id=e.id
      LEFT JOIN editions.representative_edition r ON r.release_group=e.release_group AND r.edition=e.id
      WHERE length(c.name) BETWEEN 1 AND 512"""
    out.execute("""INSERT INTO recording_hint
        WITH best AS (SELECT t.recording,MIN((CASE WHEN g.release_id IS NOT NULL THEN 0 WHEN r.edition IS NOT NULL THEN 1 ELSE 2 END)*1000000000000+e.id) chosen
            """+candidates+""" GROUP BY t.recording)
        SELECT i.mbid,b.chosen%1000000000000 FROM best b JOIN editions.edition_recording_identity i ON i.id=b.recording""")
    out.execute("""INSERT INTO edition_hint SELECT e.id,e.mbid,g.mbid,c.name
        FROM editions.edition e JOIN (SELECT DISTINCT edition_id FROM recording_hint) h ON h.edition_id=e.id
        JOIN editions.edition_group_identity g ON g.id=e.release_group JOIN editions.edition_credit c ON c.id=e.credit_id""")
    out.commit()
    stats={k:out.execute(q).fetchone()[0] for k,q in {
        "cover_art_rows":"SELECT count(*) FROM art",
        "source_front_releases":"SELECT count(*) FROM front_release",
        "official_front_editions":"SELECT count(*) FROM front_release f JOIN editions.edition e ON e.id=f.release_id",
        "recording_hints":"SELECT count(*) FROM recording_hint",
        "edition_hints":"SELECT count(*) FROM edition_hint",
        "independent_recordings":"SELECT count(DISTINCT t.recording) "+candidates,
    }.items()}
    require(stats["recording_hints"]==stats["independent_recordings"],"independent recording coverage")
    require(out.execute("""SELECT count(*) FROM recording_hint h
      LEFT JOIN edition_hint e ON e.edition_id=h.edition_id
      LEFT JOIN front_release f ON f.release_id=h.edition_id
      LEFT JOIN editions.edition_recording_identity r ON r.mbid=h.recording_mbid
      LEFT JOIN editions.edition a ON a.id=h.edition_id
      WHERE e.edition_id IS NULL OR f.release_id IS NULL OR r.id IS NULL OR a.id IS NULL
      OR NOT EXISTS(SELECT 1 FROM editions.edition_track t WHERE t.edition=h.edition_id AND t.recording=r.id AND t.credit_id=a.credit_id)""").fetchone()[0]==0,"unwitnessed recording cover")
    # Remove the source staging tables; retain compact evidence only.
    out.executescript("DROP TABLE art_link;DROP TABLE art;DROP TABLE art_type;DROP TABLE rep_group;DROP TABLE front_release;")
    out.execute("VACUUM");out.commit()
    require(out.execute("PRAGMA main.quick_check").fetchone()[0]=="ok","compact database integrity")
    return stats
def main():
    p=argparse.ArgumentParser()
    p.add_argument("--work",type=Path,required=True);p.add_argument("--output",type=Path,required=True)
    p.add_argument("--dump",type=Path,required=True);p.add_argument("--dump-sha256",required=True)
    p.add_argument("--core-sha256",required=True);p.add_argument("--snapshot",required=True);a=p.parse_args()
    require(digest(a.dump)==a.dump_sha256,"CAA dump hash")
    here=Path(__file__).parent;a.work.mkdir(parents=True,exist_ok=True);a.output.mkdir(parents=True,exist_ok=True)
    NEEDED["caa_hints"]=("editions",)
    with tempfile.TemporaryDirectory(dir=a.work) as td:
        db,m,fsha=selected(Path(td),"caa_hints",read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"))
        try:
            source=m["components"]["editions"]
            require(source["edition_snapshot"]==a.snapshot and source["core_sha256"]==a.core_sha256,"CAA/official editions snapshot mismatch")
            edition_path=next(r[2] for r in db.execute("PRAGMA database_list") if r[1]=="editions")
            output=a.output/"caa-front-hints.sqlite";require(not output.exists(),"immutable output")
            with sqlite3.connect(output) as out:
                out.execute("ATTACH DATABASE ? AS editions",(Path(edition_path).resolve().as_uri()+"?mode=ro&immutable=1",))
                load_art(out,a.dump);stats=prove(out)
            receipt=dict(scope=SCOPE,license="CC BY-NC-SA 3.0",attribution="MusicBrainz community / Cover Art Archive metadata",
                snapshot=a.snapshot,core_sha256=a.core_sha256,caa_dump_sha256=a.dump_sha256,generation=m["generation"],
                full_proof_sha256=fsha,source_components={"editions":source},database_sha256=digest(output),counts=stats)
            (a.output/"manifest.json").write_text(json.dumps(receipt,sort_keys=True)+"\n")
            print("ARIA_CAA_FRONT_HINTS "+json.dumps(receipt,sort_keys=True),flush=True)
            print("ARIA_CAA_FRONT_HINTS_MANIFEST "+digest(a.output/"manifest.json"),flush=True)
        finally:db.close()
if __name__=="__main__":main()
