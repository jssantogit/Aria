#!/usr/bin/env python3
"""Exact MusicBrainz URL crosswalk to three reference catalogs.

Candidate evidence only: explicit active links are not live provider
confirmation, do not admit rows to public search or imply playback.
No audio/artwork downloads; emits a private unsigned SQLite inventory.
"""
import argparse,collections,json,re,sqlite3,shutil,tempfile
from pathlib import Path
from urllib.parse import urlsplit,parse_qsl
from catalog_recording_tag_global_eligibility import tables,ident,boolean
from aria_source_index import require,digest,guid
from aria_index_catalog_mb_evidence import decode_text

WIDTH={"url":5,"link_type":16,"link":11,"link_attribute":3,"link_attribute_type":8,
 "l_artist_url":9,"l_release_url":9,"l_recording_url":9,"artist":19,"release":14,"recording":9,"release_status":6}
KINDS=("artist","release","recording")
PROVIDERS=("ams","spotify","youtube_music")
APPLE_ARTIST_STREAMING="63cc5d1f-f096-4c94-a43f-ecb32ea94161"
STREAM_TYPES={
 "artist":{"769085a1-c2f7-4c24-a532-2375a77693bd",APPLE_ARTIST_STREAMING},
 "release":{"08445ccf-7b99-4438-9f9a-fb9ac18099ee","320adf26-96fa-4183-9045-1f5f32f833cb"},
 "recording":{"7e41ef12-a124-4324-afdb-fdbae687a89c","b5f3058a-666c-406f-aafb-f9249fc7b122"},
}
APPLE_ARTIST="64785d6c-2eeb-4f86-9418-b6c2d6c53c13";YT_ARTIST="631712a0-7525-42ba-b7a3-605aa7a238c4"
VIDEO="112054d5-e706-4dd8-99ea-09aabee36cd6"
def rows(scratch,name):
    with (scratch/name).open("rb") as f:
        for raw in f:
            p=raw.rstrip(b"\n").split(b"\t")
            require(len(p)==WIDTH[name],"schema mismatch "+name)
            yield p
def exact_native(raw):
    try:
        u=urlsplit(decode_text(raw));path=u.path.strip("/").split("/")
        if u.scheme not in {"http","https"} or u.username or u.password or u.port or u.fragment:return None
        pairs=parse_qsl(u.query);query=dict(pairs);host=u.hostname
        if len(pairs)!=len(query):return None
        if host in {"music.apple.com","itunes.apple.com"}:
            parts=path[1:] if re.fullmatch("[a-z]{2}",path[0]) else path
            if parts and parts[0]=="artist":
                # Optional storefront and human-readable slug, never infer an
                # identity from either. Only the terminal numeric ID counts.
                if len(parts) not in (2,3) or set(query)-{"uo","at","ct","app","itsct","itscg"}:return None
                if len(parts)==3 and (parts[1] in ("",".","..") or
                    re.search(r"(?i)%(?![0-9a-f]{2})|%(?:2f|5c|00|25|2e)|\\",parts[1])):return None
                nid=parts[-1].removeprefix("id")
                return ("artist","ams",nid) if re.fullmatch("[1-9][0-9]{0,17}",nid) else None
        if "%" in u.path:return None
        if host=="open.spotify.com" and len(path)==2 and re.fullmatch("[A-Za-z0-9]{22}",path[1]):
            kind={"artist":"artist","album":"release","track":"recording"}.get(path[0])
            return (kind,"spotify",path[1]) if kind and not query else None
        if host in {"music.apple.com","itunes.apple.com"} and len(path)>=3 and re.fullmatch("[a-z]{2}",path[0]):
            kind={"artist":"artist","album":"release","song":"recording"}.get(path[1])
            nid=path[-1].removeprefix("id")
            if kind=="release" and "i" in query:kind,nid="recording",query["i"]
            if set(query)-{"i","uo","at","ct","app","itsct","itscg"}:return None
            return (kind,"ams",nid) if kind and re.fullmatch("[1-9][0-9]{0,17}",nid) else None
        if host=="music.youtube.com":
            if len(path)==2 and path[0]=="channel" and not query and re.fullmatch("UC[A-Za-z0-9_-]{22}",path[1]):
                return ("artist","youtube_music",path[1])
            if len(path)==2 and path[0]=="browse" and not query and re.fullmatch("MPREb_[A-Za-z0-9_-]{2,100}",path[1]):
                return ("release","youtube_music",path[1])
            if path==["playlist"] and set(query)=={"list"} and re.fullmatch("OLAK5uy_[A-Za-z0-9_-]{10,100}",query["list"]):
                return ("release","youtube_music","VL"+query["list"])
            if path==["watch"] and set(query)=={"v"} and re.fullmatch("[A-Za-z0-9_-]{11}",query["v"]):
                return ("recording","youtube_music",query["v"])
        return None
    except (ValueError,UnicodeError):return None
def relation_allowed(kind,provider,type_gid):
    if kind=="artist":
        if provider=="ams":return type_gid in (APPLE_ARTIST,APPLE_ARTIST_STREAMING)
        if provider=="youtube_music":return type_gid==YT_ARTIST
    return type_gid in STREAM_TYPES.get(kind,set())
def init(db):
    db.executescript("""
    PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF; PRAGMA temp_store=FILE;
    CREATE TABLE raw_links(kind TEXT,entity INTEGER,provider TEXT,native_id TEXT,rel_type TEXT,
      PRIMARY KEY(kind,entity,provider,native_id,rel_type)) WITHOUT ROWID;
    CREATE TABLE entity_keys(kind TEXT,entity INTEGER,mbid TEXT,
      PRIMARY KEY(kind,entity)) WITHOUT ROWID;
    """)
def summarize(db):
    # Quarantine reverse collisions as well as per-source entity ambiguity.
    # They remain in audit raw_links only; no ambiguity is silently selected.
    db.executescript("""
    CREATE TABLE eligible_raw AS SELECT DISTINCT e.kind,e.mbid,r.provider,r.native_id
      FROM raw_links r JOIN entity_keys e USING(kind,entity);
    CREATE INDEX er_native ON eligible_raw(kind,provider,native_id);
    CREATE INDEX er_entity ON eligible_raw(kind,mbid,provider);
    CREATE TABLE reverse_conflicts AS SELECT kind,provider,native_id
      FROM eligible_raw GROUP BY kind,provider,native_id HAVING COUNT(DISTINCT mbid)>1;
    CREATE INDEX rc ON reverse_conflicts(kind,provider,native_id);
    CREATE TABLE entity_conflicts AS SELECT kind,mbid,provider
      FROM eligible_raw GROUP BY kind,mbid,provider HAVING COUNT(DISTINCT native_id)>1;
    CREATE INDEX ec ON entity_conflicts(kind,mbid,provider);
    CREATE TABLE candidate_links AS SELECT e.* FROM eligible_raw e
      WHERE NOT EXISTS(SELECT 1 FROM reverse_conflicts r WHERE r.kind=e.kind AND r.provider=e.provider AND r.native_id=e.native_id)
      AND NOT EXISTS(SELECT 1 FROM entity_conflicts c WHERE c.kind=e.kind AND c.mbid=e.mbid AND c.provider=e.provider);
    CREATE UNIQUE INDEX candidate_native ON candidate_links(kind,provider,native_id);
    CREATE UNIQUE INDEX candidate_entity ON candidate_links(kind,mbid,provider);
    CREATE TABLE candidate_agreement AS SELECT kind,mbid,COUNT(*) AS independent_links
      FROM candidate_links GROUP BY kind,mbid;
    CREATE UNIQUE INDEX candidate_agreement_key ON candidate_agreement(kind,mbid);
    """)
    counts={}
    for kind in KINDS:
        counts[kind]={"links_by_provider":dict(db.execute("SELECT provider,count(*) FROM candidate_links WHERE kind=? GROUP BY provider",(kind,))),
            "linked_entities":dict(db.execute("SELECT independent_links,count(*) FROM candidate_agreement WHERE kind=? GROUP BY independent_links",(kind,))),
            "reverse_conflicts":db.execute("SELECT count(*) FROM reverse_conflicts WHERE kind=?",(kind,)).fetchone()[0],
            "entity_provider_conflicts":db.execute("SELECT count(*) FROM entity_conflicts WHERE kind=?",(kind,)).fetchone()[0]}
    return counts
def run(core,out,scratch,snapshot):
    require(not out.exists(),"output already exists")
    out.mkdir(parents=True);scratch.mkdir(parents=True)
    # One authenticated tar sweep; selected tables only. No external entity
    # or media fetch, no correlated giant per-card network crawl.
    for name,stream in tables(core,set(WIDTH)):
        with (scratch/name).open("wb") as f:shutil.copyfileobj(stream,f,1<<20)
        print("ARIA_REFERENCE_SPOOL",name,flush=True)
    require(all((scratch/n).is_file() for n in WIDTH),"missing source relation table")
    urls={}
    shapes=collections.Counter()
    for r in rows(scratch,"url"):
        parsed=exact_native(r[2])
        if parsed:urls[ident(r[0])]=parsed
        if parsed and parsed[:2]==("artist","ams"):
            shapes["storefront_free" if re.search(rb"apple.com/artist/",r[2]) else "regional"]+=1
    print("AMS_ARTIST_PATHS",dict(shapes),flush=True)
    types={}
    for r in rows(scratch,"link_type"):
        gid=r[3].decode("ascii");kind=r[4].decode("ascii")
        if r[5]==b"url" and kind in KINDS and not boolean(r[12]) and any(relation_allowed(kind,p,gid) for p in PROVIDERS):
            types[ident(r[0])]=(kind,gid)
    video={ident(r[0]) for r in rows(scratch,"link_attribute_type") if r[4].decode("ascii")==VIDEO}
    require(len(video)==1,"missing official video attribute")
    excluded={ident(r[0]) for r in rows(scratch,"link_attribute") if ident(r[1]) in video}
    active={}
    for r in rows(scratch,"link"):
        t=types.get(ident(r[1]));lid=ident(r[0])
        if t and not boolean(r[10]) and lid not in excluded:active[lid]=t
    db=sqlite3.connect(out/"reference-links-candidate.sqlite");init(db)
    for kind in KINDS:
        batch=[]
        for r in rows(scratch,"l_"+kind+"_url"):
            u=urls.get(ident(r[3]));rel=active.get(ident(r[1]))
            if not u or not rel or u[0]!=kind or rel[0]!=kind or not relation_allowed(kind,u[1],rel[1]):continue
            # No link currently awaiting edit approval counts as settled proof.
            if int(r[4])!=0:continue
            batch.append((kind,ident(r[2]),u[1],u[2],rel[1]))
            if len(batch)>=50000:
                db.executemany("INSERT OR IGNORE INTO raw_links VALUES(?,?,?,?,?)",batch);batch.clear()
        db.executemany("INSERT OR IGNORE INTO raw_links VALUES(?,?,?,?,?)",batch)
        wanted={row[0] for row in db.execute("SELECT DISTINCT entity FROM raw_links WHERE kind=?",(kind,))}
        official={ident(r[0]) for r in rows(scratch,"release_status") if decode_text(r[1]).lower()=="official"} if kind=="release" else set()
        if kind=="release":require(len(official)==1,"official release status")
        batch=[]
        for r in rows(scratch,kind):
            i=ident(r[0])
            if i not in wanted:continue
            if kind=="release" and (r[5]==b"\\N" or ident(r[5]) not in official):continue
            if kind=="recording" and boolean(r[8]):continue
            mbid=r[1].decode("ascii")
            if not guid(mbid):continue
            batch.append((kind,i,mbid))
            if len(batch)>=50000:
                db.executemany("INSERT INTO entity_keys VALUES(?,?,?)",batch);batch.clear()
        db.executemany("INSERT INTO entity_keys VALUES(?,?,?)",batch);db.commit()
        print("ARIA_REFERENCE_ENTITY",kind,len(wanted),db.execute("SELECT count(*) FROM entity_keys WHERE kind=?",(kind,)).fetchone()[0],flush=True)
    counts=summarize(db)
    # Retain audit of link conflicts without exporting internal source rows.
    db.executescript("DROP TABLE raw_links; DROP TABLE entity_keys; DROP TABLE eligible_raw;")
    db.commit();db.execute("VACUUM");db.close()
    meta={"schema":"aria-reference-url-candidates-v1","snapshot":snapshot,
        "scope":"unsigned_link_inventory_not_live_confirmation_not_public_admission",
        "counts":counts,"database_sha256":digest(out/"reference-links-candidate.sqlite")}
    (out/"summary.json").write_text(json.dumps(meta,indent=2,sort_keys=True))
    print("ARIA_REFERENCE_INVENTORY_COMPLETE",json.dumps(meta,sort_keys=True),flush=True)
if __name__=="__main__":
    ap=argparse.ArgumentParser();ap.add_argument("--core",type=Path,required=True);ap.add_argument("--out",type=Path,required=True);ap.add_argument("--scratch",type=Path,required=True);ap.add_argument("--snapshot",required=True);a=ap.parse_args()
    require(re.fullmatch(r"[0-9]{8}-[0-9]{6}",a.snapshot) is not None,"invalid verified snapshot date")
    run(a.core,a.out,a.scratch,a.snapshot)
