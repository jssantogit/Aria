#!/usr/bin/env python3
"""Build an authenticated, queryable route membership sidecar over the full MB
catalog. Artist inference is artist-only. Release tags are release-only."""
import argparse,collections,json,sqlite3,uuid
from pathlib import Path
from aria_source_index import digest,read,require
from catalog_musicbrainz_editorial_inventory import read_categories

SCHEMA="""
CREATE TABLE route(id TEXT PRIMARY KEY,title TEXT NOT NULL,genre_mbid BLOB UNIQUE,state TEXT NOT NULL,kind TEXT NOT NULL) WITHOUT ROWID;
CREATE TABLE route_parent(route TEXT NOT NULL,parent TEXT NOT NULL,origin TEXT NOT NULL,PRIMARY KEY(route,parent)) WITHOUT ROWID;
CREATE TABLE route_recording(route TEXT NOT NULL,recording INTEGER NOT NULL,recording_mbid BLOB NOT NULL,direct_votes INTEGER NOT NULL,prior_confirmed INTEGER NOT NULL,PRIMARY KEY(route,recording)) WITHOUT ROWID;
CREATE TABLE route_artist(route TEXT NOT NULL,artist INTEGER NOT NULL,artist_mbid BLOB NOT NULL,direct_votes INTEGER NOT NULL,inference_class TEXT,inference_support INTEGER,inference_sample INTEGER,agreement_bp INTEGER,PRIMARY KEY(route,artist)) WITHOUT ROWID;
CREATE TABLE route_release_group(route TEXT NOT NULL,release_group INTEGER NOT NULL,release_group_mbid BLOB NOT NULL,direct_votes INTEGER NOT NULL,PRIMARY KEY(route,release_group)) WITHOUT ROWID;
"""
def choose(review,wave,categories):
    existing={r["route"]:r for r in review["editorial_routes"]}
    current={r["route"]:r for r in categories}
    require(set(existing)==set(current),"editorial routes changed")
    resolved={r["route"]:r["native"]["mb_genre"] for r in existing.values() if r["native"]}
    native={r["mb_genre"]:r for r in review["native_expansion_priority"]}
    result={r:dict(route=r,title=v["title"],mb_genre=resolved.get(r),state="existing_source_mapping" if r in resolved else "unresolved",kind="editorial_route",parents=[(current[r]["parent"],"existing_editorial_navigation")] if current[r]["parent"] else []) for r,v in existing.items()}
    used=set(resolved.values())
    require(len(used)==len(resolved),"duplicate existing mapping")
    for p in wave["new_style_routes"]:
        rid,mid,q=p["route"],p["mb_genre"],p["wikidata_anchor"]
        require(rid not in result and mid in native and mid not in used,"duplicate or unknown native style")
        n=native[mid]
        require(n["label"]==rid and n["wikidata_anchor"]==q and p["kind"]=="genre_or_style","native identity mismatch")
        require(any(t["label"]=="music genre" for t in n["source_type_claims"]),"source type missing")
        actual={r for v in n["source_parent_review"] for r in v["existing_routes"]}
        require(p["reviewed_parents"] and set(p["reviewed_parents"])==actual and actual<=set(current),"unanchored parent")
        result[rid]=dict(route=rid,title=rid.title(),mb_genre=mid,state="reviewed_new_source_style",kind=p["kind"],parents=[(r,"reviewed_wikidata_P279_anchor") for r in sorted(actual)])
        used.add(mid)
    for p in wave["existing_route_repairs"]:
        rid,mid,q=p["route"],p["mb_genre"],p["wikidata_anchor"]
        require(rid in result and result[rid]["mb_genre"] is None and mid in native and mid not in used,"repair collision")
        hits=[x for x in existing[rid]["lexical_candidate_review"] if x["namespace"]=="wikidata" and x.get("mb_genre")]
        require(len(hits)==1 and hits[0]["id"]==q and hits[0]["mb_genre"]==mid and native[mid]["wikidata_anchor"]==q,"ambiguous lexical repair")
        result[rid].update(mb_genre=mid,state="reviewed_existing_route_identity")
        used.add(mid)
    def walk(r,stack):
        require(r not in stack,"taxonomy cycle")
        for p,_ in result[r]["parents"]:
            require(p in result,"missing parent")
            walk(p,stack|{r})
    for r in result:walk(r,set())
    return result

def project(db,routes):
    db.executescript(SCHEMA)
    db.executemany("INSERT INTO route VALUES(?,?,?,?,?)",((r,v["title"],uuid.UUID(v["mb_genre"]).bytes if v["mb_genre"] else None,v["state"],v["kind"]) for r,v in routes.items()))
    db.executemany("INSERT INTO route_parent VALUES(?,?,?)",((r,p,o) for r,v in routes.items() for p,o in v["parents"]))
    db.executescript("""
    CREATE TEMP TABLE route_genre(route TEXT PRIMARY KEY,genre INTEGER UNIQUE NOT NULL) WITHOUT ROWID;
    INSERT INTO route_genre SELECT r.id,g.id FROM route r JOIN base.full_genre g ON g.mbid=r.genre_mbid;
    INSERT INTO route_recording
      SELECT t.route,g.entity_id,r.mbid,g.votes,0
      FROM route_genre t JOIN base.global_direct_genre g ON g.genre=t.genre AND g.entity='recording' AND g.votes>0
      JOIN base.disc_recording r ON r.id=g.entity_id AND r.is_video=0
      WHERE NOT EXISTS(SELECT 1 FROM base.full_genre_quarantine q WHERE q.recording=r.id AND q.genre=t.genre);
    INSERT INTO route_recording
      SELECT t.route,f.recording,r.mbid,0,1
      FROM route_genre t JOIN base.full_recording_genre f ON f.genre=t.genre JOIN base.disc_recording r ON r.id=f.recording AND r.is_video=0
      WHERE NOT EXISTS(SELECT 1 FROM base.full_genre_quarantine q WHERE q.recording=r.id AND q.genre=t.genre)
        AND NOT EXISTS(SELECT 1 FROM base.global_direct_genre g WHERE g.genre=t.genre AND g.entity='recording' AND g.entity_id=r.id AND g.votes<0)
      ON CONFLICT(route,recording) DO UPDATE SET prior_confirmed=1;
    INSERT INTO route_artist
      SELECT t.route,a.id,a.mbid,g.votes,NULL,NULL,NULL,NULL
      FROM route_genre t JOIN base.global_direct_genre g ON g.genre=t.genre AND g.entity='artist' AND g.votes>0
      JOIN base.disc_artist a ON a.id=g.entity_id;
    INSERT INTO route_artist
      SELECT t.route,a.id,a.mbid,0,i.classification,i.support,i.classified_recordings,i.agreement_bp
      FROM route_genre t JOIN inf.global_artist_genre_inference i ON i.genre_id=t.genre
      JOIN base.disc_artist a ON a.id=i.artist_id AND a.mbid=i.artist_mbid
      WHERE i.disposition!='quarantine_negative_artist_vote'
        AND NOT EXISTS(SELECT 1 FROM base.global_direct_genre g WHERE g.genre=t.genre AND g.entity='artist' AND g.entity_id=a.id AND g.votes<0)
      ON CONFLICT(route,artist) DO UPDATE SET inference_class=excluded.inference_class,inference_support=excluded.inference_support,inference_sample=excluded.inference_sample,agreement_bp=excluded.agreement_bp;
    INSERT INTO route_release_group
      SELECT t.route,a.id,a.mbid,g.votes FROM route_genre t JOIN base.global_direct_genre g ON g.genre=t.genre AND g.entity='release_group' AND g.votes>0
      JOIN base.disc_group a ON a.id=g.entity_id;
    """)
    require(db.execute("SELECT COUNT(*) FROM route_genre").fetchone()[0]==sum(r["mb_genre"] is not None for r in routes.values()),"missing MB genre identity")
    # The source snapshot is pinned and UUIDs are included as stable keys. Each
    # page can query the primary key (route, entity id), independent of preview.
    counts=dict(routes=len(routes),mapped=sum(r["mb_genre"] is not None for r in routes.values()),new_styles=sum(r["state"]=="reviewed_new_source_style" for r in routes.values()),repaired=sum(r["state"]=="reviewed_existing_route_identity" for r in routes.values()))
    queries={
      "recording_pairs":"SELECT COUNT(*) FROM route_recording",
      "distinct_recordings":"SELECT COUNT(DISTINCT recording) FROM route_recording",
      "direct_recording_pairs":"SELECT COUNT(*) FROM route_recording WHERE direct_votes>0",
      "prior_confirmed_pairs":"SELECT COUNT(*) FROM route_recording WHERE prior_confirmed=1",
      "artist_pairs":"SELECT COUNT(*) FROM route_artist",
      "distinct_artists":"SELECT COUNT(DISTINCT artist) FROM route_artist",
      "direct_artist_pairs":"SELECT COUNT(*) FROM route_artist WHERE direct_votes>0",
      "predominant_inference_only_pairs":"SELECT COUNT(*) FROM route_artist WHERE direct_votes=0 AND inference_class='predominant_inferred'",
      "secondary_inference_only_pairs":"SELECT COUNT(*) FROM route_artist WHERE direct_votes=0 AND inference_class='secondary_inferred'",
      "release_group_pairs":"SELECT COUNT(*) FROM route_release_group",
      "distinct_release_groups":"SELECT COUNT(DISTINCT release_group) FROM route_release_group",
      "video_pairs":"SELECT COUNT(*) FROM route_recording t JOIN base.disc_recording r ON r.id=t.recording WHERE r.is_video!=0",
      "negative_recording_pairs":"SELECT COUNT(*) FROM route_recording t JOIN route_genre x ON x.route=t.route JOIN base.global_direct_genre g ON g.genre=x.genre AND g.entity='recording' AND g.entity_id=t.recording WHERE g.votes<0",
      "negative_artist_pairs":"SELECT COUNT(*) FROM route_artist t JOIN route_genre x ON x.route=t.route JOIN base.global_direct_genre g ON g.genre=x.genre AND g.entity='artist' AND g.entity_id=t.artist WHERE g.votes<0",
      "quarantine_recording_pairs":"SELECT COUNT(*) FROM route_recording t JOIN route_genre x ON x.route=t.route JOIN base.full_genre_quarantine q ON q.genre=x.genre AND q.recording=t.recording"
    }
    counts.update({k:db.execute(sql).fetchone()[0] for k,sql in queries.items()})
    require(not any(counts[k] for k in ("video_pairs","negative_recording_pairs","negative_artist_pairs","quarantine_recording_pairs")),"invalid membership")
    cols=collections.defaultdict(dict)
    for name,query in (
      ("recordings","SELECT route,COUNT(*) FROM route_recording GROUP BY route"),
      ("artists_direct","SELECT route,COUNT(*) FROM route_artist WHERE direct_votes>0 GROUP BY route"),
      ("artists_predominant_only","SELECT route,COUNT(*) FROM route_artist WHERE direct_votes=0 AND inference_class='predominant_inferred' GROUP BY route"),
      ("artists_secondary_only","SELECT route,COUNT(*) FROM route_artist WHERE direct_votes=0 AND inference_class='secondary_inferred' GROUP BY route"),
      ("release_groups_direct","SELECT route,COUNT(*) FROM route_release_group GROUP BY route")):
        for rid,n in db.execute(query):cols[rid][name]=n
    details=[dict(v,counts=cols[r]) for r,v in sorted(routes.items())]
    db.commit();require(db.execute("PRAGMA main.quick_check").fetchone()==("ok",),"integrity")
    return counts,details
def main():
    p=argparse.ArgumentParser()
    for k in ("base","base-manifest","inference","inference-manifest","review","wave","database","manifest"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args();bm=read(a.base_manifest);im=read(a.inference_manifest);review=read(a.review);wave=read(a.wave)
    require(bm["scope"]=="global_musicbrainz_unified_candidate_not_production" and digest(a.base)==bm["database_sha256"],"base provenance")
    require(im["scope"]=="global_artist_genre_inference_review_not_recording_genre_grants" and digest(a.inference)==im["database_sha256"] and im["base_sha256"]==bm["database_sha256"] and im["snapshot"]==bm["snapshot"],"inference provenance")
    require(review["scope"]=="taxonomy_review_priorities_not_genre_grants" and review["inference_sha256"]==im["database_sha256"] and wave["scope"]=="aria_database_taxonomy_review_wave_1","review provenance")
    routes=choose(review,wave,read_categories(Path(".")))
    require(not a.database.exists(),"output exists")
    with sqlite3.connect(a.database) as db:
        db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-262144")
        for name,path in (("base",a.base),("inf",a.inference)):db.execute("ATTACH DATABASE ? AS "+name,(path.resolve().as_uri()+"?mode=ro&immutable=1",))
        counts,details=project(db,routes)
    doc=dict(scope="catalog_route_membership_candidate_not_production",snapshot=bm["snapshot"],base_sha256=bm["database_sha256"],inference_sha256=im["database_sha256"],review_sha256=digest(a.review),wave_sha256=digest(a.wave),database_sha256=digest(a.database),counts=counts,routes=details,limitations=["Direct positive and prior confirmed nonvideo recording evidence only, negative/quarantined excluded","Artist inference is separate from direct votes and never grants recording genre","Release group direct votes are not propagated to tracks","No playback availability, production deployment or Android change"])
    a.manifest.write_text(json.dumps(doc,ensure_ascii=False,sort_keys=True)+"\n")
    print("ARIA_ROUTE_BANK_COUNTS",json.dumps(counts,sort_keys=True),flush=True)
    print("ARIA_ROUTE_BANK_EXPANSION",json.dumps([d for d in details if d["state"].startswith("reviewed")],ensure_ascii=False),flush=True)
    print("ARIA_ROUTE_BANK_CONTROLS",json.dumps([d for d in details if d["route"] in {"progressive metal","technical death metal","death metal","djent","vocal jazz","v-pop","j-pop","k-pop"}],ensure_ascii=False),flush=True)
if __name__=="__main__":main()
