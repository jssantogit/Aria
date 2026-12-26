#!/usr/bin/env python3
"""Read-only, keyset-paged metadata facade for one pinned Aria Index generation.
No runtime provider calls, no playback/media grants and no total route cap."""
import argparse,hashlib,json,sqlite3
from pathlib import Path
from uuid import UUID
from aria_source_index import digest,read,require

COMPONENTS={
 "base":("aria-index.sqlite",None),
 "bank":("route-bank.sqlite","catalog_route_membership_candidate_not_production"),
 "mbctx":("mb-context.sqlite","musicbrainz_release_and_artist_discography_context_not_recording_genre_grants"),
 "dcctx":("discogs-context.sqlite","discogs_release_and_representative_title_context_not_recording_grants"),
 "graph":("taxonomy.sqlite","consolidated_taxonomy_graph_and_coverage_review_not_genre_grants"),
 "inf":("artist-inference.sqlite","global_artist_genre_inference_review_not_recording_genre_grants"),
 "aliases":("recording-aliases.sqlite","musicbrainz_identity_scoped_aliases_not_cross_recording_equivalence"),
 "plan":("ams-source-plan.sqlite","global_musicbrainz_edition_and_unique_isrc_plan_not_provider_verified"),
 "acoustic":("acousticbrainz.sqlite","acousticbrainz_cc0_full_model_rollup_not_genre_grants"),
}
ALL_COMPONENTS=dict(COMPONENTS,editions=("official-editions.sqlite","musicbrainz_official_edition_tracklists_and_representative_hints_not_recording_merge"))
def stable_json(obj):return json.dumps(obj,ensure_ascii=False,sort_keys=True,separators=(",",":")).encode()
def start(root,complete=False):
    manifests={};paths={}
    for k,(filename,scope) in ALL_COMPONENTS.items():
        folder=root/k
        if not folder.exists():continue
        p=folder/filename;m=read(folder/"manifest.json")
        require((scope is None or m["scope"]==scope) and digest(p)==m["database_sha256"],"component provenance: "+k)
        manifests[k]=m;paths[k]=p
    require({"base","bank","mbctx"}<=manifests.keys(),"missing core components")
    if complete:require(set(manifests)==set(ALL_COMPONENTS),"incomplete consolidated package")
    source=manifests["base"];bank=manifests["bank"];c=manifests["mbctx"]
    unified=source["scope"]=="unified_musicbrainz_discogs_metadata_candidate_not_production"
    require(unified or source["scope"]=="global_musicbrainz_unified_candidate_not_production","base scope")
    mb_sha=source["musicbrainz_source_sha256"] if unified else source["database_sha256"]
    snap=source["musicbrainz_snapshot"] if unified else source["snapshot"]
    require(bank["base_sha256"]==mb_sha and bank["snapshot"]==snap and c["base_sha256"]==mb_sha and c["bank_sha256"]==bank["database_sha256"] and c["snapshot"]==snap,"core lineage")
    if "graph" in manifests:
        require(unified and manifests["graph"]["base_sha256"]==source["database_sha256"],"taxonomy lineage")
    if "dcctx" in manifests:
        d=manifests["dcctx"]
        require(unified and "graph" in manifests and d["base_sha256"]==source["database_sha256"] and d["graph_sha256"]==manifests["graph"]["database_sha256"] and d["bank_sha256"]==bank["database_sha256"] and d["snapshot"]==snap,"native context lineage")
    if "inf" in manifests:
        i=manifests["inf"];require(i["base_sha256"]==mb_sha and i["snapshot"]==snap and bank["inference_sha256"]==i["database_sha256"],"inference lineage")
    for k in ("aliases","plan"):
        if k in manifests:
            m=manifests[k];require(m["source_database_sha256"]==mb_sha and m["snapshot"]==snap,"identity sidecar lineage: "+k)
    if "acoustic" in manifests:
        require(manifests["acoustic"]["source_snapshot"]=="20220623" and manifests["acoustic"]["license"]=="CC0","acoustic source identity")
    if "editions" in manifests:
        e=manifests["editions"]
        require(e["source_database_sha256"]==mb_sha and e["snapshot"]==snap,"edition bridge base lineage")
        require(e["edition_snapshot"]=="20261226-002605" and isinstance(e["core_sha256"],str) and len(e["core_sha256"])==64 and all(c in "0123456789abcdef" for c in e["core_sha256"]),"edition independent signed source receipt")
    require(not complete or unified,"complete package requires unified MB/Discogs base")
    pins={k:dict(database_sha256=m["database_sha256"],manifest_sha256=digest(root/k/"manifest.json"),scope=m["scope"],filename=paths[k].name) for k,m in sorted(manifests.items())}
    if "editions" in manifests:
        e=manifests["editions"];pins["editions"].update(edition_snapshot=e["edition_snapshot"],core_sha256=e["core_sha256"])
    gen=hashlib.sha256(stable_json(pins)).hexdigest()
    db=sqlite3.connect(":memory:");db.row_factory=sqlite3.Row
    try:
        for k,p in paths.items():db.execute("ATTACH DATABASE ? AS "+k,(p.resolve().as_uri()+"?mode=ro&immutable=1",))
        db.execute("PRAGMA query_only=ON")
    except Exception:
        db.close();raise
    return db,dict(scope="aria_metadata_query_candidate_not_production",generation=gen,snapshot=snap,components=pins,complete=complete,limitations=["Read-only source metadata; no playback or media","Recording membership, related official release/solo artist context and native Discogs candidate identities are separate","Keyset pagination uses stable source IDs within exact snapshot, not editorial relevance ranking"])

# For all queries use fixed typed SQL. Keyset cursor is bound to the complete
# generation, subject and section. LIMIT bounds page size, never route length.
QUERIES={
 "tracks":"""SELECT x.recording AS _key,r.mbid AS mbid,r.title,c.name AS credit,r.duration_ms,x.direct_votes,x.prior_confirmed
 FROM bank.route_recording x JOIN base.disc_recording r ON r.id=x.recording AND r.mbid=x.recording_mbid
 JOIN base.disc_credit c ON c.id=r.credit_id WHERE x.route=? AND x.recording>? ORDER BY x.recording LIMIT ?""",
 "related_releases":"""SELECT x.recording AS _key,r.mbid AS mbid,r.title,c.name AS credit,r.duration_ms,x.tagged_official_groups,x.artist_evidence,x.artist_votes,x.artist_support,x.artist_sample
 FROM mbctx.route_recording_context x JOIN base.disc_recording r ON r.id=x.recording JOIN base.disc_credit c ON c.id=r.credit_id
 WHERE x.route=? AND x.recording>? AND x.existing_recording_membership=0 AND x.tagged_official_groups>0 ORDER BY x.recording LIMIT ?""",
 "related_artists":"""SELECT x.recording AS _key,r.mbid AS mbid,r.title,c.name AS credit,r.duration_ms,x.tagged_official_groups,x.artist_evidence,x.artist_votes,x.artist_support,x.artist_sample
 FROM mbctx.route_recording_context x JOIN base.disc_recording r ON r.id=x.recording JOIN base.disc_credit c ON c.id=r.credit_id
 WHERE x.route=? AND x.recording>? AND x.existing_recording_membership=0 AND x.tagged_official_groups=0 AND x.solo_artist IS NOT NULL ORDER BY x.recording LIMIT ?""",
 "artists":"""SELECT x.artist AS _key,a.mbid AS mbid,a.name AS title,x.direct_votes,x.inference_class,x.inference_support,x.inference_sample,x.agreement_bp
 FROM bank.route_artist x JOIN base.disc_artist a ON a.id=x.artist AND a.mbid=x.artist_mbid
 WHERE x.route=? AND x.artist>? ORDER BY x.artist LIMIT ?""",
 "discogs_releases":"""SELECT x.release_id AS _key,r.id AS native_release_id,r.title,r.released,r.artist_ids,r.genres,r.styles,x.style_labels,x.genre_labels
 FROM dcctx.dc_route_release x JOIN base.dc_release r ON r.id=x.release_id
 WHERE x.route=? AND x.release_id>? ORDER BY x.release_id LIMIT ?""",
 "discogs_titles":"""SELECT x.artist_id AS _key,x.title_key AS _title_key,c.display_title AS title,a.name AS credit,x.representative_release,x.overlap_status,r.mbid AS possible_mb_recording,c.occurrences,c.min_duration,c.max_duration
 FROM dcctx.dc_route_candidate_context x JOIN base.dc_candidate c ON c.artist_id=x.artist_id AND c.title_key=x.title_key
 LEFT JOIN base.dc_artist a ON a.id=x.artist_id LEFT JOIN base.disc_recording r ON r.id=x.likely_mb_recording
 WHERE x.route=? AND (x.artist_id,x.title_key)>(?,?) ORDER BY x.artist_id,x.title_key LIMIT ?""",
}
FORMS={"albums":"lower(coalesce(t.name,''))='album'","singles_eps":"lower(coalesce(t.name,'')) IN ('single','ep')","other_releases":"lower(coalesce(t.name,'')) NOT IN ('album','single','ep')"}
for form,cond in FORMS.items():
    QUERIES[form]="""SELECT x.release_group AS _key,g.mbid AS mbid,g.title,c.name AS credit,t.name AS primary_type,g.first_year,g.first_month,g.first_day,x.direct_votes
    FROM bank.route_release_group x JOIN base.disc_group g ON g.id=x.release_group AND g.mbid=x.release_group_mbid
    JOIN base.disc_credit c ON c.id=g.credit_id LEFT JOIN base.disc_group_type t ON t.id=g.primary_type
    WHERE x.route=? AND x.release_group>? AND """+cond+" ORDER BY x.release_group LIMIT ?"
EVIDENCE={"tracks":"direct_recording_membership","related_releases":"official_tagged_release_context","related_artists":"solo_artist_discography_context","artists":"direct_or_inferred_artist_style","albums":"direct_release_group_tag","singles_eps":"direct_release_group_tag","other_releases":"direct_release_group_tag","discogs_releases":"native_release_context","discogs_titles":"native_title_key_context_not_recording_identity"}

def routes(db,parent=None):
    if parent is None:
        return [dict(row) for row in db.execute("SELECT id,title,state,kind FROM bank.route ORDER BY title,id")]
    return [dict(row) for row in db.execute("SELECT r.id,r.title,r.state,r.kind,p.origin FROM bank.route_parent p JOIN bank.route r ON r.id=p.route WHERE p.parent=? ORDER BY r.title,r.id",(parent,))]

def page(db,manifest,route,section,limit=50,cursor=None,queries=None):
    require(type(route)==str and type(section)==str and section in QUERIES,"unknown section")
    require(type(limit)==int and 1<=limit<=100,"page size")
    require(db.execute("SELECT 1 FROM bank.route WHERE id=?",(route,)).fetchone() is not None,"unknown route")
    if section.startswith("discogs_"):require("dcctx" in manifest["components"],"native context not attached")
    title_mode=section=="discogs_titles"
    key=0;title=""
    if cursor is not None:
        require(isinstance(cursor,dict) and cursor.get("generation")==manifest["generation"] and cursor.get("route")==route and cursor.get("section")==section,"stale or foreign cursor")
        key=cursor.get("key");require(type(key)==int and key>0,"cursor key")
        if title_mode:
            title=cursor.get("title_key");require(type(title)==str and bool(title),"native cursor title")
    params=(route,key,title,limit+1) if title_mode else (route,key,limit+1)
    data=db.execute((QUERIES if queries is None else queries)[section],params).fetchall()
    rows=[]
    for row in data[:limit]:
        item=dict(row);k=item.pop("_key");t=item.pop("_title_key",None)
        for field in ("mbid","possible_mb_recording"):
            if field in item:item[field]=str(UUID(bytes=item[field])) if item[field] is not None else None
        if section=="discogs_releases":
            for field in ("artist_ids","genres","styles"):item[field]=json.loads(item[field])
            identity={"namespace":"discogs_release","id":str(k)}
        elif section=="discogs_titles":
            # Structured native key, not fabricated MBID or canonical recording.
            identity={"namespace":"discogs_artist_title_key","artist_id":str(k),"title_key":t}
        else:identity={"namespace":"musicbrainz_artist" if section=="artists" else "musicbrainz_release_group" if section in FORMS else "musicbrainz_recording","id":item.pop("mbid")}
        item.update(identity=identity,evidence=EVIDENCE[section])
        rows.append(item)
    nxt=None
    if len(data)>limit:
        last=data[limit-1]
        nxt=dict(generation=manifest["generation"],route=route,section=section,key=last["_key"])
        if title_mode:nxt["title_key"]=last["_title_key"]
    return dict(generation=manifest["generation"],route=route,section=section,rows=rows,next=nxt)

def verify_pages(db,m,route,section,n=10,all_pages=False):
    seen=set();cursor=None;pages=0
    while True:
        p=page(db,m,route,section,n,cursor)
        require(p["generation"]==m["generation"] and len(p["rows"])<=n,"page identity")
        for row in p["rows"]:
            k=stable_json(row["identity"]);require(k not in seen,"duplicate page identity");seen.add(k)
        pages+=1
        old=cursor;cursor=p["next"]
        require(cursor is None or old is None or (cursor["key"],cursor.get("title_key",""))>(old["key"],old.get("title_key","")),"cursor not advancing")
        if cursor is None or (not all_pages and pages==5):break
    return dict(route=route,section=section,rows_checked=len(seen),pages_checked=pages,exhausted=cursor is None)
def main():
    p=argparse.ArgumentParser();p.add_argument("--root",type=Path,required=True);p.add_argument("--report",type=Path,required=True);p.add_argument("--complete",action="store_true")
    args=p.parse_args();db,m=start(args.root,args.complete)
    try:
        checks=[]
        for route,section,n,all_pages in (
            ("v-pop","tracks",10,True),("djent","tracks",10,True),("djent","related_releases",100,True),("djent","related_artists",100,True),
            ("progressive metal","tracks",50,False),("progressive metal","artists",50,False),("technical death metal","albums",50,False),
            ("vocal jazz","singles_eps",50,False),("j-pop","related_artists",50,False)):
            checks.append(verify_pages(db,m,route,section,n,all_pages))
        if "dcctx" in m["components"]:
            for route,section in (("progressive metal","discogs_releases"),("progressive metal","discogs_titles"),("arabic pop","discogs_titles")):
                checks.append(verify_pages(db,m,route,section,50,False))
        comparisons={"true_recording_pairs":db.execute("SELECT COUNT(*) FROM bank.route_recording").fetchone()[0],"context_only_pairs":db.execute("SELECT COUNT(*) FROM mbctx.route_recording_context WHERE existing_recording_membership=0").fetchone()[0]}
        # Exhausted small routes must match database membership exactly.
        for r in checks:
            if r["exhausted"] and r["section"]=="tracks":
                require(r["rows_checked"]==db.execute("SELECT COUNT(*) FROM bank.route_recording WHERE route=?",(r["route"],)).fetchone()[0],"truncated route")
            if r["exhausted"] and r["section"] in {"related_releases","related_artists"}:
                cond="tagged_official_groups>0" if r["section"]=="related_releases" else "tagged_official_groups=0 AND solo_artist IS NOT NULL"
                require(r["rows_checked"]==db.execute("SELECT COUNT(*) FROM mbctx.route_recording_context WHERE route=? AND existing_recording_membership=0 AND "+cond,(r["route"],)).fetchone()[0],"truncated context")
        doc=dict(m,checks=checks,comparisons=comparisons,route_count=len(routes(db)))
        args.report.write_text(json.dumps(doc,ensure_ascii=False,sort_keys=True)+"\n")
        print("ARIA_QUERY_PROOF",json.dumps(dict(checks=checks,comparisons=comparisons,route_count=doc["route_count"],generation=m["generation"],complete=m["complete"]),sort_keys=True),flush=True)
    finally:db.close()
if __name__=="__main__":main()
