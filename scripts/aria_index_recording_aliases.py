#!/usr/bin/env python3
"""Preserve source-proven alternative titles by MusicBrainz identity.
Alias evidence is not a cross-recording merge or playback grant."""
import argparse,json,re,sqlite3,unicodedata
from pathlib import Path
from aria_source_index import digest,read,require
from aria_index_depth import batched,clean,optint,count
from catalog_recording_tag_global_eligibility import tables,fields,ident,boolean
SCHEMA="""
CREATE TABLE mb_explicit_alias(kind TEXT NOT NULL,alias_id INTEGER NOT NULL,entity_id INTEGER NOT NULL,name TEXT NOT NULL,title_key TEXT NOT NULL,locale TEXT,alias_type INTEGER,sort_name TEXT,primary_locale INTEGER NOT NULL,ended INTEGER NOT NULL,PRIMARY KEY(kind,alias_id)) WITHOUT ROWID;
CREATE INDEX mb_explicit_alias_entity ON mb_explicit_alias(kind,entity_id);
CREATE INDEX mb_explicit_alias_key ON mb_explicit_alias(kind,title_key,entity_id);
CREATE TABLE mb_alias_type(kind TEXT NOT NULL,id INTEGER NOT NULL,name TEXT NOT NULL,PRIMARY KEY(kind,id)) WITHOUT ROWID;
CREATE TABLE mb_recording_edition_title(recording INTEGER NOT NULL,title TEXT NOT NULL,title_key TEXT NOT NULL,track_credit INTEGER NOT NULL,occurrences INTEGER NOT NULL,representative_release INTEGER NOT NULL,representative_track INTEGER NOT NULL,PRIMARY KEY(recording,title,track_credit)) WITHOUT ROWID;
CREATE INDEX mb_recording_edition_title_key ON mb_recording_edition_title(title_key,recording);
"""
SCRATCH="""CREATE TABLE scratch_medium(id INTEGER PRIMARY KEY,release INTEGER NOT NULL);
CREATE TABLE scratch_official_release(id INTEGER PRIMARY KEY,status INTEGER);
CREATE TABLE scratch_track_title(recording INTEGER NOT NULL,title TEXT NOT NULL,credit INTEGER NOT NULL,occurrences INTEGER NOT NULL,rep_release INTEGER NOT NULL,rep_track INTEGER NOT NULL,PRIMARY KEY(recording,title,credit)) WITHOUT ROWID;"""
UPSERT="""INSERT INTO scratch_track_title VALUES(?,?,?,1,?,?)
ON CONFLICT(recording,title,credit) DO UPDATE SET
 occurrences=scratch_track_title.occurrences+1,
 rep_release=CASE WHEN excluded.rep_track<scratch_track_title.rep_track THEN excluded.rep_release ELSE scratch_track_title.rep_release END,
 rep_track=MIN(excluded.rep_track,scratch_track_title.rep_track)"""
KINDS={"recording","artist","release_group"}
def title_key(value):
    # Retain Unicode letters, combining marks, digits, symbols and all
    # qualifier tokens. No machine translation or version-word removal.
    raw=unicodedata.normalize("NFKC",value).casefold()
    return " ".join("".join(c if unicodedata.category(c)[0] in "LMNS" else " " for c in raw).split())
def alias_fields(stream,width,name):
    for i,raw in enumerate(stream,1):
        p=raw.rstrip(b"\n").split(b"\t")
        require(len(p)==width,f"alias schema mismatch {name} row {i}")
        yield p
def read_explicit(db,stream,kind):
    def rows():
        for p in alias_fields(stream,16,kind+"_alias"):
            name=clean(p[2]);primary=boolean(p[14]);ended=boolean(p[15])
            require(primary is not None and ended is not None,"missing alias flags")
            yield kind,ident(p[0]),ident(p[1]),name,title_key(name),clean(p[3]) or None,optint(p[6]),clean(p[7]) or None,primary,ended
    batched(db,"INSERT INTO mb_explicit_alias VALUES(?,?,?,?,?,?,?,?,?,?)",rows())
def build_from_core(db,core):
    db.executescript(SCRATCH)
    official=set();seen=set()
    needed={"track","medium","release","release_status"}|{k+"_alias" for k in KINDS}|{k+"_alias_type" for k in KINDS}
    for name,stream in tables(core,needed):
        if name.endswith("_alias_type"):
            kind=name.removesuffix("_alias_type")
            batched(db,"INSERT INTO mb_alias_type VALUES(?,?,?)",((kind,ident(p[0]),clean(p[1])) for p in alias_fields(stream,6,name)))
        elif name.endswith("_alias"):
            read_explicit(db,stream,name.removesuffix("_alias"))
        elif name=="medium":
            batched(db,"INSERT INTO scratch_medium VALUES(?,?)",((ident(p[0]),ident(p[1])) for p in fields(stream,name)))
        elif name=="release":
            batched(db,"INSERT INTO scratch_official_release VALUES(?,?)",((ident(p[0]),optint(p[5])) for p in fields(stream,name)))
        elif name=="release_status":
            official={ident(p[0]) for p in fields(stream,name) if clean(p[1]).casefold()=="official"}
        elif name=="track":
            require({"medium","release","release_status"}<=seen and official,"unexpected archive order")
            placeholders=",".join("?" for _ in official)
            db.execute(f"DELETE FROM scratch_official_release WHERE status IS NULL OR status NOT IN({placeholders})",tuple(official))
            db.execute("DELETE FROM scratch_medium WHERE release NOT IN (SELECT id FROM scratch_official_release)")
            # Keep integer keys only. This mapping fits in memory; do not load 41M canonical titles into RAM.
            medium={m:r for m,r in db.execute("SELECT id,release FROM scratch_medium")}
            def observations():
                for p in fields(stream,name):
                    release=medium.get(ident(p[3]))
                    if release is not None and boolean(p[11])==0:
                        yield ident(p[2]),clean(p[6]),ident(p[7]),release,ident(p[0])
            batched(db,UPSERT,observations())
        seen.add(name);db.commit();print("ARIA_ALIAS_CORE",name,flush=True)
    require(needed==seen,"incomplete alias tables")
    # A printed edition title is linked by exact MB recording ID. Different
    # titles with the same recording remain evidence, even with other credits.
    variant_rows=db.execute("""SELECT t.recording,t.title,t.credit,t.occurrences,t.rep_release,t.rep_track
          FROM scratch_track_title t JOIN mb.disc_recording r ON r.id=t.recording WHERE t.title<>r.title ORDER BY t.recording,t.title,t.credit""")
    batched(db,"INSERT INTO mb_recording_edition_title VALUES(?,?,?,?,?,?,?)",
            ((r,t,title_key(t),c,n,e,tr) for r,t,c,n,e,tr in variant_rows))
    total=count(db,"SELECT COALESCE(SUM(occurrences),0) FROM scratch_track_title")
    db.execute("DROP TABLE scratch_track_title");db.execute("DROP TABLE scratch_medium");db.execute("DROP TABLE scratch_official_release");db.commit()
    return total
def stats(db,total):
    q={
      "explicit_recording_aliases":"SELECT COUNT(*) FROM mb_explicit_alias WHERE kind='recording'",
      "recordings_with_explicit_aliases":"SELECT COUNT(DISTINCT entity_id) FROM mb_explicit_alias WHERE kind='recording'",
      "explicit_artist_aliases":"SELECT COUNT(*) FROM mb_explicit_alias WHERE kind='artist'",
      "explicit_release_group_aliases":"SELECT COUNT(*) FROM mb_explicit_alias WHERE kind='release_group'",
      "recording_aliases_with_locale":"SELECT COUNT(*) FROM mb_explicit_alias WHERE kind='recording' AND locale IS NOT NULL",
      "recording_search_hints":"SELECT COUNT(*) FROM mb_explicit_alias a JOIN mb_alias_type t ON t.kind=a.kind AND t.id=a.alias_type WHERE a.kind='recording' AND LOWER(t.name) LIKE '%search hint%'",
      "official_edition_alternate_title_credit_keys":"SELECT COUNT(*) FROM mb_recording_edition_title",
      "official_edition_alternate_title_occurrences":"SELECT COALESCE(SUM(occurrences),0) FROM mb_recording_edition_title",
      "recordings_with_official_edition_alternate_titles":"SELECT COUNT(DISTINCT recording) FROM mb_recording_edition_title",
      "recordings_with_any_alias_evidence":"SELECT COUNT(*) FROM (SELECT entity_id FROM mb_explicit_alias WHERE kind='recording' UNION SELECT recording FROM mb_recording_edition_title)",
      "ambiguous_alias_keys_within_same_canonical_credit":"""SELECT COUNT(*) FROM (SELECT r.credit_id,a.title_key FROM (
        SELECT entity_id recording,title_key FROM mb_explicit_alias WHERE kind='recording' AND title_key<>''
        UNION SELECT recording,title_key FROM mb_recording_edition_title WHERE title_key<>'') a
        JOIN mb.disc_recording r ON r.id=a.recording GROUP BY r.credit_id,a.title_key HAVING COUNT(DISTINCT a.recording)>1)"""
    }
    out={k:count(db,v) for k,v in q.items()};out["official_nondatatrack_observations"]=total
    out["explicit_alias_types"]=dict(db.execute("SELECT t.kind||':'||t.name,COUNT(*) FROM mb_explicit_alias a JOIN mb_alias_type t ON a.kind=t.kind AND a.alias_type=t.id GROUP BY t.kind,t.name"))
    return out
def main():
    p=argparse.ArgumentParser()
    for key in ("mb","mb-manifest","core","database","manifest"):p.add_argument("--"+key,type=Path,required=True)
    a=p.parse_args();m=read(a.mb_manifest);core=digest(a.core)
    require(m["scope"]=="global_musicbrainz_unified_candidate_not_production" and digest(a.mb)==m["database_sha256"] and core==m["inputs"]["mbdump.tar.bz2"],"alias source provenance")
    require(not a.database.exists(),"output already exists")
    with sqlite3.connect(a.database) as db:
        db.execute("PRAGMA journal_mode=OFF");db.execute("PRAGMA synchronous=OFF");db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-262144")
        db.execute("ATTACH DATABASE ? AS mb",(a.mb.resolve().as_uri()+"?mode=ro&immutable=1",));db.executescript(SCHEMA)
        total=build_from_core(db,a.core);counts=stats(db,total)
        require(counts["explicit_recording_aliases"]>0 and counts["official_edition_alternate_title_credit_keys"]>0,"empty alias evidence")
        for kind,table in (("recording","disc_recording"),("artist","disc_artist"),("release_group","disc_group")):
            require(db.execute(f"SELECT COUNT(*) FROM mb_explicit_alias a LEFT JOIN mb.{table} n ON n.id=a.entity_id WHERE a.kind=? AND n.id IS NULL",(kind,)).fetchone()[0]==0,"alias target missing")
        db.commit();db.execute("DETACH DATABASE mb");db.execute("VACUUM")
        require(db.execute("PRAGMA main.quick_check").fetchone()==("ok",),"alias integrity")
    doc={"scope":"musicbrainz_identity_scoped_aliases_not_cross_recording_equivalence","snapshot":m["snapshot"],"source_database_sha256":m["database_sha256"],"core_sha256":core,"database_sha256":digest(a.database),"counts":counts,"limitations":["Explicit source aliases retain locale, type, historical flags; search hints are not display names","Official edition title variants are evidence attached to the same recording ID, not inferred equivalence across recordings","Keep credit/duration/ISRC/version checks, reject ambiguous candidates; no title-only matching, genre or playback grants"]}
    a.manifest.write_text(json.dumps(doc,sort_keys=True)+"\n");print("ARIA_ALIAS_COUNTS",json.dumps(counts,sort_keys=True),flush=True)
if __name__=="__main__":main()
