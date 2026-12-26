#!/usr/bin/env python3
"""Gap study. Exact community tags and sourced artist claims only; no audio.
Keep artist/release/recording evidence and related discographies separate.
Read-only snapshot, no published family or channel changes."""
import argparse,collections,hashlib,json,re,sqlite3,tempfile,time,unicodedata,urllib.parse,urllib.request
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,read,require
from aria_index_static_projection import selected,NEEDED
from catalog_recording_tag_global_eligibility import tables,fields,ident
from aria_index_depth import clean

TARGETS=("progressive death metal","raw black metal","technical death metal","djent","progressive metal","v-pop","t-pop","clube da esquina","música caipira","frevo de bloco","frevo de rua","frevo elétrico","frevo-canção","xaxado","celtic folk","drone ambient","p-pop","reggae fusion","soleá","space music","traditional gospel","youth crew")
QIDS={"Q542971":"progressive death metal","Q28328303":"raw black metal"}
SEEDS=[
    dict(route="progressive death metal",name="Edge of Sanity",metal_id="106",source="https://www.metal-archives.com/bands/Edge_of_Sanity/106"),
    dict(route="raw black metal",name="Black Cilice",metal_id="3540293449",source="https://www.metal-archives.com/bands/Black_Cilice/"),
]
def norm(s):return " ".join(unicodedata.normalize("NFKC",s).casefold().split())
def scan_tags(path,db):
    tags={}
    for _,stream in tables(path,{"tag"}):
        for p in fields(stream,"tag"):
            name=norm(clean(p[1]))
            if name in TARGETS:tags[ident(p[0])]=name
    db.execute("CREATE TEMP TABLE gap_tag(route TEXT,kind TEXT,source_id INTEGER,tag_id INTEGER,votes INTEGER,PRIMARY KEY(route,kind,source_id,tag_id)) WITHOUT ROWID")
    def rows(kind,stream):
        for raw in stream:
            p=raw.rstrip(b"\n").split(b"\t");require(len(p)==4,"tag row width")
            if (tag:=ident(p[1])) in tags and (votes:=int(p[2]))!=0:
                yield tags[tag],kind,ident(p[0]),tag,votes
    for name,stream in tables(path,{"artist_tag","recording_tag","release_group_tag"}):
        db.executemany("INSERT INTO gap_tag VALUES(?,?,?,?,?)",rows(name.removesuffix("_tag"),stream))
    # Snapshot integer IDs are not portable. Resolve the signed newer core
    # IDs to UUIDs first, then join the old base on exact UUID, never ID alone.
    wanted={kind:{r[0] for r in db.execute("SELECT DISTINCT source_id FROM gap_tag WHERE kind=?",(kind,))}
            for kind in ("artist","recording","release_group")}
    db.execute("CREATE TEMP TABLE gap_uuid(kind TEXT,source_id INTEGER,mbid BLOB,PRIMARY KEY(kind,source_id)) WITHOUT ROWID")
    # The independently pinned official-editions component is from the exact
    # same signed 20261226 core and contains full recording + group UUID maps.
    # It has no native artist UUID table, so leave artist source IDs unresolved.
    for kind,table in (("recording","edition_recording_identity"),("release_group","edition_group_identity")):
        db.execute("INSERT INTO gap_uuid SELECT ?,e.id,e.mbid FROM editions."+table+" e JOIN (SELECT DISTINCT source_id FROM gap_tag WHERE kind=?) x ON x.source_id=e.id",(kind,kind))
        require(db.execute("SELECT COUNT(*) FROM gap_uuid WHERE kind=?",(kind,)).fetchone()[0]==len(wanted[kind]),"incomplete edition snapshot identity "+kind)
    require(db.execute("SELECT COUNT(*) FROM gap_uuid WHERE kind='artist'").fetchone()[0]==0,"artist IDs must not be guessed")
    db.execute("ALTER TABLE gap_tag RENAME TO gap_tag_raw")
    db.execute("CREATE TEMP TABLE gap_tag(route TEXT,kind TEXT,source_id INTEGER,tag_id INTEGER,votes INTEGER,PRIMARY KEY(route,kind,source_id,tag_id)) WITHOUT ROWID")
    mapped={}
    for kind,table in (("artist","disc_artist"),("recording","disc_recording"),("release_group","disc_group")):
        db.execute(f"INSERT INTO gap_tag SELECT g.route,g.kind,e.id,g.tag_id,g.votes FROM gap_tag_raw g JOIN gap_uuid u ON u.kind=g.kind AND u.source_id=g.source_id JOIN base.{table} e ON e.mbid=u.mbid WHERE g.kind=?",(kind,))
        mapped[kind]=dict(snapshot_entities=len(wanted[kind]),base_entities=db.execute("SELECT COUNT(DISTINCT source_id) FROM gap_tag WHERE kind=?",(kind,)).fetchone()[0])
    return tags,mapped
def snapshot(a):
    here=Path(__file__).parent
    NEEDED["gap-study"]=("base","bank","editions")
    with tempfile.TemporaryDirectory(dir=a.work) as td:
        db,full,fsha=selected(Path(td),"gap-study",read(here/"aria_index_full_package_pins.json"),read(here/"aria_index_restore_proof_pins.json"))
        try:
            edition=full["components"]["editions"]
            require(a.source_snapshot=="20261226-002605" and edition["edition_snapshot"]==a.source_snapshot and edition["core_sha256"]==a.core_sha256,"edition signed core identity mismatch")
            db.execute("PRAGMA query_only=OFF") # attached databases remain immutable + mode=ro
            tags,mapped=scan_tags(a.derived,db)
            db.executescript("""
            CREATE TEMP TABLE positive(route TEXT,kind TEXT,source_id INTEGER,PRIMARY KEY(route,kind,source_id)) WITHOUT ROWID;
            INSERT INTO positive SELECT route,kind,source_id FROM gap_tag GROUP BY route,kind,source_id HAVING MIN(votes)>0;
            CREATE TEMP TABLE artist_context(route TEXT,recording INTEGER,PRIMARY KEY(route,recording)) WITHOUT ROWID;
            INSERT OR IGNORE INTO artist_context
              SELECT p.route,r.id FROM positive p
              JOIN base.disc_credit_artist ca ON ca.artist=p.source_id
              JOIN base.disc_credit c ON c.id=ca.credit AND c.expected_artists=1
              JOIN base.disc_recording r ON r.credit_id=ca.credit AND r.is_video=0
              WHERE p.kind='artist' AND ca.position=0
              AND NOT EXISTS(SELECT 1 FROM gap_tag n WHERE n.route=p.route AND n.kind='recording' AND n.source_id=r.id AND n.votes<0);
            CREATE TEMP TABLE release_context(route TEXT,recording INTEGER,PRIMARY KEY(route,recording)) WITHOUT ROWID;
            INSERT OR IGNORE INTO release_context
              SELECT p.route,r.id FROM positive p JOIN base.disc_group_recording gr ON gr.release_group=p.source_id
              JOIN base.disc_recording r ON r.id=gr.recording AND r.is_video=0 WHERE p.kind='release_group'
              AND NOT EXISTS(SELECT 1 FROM gap_tag n WHERE n.route=p.route AND n.kind='recording' AND n.source_id=r.id AND n.votes<0);
            CREATE TEMP TABLE artist_groups(route TEXT,release_group INTEGER,PRIMARY KEY(route,release_group)) WITHOUT ROWID;
            INSERT OR IGNORE INTO artist_groups
              SELECT p.route,g.id FROM positive p JOIN base.disc_credit_artist ca ON ca.artist=p.source_id
              JOIN base.disc_credit c ON c.id=ca.credit AND c.expected_artists=1
              JOIN base.disc_group g ON g.credit_id=ca.credit
              WHERE p.kind='artist' AND ca.position=0
              AND NOT EXISTS(SELECT 1 FROM gap_tag n WHERE n.route=p.route AND n.kind='release_group' AND n.source_id=g.id AND n.votes<0);
            """)
            count=lambda sql,*args:db.execute(sql,args).fetchone()[0]
            stats={}
            for route in TARGETS:
                # No implicit genre grant: raw positive claims, direct entity, and context distinctly reported.
                ids=db.execute("SELECT id,state,genre_mbid FROM bank.route WHERE lower(id)=? OR lower(title)=?",(route,route)).fetchall()
                rid=ids[0]["id"] if len(ids)==1 else route
                row=dict(route_id=rid,bank_state=ids[0]["state"] if len(ids)==1 else "unresolved",official_mb_genre=bool(len(ids)==1 and ids[0]["genre_mbid"]))
                for kind,table,membership,field in (("artist","disc_artist","route_artist","artist"),("recording","disc_recording","route_recording","recording"),("release_group","disc_group","route_release_group","release_group")):
                    condition=" AND e.is_video=0" if kind=="recording" else ""
                    sql=f"SELECT COUNT(*) FROM positive p JOIN base.{table} e ON e.id=p.source_id WHERE p.route=? AND p.kind=?"+condition
                    row[kind]=count(sql,route,kind)
                    row[kind+"_new"]=count(sql+f" AND NOT EXISTS(SELECT 1 FROM bank.{membership} b WHERE b.route=? AND b.{field}=p.source_id)",route,kind,rid)
                    row[kind+"_negative"]=count("SELECT COUNT(DISTINCT source_id) FROM gap_tag WHERE route=? AND kind=? AND votes<0",route,kind)
                row["related_tracks_from_artists"]=count("SELECT COUNT(*) FROM artist_context a WHERE a.route=? AND NOT EXISTS(SELECT 1 FROM positive p WHERE p.route=a.route AND p.kind='recording' AND p.source_id=a.recording)",route)
                row["related_tracks_from_releases"]=count("SELECT COUNT(*) FROM release_context a WHERE a.route=? AND NOT EXISTS(SELECT 1 FROM positive p WHERE p.route=a.route AND p.kind='recording' AND p.source_id=a.recording)",route)
                row["related_release_groups_from_artists"]=count("SELECT COUNT(*) FROM artist_groups a WHERE a.route=? AND NOT EXISTS(SELECT 1 FROM positive p WHERE p.route=a.route AND p.kind='release_group' AND p.source_id=a.release_group)",route)
                row["albums_direct"]=count("SELECT COUNT(*) FROM positive p JOIN base.disc_group g ON g.id=p.source_id JOIN base.disc_group_type t ON t.id=g.primary_type WHERE p.route=? AND p.kind='release_group' AND lower(t.name)='album'",route)
                row["artist_sample"]=[dict(name=x["name"],mbid=str(UUID(bytes=x["mbid"]))) for x in db.execute("SELECT e.mbid,e.name FROM positive p JOIN base.disc_artist e ON e.id=p.source_id WHERE p.route=? AND p.kind='artist' ORDER BY e.name LIMIT 10",(route,))]
                stats[route]=row
            evidence=[]
            for kind,table in (("artist","disc_artist"),("recording","disc_recording"),("release_group","disc_group")):
                for x in db.execute(f"SELECT g.route,g.source_id,e.mbid,g.tag_id,g.votes FROM gap_tag g JOIN base.{table} e ON e.id=g.source_id WHERE g.kind=?"+(" AND e.is_video=0" if kind=="recording" else "")+" ORDER BY g.route,g.source_id,g.tag_id",(kind,)):
                    evidence.append(dict(route=x["route"],kind=kind,mbid=str(UUID(bytes=x["mbid"])),tag_id=x["tag_id"],votes=x["votes"],source="musicbrainz_signed_community_tag"))
            a.out.mkdir(exist_ok=True)
            (a.out/"free-tag-evidence.json").write_text(json.dumps(evidence,ensure_ascii=False,sort_keys=True)+"\n")
            report=dict(generation=full["generation"],full_proof_sha256=fsha,source_snapshot=a.source_snapshot,base_snapshot="20261216-002810",derived_sha256=digest(a.derived),core_sha256=a.core_sha256,edition_component=edition,artist_coverage="unresolved native artist tags; no guessed mapping",mapped_entities=mapped,tag_ids=tags,counts=stats,scope="candidate_exact_recording_group_community_tags_edition_bridge_not_promoted",attribution="MusicBrainz supplementary data CC BY-NC-SA 3.0; core CC0",evidence_sha256=digest(a.out/"free-tag-evidence.json"))
            (a.out/"report.json").write_text(json.dumps(report,ensure_ascii=False,sort_keys=True)+"\n")
            print("ARIA_METAL_EDITION_BRIDGE "+json.dumps(report,ensure_ascii=False,sort_keys=True),flush=True)
        finally:db.close()


def main():
    p=argparse.ArgumentParser();p.add_argument("--work",type=Path,required=True);p.add_argument("--derived",type=Path,required=True);p.add_argument("--core-sha256",required=True);p.add_argument("--source-snapshot",required=True);p.add_argument("--out",type=Path,required=True);a=p.parse_args();a.work.mkdir(parents=True,exist_ok=True);snapshot(a)
if __name__=="__main__":main()
