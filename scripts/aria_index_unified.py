#!/usr/bin/env python3
"""One offline, provenance-preserving Aria Index candidate. Never promote review rows."""
import argparse, collections, json, re, shutil, sqlite3, urllib.parse, urllib.request
from pathlib import Path
from aria_source_index import digest, guid, read, require, safe_text
from aria_source_recording_plan import baseline
from aria_source_provider_bridge import queue_rows
from aria_source_app_projection import strong, key, numeric

SNAPSHOT="20261216-002810"
SCOPE="unified_offline_candidate_not_production"
SCHEMA="""
CREATE TABLE consolidation_input(name TEXT PRIMARY KEY,sha256 TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE retained_receipt(name TEXT PRIMARY KEY, payload TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE signed_genre(mbid BLOB PRIMARY KEY, tag TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE signed_recording_genre(genre BLOB NOT NULL,recording BLOB NOT NULL,votes INTEGER NOT NULL,
 PRIMARY KEY(genre,recording)) WITHOUT ROWID;
CREATE INDEX signed_recording_lookup ON signed_recording_genre(recording,genre);
CREATE TABLE signed_recording_credit(recording BLOB NOT NULL,position INTEGER NOT NULL,artist BLOB NOT NULL,
 PRIMARY KEY(recording,position)) WITHOUT ROWID;
CREATE TABLE source_recording_review(source TEXT NOT NULL,tag TEXT NOT NULL,recording BLOB NOT NULL,lead BLOB NOT NULL,votes INTEGER NOT NULL,origin TEXT NOT NULL,
 PRIMARY KEY(source,tag,recording), FOREIGN KEY(source) REFERENCES source(id)) WITHOUT ROWID;
CREATE INDEX source_review_recording ON source_recording_review(recording,tag);
CREATE INDEX source_review_tag ON source_recording_review(tag,recording);
CREATE TABLE recording_metadata(mbid BLOB PRIMARY KEY,title TEXT NOT NULL,credit TEXT NOT NULL,lead BLOB NOT NULL,duration_ms INTEGER NOT NULL) WITHOUT ROWID;
CREATE TABLE recording_isrc(mbid BLOB NOT NULL,isrc TEXT NOT NULL,PRIMARY KEY(mbid,isrc)) WITHOUT ROWID;
CREATE TABLE recording_provider_hint(mbid BLOB NOT NULL,apple_id TEXT NOT NULL,PRIMARY KEY(mbid,apple_id)) WITHOUT ROWID;
CREATE TABLE artist_metadata(mbid BLOB PRIMARY KEY,name TEXT NOT NULL,apple_id_hint TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE artist_context(mbid BLOB NOT NULL,tag TEXT NOT NULL,PRIMARY KEY(mbid,tag)) WITHOUT ROWID;
CREATE TABLE verified_provider(kind TEXT NOT NULL,mbid BLOB NOT NULL,storefront TEXT NOT NULL,apple_id TEXT NOT NULL,proof TEXT NOT NULL,observation TEXT NOT NULL,
 PRIMARY KEY(kind,mbid,storefront,apple_id)) WITHOUT ROWID;
CREATE INDEX verified_provider_lookup ON verified_provider(kind,storefront,apple_id);
CREATE TABLE artwork_identity(kind TEXT NOT NULL,mbid BLOB NOT NULL,apple_id TEXT NOT NULL,evidence TEXT NOT NULL,
 PRIMARY KEY(kind,mbid,apple_id)) WITHOUT ROWID;
CREATE TABLE taxonomy_rym(qid TEXT NOT NULL,rym_id TEXT NOT NULL,mb_genre BLOB NOT NULL,label TEXT NOT NULL,
 PRIMARY KEY(qid,rym_id,mb_genre)) WITHOUT ROWID;
CREATE TABLE taxonomy_rejected(payload TEXT PRIMARY KEY,reason TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE taxonomy_parent(child_qid TEXT NOT NULL,parent_qid TEXT NOT NULL,origin TEXT NOT NULL,
 PRIMARY KEY(child_qid,parent_qid,origin)) WITHOUT ROWID;
CREATE VIEW taxonomy_rym_unambiguous AS SELECT a.* FROM taxonomy_rym a
 WHERE length(mb_genre)=16
 AND NOT EXISTS(SELECT 1 FROM taxonomy_rym b WHERE b.rym_id=a.rym_id AND (b.qid!=a.qid OR (length(b.mb_genre)=16 AND b.mb_genre!=a.mb_genre)))
 AND NOT EXISTS(SELECT 1 FROM taxonomy_rym b WHERE b.mb_genre=a.mb_genre AND (b.qid!=a.qid OR b.rym_id!=a.rym_id));
CREATE VIEW catalog_recording_genre AS
 SELECT g.tag,r.recording,r.votes,'signed_baseline' AS status,'musicbrainz' AS origin FROM signed_recording_genre r JOIN signed_genre g ON g.mbid=r.genre
 UNION ALL SELECT tag,recording,votes,'review_candidate',source FROM source_recording_review;
CREATE VIEW catalog_mbid_entity AS
 SELECT kind,mbid FROM usable_edge
 UNION SELECT 'recording',recording FROM signed_recording_genre
 UNION SELECT 'artist',artist FROM signed_recording_credit
 UNION SELECT 'recording',recording FROM source_recording_review
 UNION SELECT 'artist',lead FROM source_recording_review
 UNION SELECT kind,mbid FROM verified_provider
 UNION SELECT CASE kind WHEN 'album' THEN 'release_group' WHEN 'song' THEN 'recording' ELSE kind END,mbid FROM artwork_identity;
"""
QUERY="""SELECT DISTINCT ?genre ?rym ?mb ?label ?parent WHERE {
 ?genre wdt:P9173 ?rym .
 OPTIONAL { ?genre wdt:P8052 ?mb . }
 OPTIONAL { ?genre rdfs:label ?label FILTER(LANG(?label)="en") }
 OPTIONAL { ?genre wdt:P279 ?parent . ?parent wdt:P9173 ?parentRym . }
} LIMIT 20001"""
def dump(v): return json.dumps(v,ensure_ascii=False,sort_keys=True,separators=(",",":"))
def mbid(v):
    b=guid(v);require(b is not None,"invalid MBID");return b
def qid(v):
    require(isinstance(v,str) and re.fullmatch(r"https?://www\.wikidata\.org/entity/Q[1-9][0-9]*",v),"Wikidata entity")
    return v.rsplit("/",1)[1]
def taxonomy(db,report):
    rows=report["results"]["bindings"];require(0<len(rows)<20001,"empty or truncated RYM crosswalk")
    for row in rows:
        val=lambda k:row.get(k,{}).get("value","")
        q=qid(val("genre"));rym=val("rym");label=val("label")
        if not re.fullmatch(r"[a-z0-9ư_-]{1,200}",rym) or not safe_text(label,500) or (val("mb") and not guid(val("mb"))):
            db.execute("INSERT OR IGNORE INTO taxonomy_rejected VALUES(?,?)",(dump(row),"malformed external identifier or label"));continue
        m=mbid(val("mb")) if val("mb") else b""
        db.execute("INSERT OR IGNORE INTO taxonomy_rym VALUES(?,?,?,?)",(q,rym,m,label))
        if val("parent"):
            p=qid(val("parent"))
            if p!=q: db.execute("INSERT OR IGNORE INTO taxonomy_parent VALUES(?,?,?)",(q,p,"wikidata:P279"))
def fetch_taxonomy(path):
    url="https://query.wikidata.org/sparql?"+urllib.parse.urlencode({"query":QUERY,"format":"json"})
    req=urllib.request.Request(url,headers={"Accept":"application/sparql-results+json","User-Agent":"AriaIndex/1.0 (https://github.com/jssantogit/Aria; offline taxonomy crosswalk)"})
    with urllib.request.urlopen(req,timeout=90) as response:
        require(response.geturl().startswith("https://query.wikidata.org/"),"unexpected taxonomy redirect")
        raw=response.read(20_000_001)
    require(len(raw)<=20_000_000,"taxonomy receipt size")
    report=json.loads(raw);require(0<len(report["results"]["bindings"])<20001,"empty or truncated taxonomy receipt")
    path.write_bytes(raw)
def insert_review(db,q,h,v):
    wanted,_=queue_rows(q)
    sources={r[0] for r in db.execute("SELECT id FROM source")}
    for r in q["rows"]:
        require(r["source"] in sources,"unknown candidate source")
        db.execute("INSERT INTO source_recording_review VALUES(?,?,?,?,?,?)",
            (r["source"],r["exact_tag"],mbid(r["mbid"]),mbid(r["lead_mbid"]),r["votes"],r["source_origin"]))
    seed={r["mbid"]:r for r in h["recordings"]};arts={r["mbid"]:r for r in h["artists"]}
    require(len(seed)==len(h["recordings"]) and len(arts)==len(h["artists"]),"duplicate hints")
    for g,r in seed.items():
        require(g in wanted and wanted[g]["lead"]==r["lead_mbid"],"queue metadata identity")
        require(safe_text(r["title"],300) and safe_text(r["credit"],500) and type(r["duration_ms"]) is int and r["duration_ms"]>0,"metadata")
        db.execute("INSERT INTO recording_metadata VALUES(?,?,?,?,?)",(mbid(g),r["title"],r["credit"],mbid(r["lead_mbid"]),r["duration_ms"]))
        db.executemany("INSERT INTO recording_isrc VALUES(?,?)",[(mbid(g),c) for c in r["isrcs"]])
        db.executemany("INSERT INTO recording_provider_hint VALUES(?,?)",[(mbid(g),a) for a in r["linked_song_ids"]])
    for g,r in arts.items():
        require(numeric(r["apple_id"]) and safe_text(r["name"],200),"artist hint")
        db.execute("INSERT INTO artist_metadata VALUES(?,?,?)",(mbid(g),r["name"],r["apple_id"]))
        db.executemany("INSERT INTO artist_context VALUES(?,?)",[(mbid(g),t) for t in r["routes"]])
    owners={}
    for kind,items in (("recording",v["recordings"]),("artist",v["artists"])):
        for r in items:
            g=r["mbid"];a=r["apple_id"];market=r["storefront"]
            s=seed.get(g) if kind=="recording" else arts.get(g)
            require(s is not None and market=="br" and numeric(a),"missing provider identity")
            if kind=="recording": require(strong(s,r),"recording identity not proven")
            else: require(a==s["apple_id"] and key(r["name"])==key(s["name"]),"artist identity not proven")
            require(owners.setdefault((kind,market,a),g)==g,"provider identity collision")
            proof=r.get("proof") if kind=="recording" else "direct_artist_link_and_metadata"
            db.execute("INSERT INTO verified_provider VALUES(?,?,?,?,?,?)",(kind,mbid(g),market,a,proof,dump(r)))
def add_artwork(db,art):
    require(art["schema"]==1 and art["purpose"]=="typed_artwork_only_not_catalog_or_playback" and art["snapshot"]==SNAPSHOT,"artwork scope")
    for r in art["rows"]:
        require(r["kind"] in {"album","artist","song"} and numeric(r["apple_id"]),"artwork type")
        db.execute("INSERT INTO artwork_identity VALUES(?,?,?,?)",(r["kind"],mbid(r["mbid"]),r["apple_id"],dump(r)))
def consolidate(a):
    paths={k:getattr(a,k) for k in ("database","manifest","editorial","queue","hints","verified","artwork","taxonomy")}
    m=read(a.manifest);q=read(a.queue);h=read(a.hints);v=read(a.verified)
    dbhash=digest(a.database);queuehash=digest(a.queue)
    require(m["scope"]=="identity_source_and_typed_candidate_index" and m["census_snapshot"]==SNAPSHOT and m["database_sha256"]==dbhash and m["portable_sha256"]==digest(a.editorial),"source database or editorial seed")
    require(q["scope"]=="precomputed_review_candidates_not_production" and h["scope"]=="typed_offline_provider_identity_hints_not_availability" and v["scope"]=="br_metadata_identity_only_no_playback","scope")
    require(all(r["snapshot"]==SNAPSHOT and r["source_index_sha256"]==dbhash for r in (q,h,v)) and h["queue_sha256"]==v["queue_sha256"]==queuehash and q["base"]==h["base"]==m["base"],"input provenance")
    require(not a.output.exists(),"output already exists")
    shutil.copyfile(a.database,a.output)
    with sqlite3.connect(a.output) as db:
        db.execute("PRAGMA foreign_keys=ON")
        db.executescript(SCHEMA)
        db.executemany("INSERT INTO consolidation_input VALUES(?,?)",[(k,digest(p)) for k,p in paths.items()])
        db.executemany("INSERT INTO retained_receipt VALUES(?,?)",[(k,paths[k].read_text(encoding="utf-8")) for k in ("manifest","editorial","taxonomy")])
        def signed(g,tag,r,votes,artists):
            db.execute("INSERT OR IGNORE INTO signed_genre VALUES(?,?)",(mbid(g),tag))
            db.execute("INSERT INTO signed_recording_genre VALUES(?,?,?)",(mbid(g),mbid(r),votes))
            db.executemany("INSERT OR IGNORE INTO signed_recording_credit VALUES(?,?,?)",[(mbid(r),i,mbid(artist)) for i,artist in enumerate(artists)])
        base,known=baseline(a.bundle,signed)
        require(base==m["base"],"signed baseline changed")
        insert_review(db,q,h,v)
        require(not db.execute("SELECT 1 FROM source_recording_review q JOIN signed_recording_genre s ON q.recording=s.recording LIMIT 1").fetchone(),"review overlaps signed baseline")
        add_artwork(db,read(a.artwork));taxonomy(db,read(a.taxonomy))
        count=lambda sql:db.execute(sql).fetchone()[0]
        stats={"registered_sources":count("SELECT COUNT(*) FROM source"),"sources_with_usable_edges":count("SELECT COUNT(DISTINCT source) FROM usable_edge"),"usable_identity_edges":count("SELECT COUNT(*) FROM usable_edge"),"signed_recordings":base["recordings"],"signed_artists":base["artists"],"signed_genres":base["shards"],
            "review_recordings":count("SELECT COUNT(DISTINCT recording) FROM source_recording_review"),"review_recording_genre_pairs":count("SELECT COUNT(*) FROM (SELECT DISTINCT recording,tag FROM source_recording_review)"),
            "recording_metadata":count("SELECT COUNT(*) FROM recording_metadata"),"verified_recordings":count("SELECT COUNT(DISTINCT mbid) FROM verified_provider WHERE kind='recording'"),"verified_artists":count("SELECT COUNT(DISTINCT mbid) FROM verified_provider WHERE kind='artist'"),"verified_provider_pairs":count("SELECT COUNT(*) FROM verified_provider"),"artwork_hints":count("SELECT COUNT(*) FROM artwork_identity"),
            "rym_rejected_rows":count("SELECT COUNT(*) FROM taxonomy_rejected"),"rym_qids":count("SELECT COUNT(DISTINCT qid) FROM taxonomy_rym"),"rym_exact_mb_genres":count("SELECT COUNT(DISTINCT mb_genre) FROM taxonomy_rym_unambiguous"),"rym_signed_genre_matches":count("SELECT COUNT(DISTINCT t.mb_genre) FROM taxonomy_rym_unambiguous t JOIN signed_genre g ON g.mbid=t.mb_genre"),"wikidata_parent_edges":count("SELECT COUNT(*) FROM taxonomy_parent"),
            "rym_scope":"Wikidata CC0 external identifiers and Wikidata P279, not copied RYM hierarchy"}
        require(stats["review_recordings"]==q["summary"]["queue_distinct_recordings"] and stats["recording_metadata"]==h["summary"]["resolved_recording_metadata"],"lost records")
        require(stats["verified_provider_pairs"]==len(v["recordings"])+len(v["artists"]) and stats["artwork_hints"]==len(read(a.artwork)["rows"]),"lost provider data")
        require(db.execute("PRAGMA quick_check").fetchone()==("ok",),"integrity")
        manifest={"schema":1,"scope":SCOPE,"snapshot":SNAPSHOT,"base":base,"counts":stats,"inputs":{k:digest(p) for k,p in paths.items()},"attribution":["MusicBrainz contributors: core CC0, derived CC BY-NC-SA 3.0","Wikidata contributors CC0; RYM external identifiers are references only","VocaDB contributors CC BY"]}
        db.execute("INSERT INTO meta VALUES(?,?)",("consolidation_manifest",dump(manifest)))
    manifest["database_sha256"]=digest(a.output)
    a.summary.write_text(dump(manifest)+"\n")
    print("ARIA_UNIFIED_INDEX",dump(stats))
def main():
    p=argparse.ArgumentParser();sub=p.add_subparsers(dest="command",required=True)
    f=sub.add_parser("fetch-taxonomy");f.add_argument("output",type=Path)
    c=sub.add_parser("build")
    for k in ("database","manifest","editorial","queue","hints","verified","artwork","taxonomy","bundle","output","summary"):
        c.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args()
    if a.command=="fetch-taxonomy":fetch_taxonomy(a.output)
    else:consolidate(a)
if __name__=="__main__":main()
