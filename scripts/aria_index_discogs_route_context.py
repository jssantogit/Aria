#!/usr/bin/env python3
"""Discogs release-context routes; native candidate keys are NOT recording grants.
Use exact identity-linked vocabulary and explicit reviewed source labels. Keep
representative-release context distinct from direct recording/artist metadata."""
import argparse,collections,json,sqlite3,unicodedata,uuid
from pathlib import Path
from aria_source_index import digest,read,require
SCHEMA="""
CREATE TABLE dc_label_route(namespace TEXT NOT NULL,label TEXT NOT NULL,route TEXT NOT NULL,genre_mbid BLOB,reason TEXT NOT NULL,PRIMARY KEY(namespace,label,route)) WITHOUT ROWID;
CREATE TABLE dc_route_release(route TEXT NOT NULL,release_id INTEGER NOT NULL,style_labels INTEGER NOT NULL,genre_labels INTEGER NOT NULL,PRIMARY KEY(route,release_id)) WITHOUT ROWID;
CREATE INDEX dc_route_release_reverse ON dc_route_release(release_id,route);
CREATE TABLE dc_route_candidate_context(route TEXT NOT NULL,artist_id INTEGER NOT NULL,title_key TEXT NOT NULL,representative_release INTEGER NOT NULL,overlap_status TEXT NOT NULL,likely_mb_recording INTEGER,PRIMARY KEY(route,artist_id,title_key)) WITHOUT ROWID;
"""
def norm(v):return " ".join(unicodedata.normalize("NFKC",v).casefold().split())
# Literal source styles reviewed independently of MB availability. Do not
# translate ambiguous labels or generalize names to different genre families.
REVIEWED={"Arabic Pop":"arabic pop","Hokkien Pop":"hokkien pop","Chamber Music":"chamber music","Choral":"choral","Banda":"banda"}
def map_labels(db):
    nodes={(ns,i):label for ns,i,label in db.execute("SELECT namespace,id,label FROM graph.tax_node")}
    by_name=collections.defaultdict(set)
    for (ns,i),label in nodes.items():
        if ns=="mb_genre":by_name[norm(label)].add(uuid.UUID(i).bytes)
    routes={rid:(mid,state) for rid,mid,state in db.execute("SELECT id,genre_mbid,state FROM bank.route")}
    mapped={mid:r for r,(mid,_) in routes.items() if mid}
    entries=[]
    for (ns,i),label in sorted(nodes.items()):
        if ns not in ("discogs_style","discogs_genre") or norm(label)=="non-music":continue
        require(label==i,"unexpected literal label")
        mids=by_name[norm(label)]
        if len(mids)==1 and next(iter(mids)) in mapped:
            mid=next(iter(mids));entries.append((ns,label,mapped[mid],mid,"exact_native_mb_label_and_reviewed_route"))
        elif ns=="discogs_style" and label in REVIEWED:
            route=REVIEWED[label]
            require(route in routes,"reviewed source route missing")
            targets={r for r, in db.execute("SELECT dst_id FROM graph.tax_edge WHERE src_ns=? AND src_id=? AND dst_ns='aria' AND relation='lexical_candidate' AND state='unique_label_review'",(ns,i))}
            require(targets=={route},"ambiguous or changed reviewed source label")
            entries.append((ns,label,route,routes[route][0],"reviewed_discogs_style_context_only"))
    require(len(entries)==len(set((n,l) for n,l,*_ in entries)),"ambiguous source mapping")
    db.executemany("INSERT INTO dc_label_route VALUES(?,?,?,?,?)",entries)
    return entries
def project(db):
    db.executescript(SCHEMA)
    entries=map_labels(db)
    require(entries,"empty context vocabulary")
    db.executescript("""
    CREATE TEMP TABLE excluded_release(id INTEGER PRIMARY KEY);
    INSERT INTO excluded_release
      SELECT r.id FROM base.dc_release r WHERE EXISTS(SELECT 1 FROM json_each(r.genres) j WHERE lower(trim(j.value))='non-music');
    INSERT INTO dc_route_release
      SELECT m.route,r.id,COUNT(DISTINCT m.label),0
      FROM base.dc_release r JOIN json_each(r.styles) j JOIN dc_label_route m ON m.namespace='discogs_style' AND m.label=j.value
      WHERE NOT EXISTS(SELECT 1 FROM excluded_release e WHERE e.id=r.id)
      GROUP BY m.route,r.id;
    INSERT INTO dc_route_release
      SELECT m.route,r.id,0,COUNT(DISTINCT m.label)
      FROM base.dc_release r JOIN json_each(r.genres) j JOIN dc_label_route m ON m.namespace='discogs_genre' AND m.label=j.value
      WHERE NOT EXISTS(SELECT 1 FROM excluded_release e WHERE e.id=r.id)
      GROUP BY m.route,r.id
      ON CONFLICT(route,release_id) DO UPDATE SET genre_labels=excluded.genre_labels;
    """)
    db.commit()
    print("ARIA_DISCOGS_RELEASE_ROUTE_STAGE",db.execute("SELECT COUNT(*) FROM dc_route_release").fetchone()[0],flush=True)
    db.execute("""
    INSERT INTO dc_route_candidate_context
      SELECT r.route,c.artist_id,c.title_key,c.representative_release,COALESCE(o.status,'unlinked_native_key'),
        CASE WHEN o.status='likely_metadata_overlap' THEN o.unique_mb_recording ELSE NULL END
      FROM base.dc_candidate c CROSS JOIN dc_route_release r ON r.release_id=c.representative_release
      LEFT JOIN base.dc_candidate_overlap o ON o.artist_id=c.artist_id AND o.title_key=c.title_key
    """)
    db.commit()
    print("ARIA_DISCOGS_CANDIDATE_ROUTE_STAGE",db.execute("SELECT COUNT(*) FROM dc_route_candidate_context").fetchone()[0],flush=True)
    queries={
      "style_labels_mapped":"SELECT COUNT(*) FROM dc_label_route WHERE namespace='discogs_style'",
      "genre_labels_mapped":"SELECT COUNT(*) FROM dc_label_route WHERE namespace='discogs_genre'",
      "routes_with_release_context":"SELECT COUNT(DISTINCT route) FROM dc_route_release",
      "release_context_pairs":"SELECT COUNT(*) FROM dc_route_release",
      "distinct_releases_with_context":"SELECT COUNT(DISTINCT release_id) FROM dc_route_release",
      "nonmusic_releases_excluded":"SELECT COUNT(*) FROM excluded_release",
      "candidate_context_pairs":"SELECT COUNT(*) FROM dc_route_candidate_context",
      "distinct_native_candidate_keys_with_context":"SELECT COUNT(*) FROM base.dc_candidate c WHERE EXISTS(SELECT 1 FROM dc_route_release r WHERE r.release_id=c.representative_release)",
      "likely_mb_overlap_context_pairs":"SELECT COUNT(*) FROM dc_route_candidate_context WHERE likely_mb_recording IS NOT NULL",
      "distinct_likely_mb_overlap_recordings":"SELECT COUNT(DISTINCT likely_mb_recording) FROM dc_route_candidate_context WHERE likely_mb_recording IS NOT NULL",
      "nonmusic_context_pairs":"SELECT COUNT(*) FROM dc_route_release r JOIN excluded_release e ON e.id=r.release_id"
    }
    counts={k:db.execute(v).fetchone()[0] for k,v in queries.items()}
    require(counts["nonmusic_context_pairs"]==0,"nonmusic leakage")
    counts["candidate_context_pairs_by_status"]=dict(db.execute("SELECT overlap_status,COUNT(*) FROM dc_route_candidate_context GROUP BY overlap_status"))
    require(sum(counts["candidate_context_pairs_by_status"].values())==counts["candidate_context_pairs"],"candidate context accounting")
    # Context on a representative release is evidence, not genre assignment
    # to every track/MBID. We never mutate or add to route_recording.
    details=collections.defaultdict(dict)
    for r,n in db.execute("SELECT route,COUNT(*) FROM dc_route_release GROUP BY route"):details[r]["native_releases"]=n
    for r,s,n in db.execute("SELECT route,overlap_status,COUNT(*) FROM dc_route_candidate_context GROUP BY route,overlap_status"):
        details[r].setdefault("native_title_key_context_by_status",{})[s]=n
    for r,n in db.execute("SELECT route,COUNT(DISTINCT likely_mb_recording) FROM dc_route_candidate_context WHERE likely_mb_recording IS NOT NULL GROUP BY route"):
        details[r]["likely_mb_recordings_context_only"]=n
    require(db.execute("PRAGMA main.quick_check").fetchone()==("ok",),"context database integrity")
    return counts,[dict(route=r,**v) for r,v in sorted(details.items())]
def main():
    p=argparse.ArgumentParser()
    for k in ("base","base-manifest","graph","graph-manifest","bank","bank-manifest","database","manifest"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args();u=read(a.base_manifest);g=read(a.graph_manifest);b=read(a.bank_manifest)
    require(u["scope"]=="unified_musicbrainz_discogs_metadata_candidate_not_production" and digest(a.base)==u["database_sha256"],"base provenance")
    require(g["scope"]=="consolidated_taxonomy_graph_and_coverage_review_not_genre_grants" and digest(a.graph)==g["database_sha256"] and g["base_sha256"]==u["database_sha256"],"graph provenance")
    require(b["scope"]=="catalog_route_membership_candidate_not_production" and digest(a.bank)==b["database_sha256"] and b["base_sha256"]==u["musicbrainz_source_sha256"] and b["snapshot"]==u["musicbrainz_snapshot"],"bank provenance")
    require(not a.database.exists(),"output exists")
    with sqlite3.connect(a.database) as db:
        db.execute("PRAGMA journal_mode=OFF");db.execute("PRAGMA synchronous=OFF");db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-524288")
        for name,path in (("base",a.base),("graph",a.graph),("bank",a.bank)):db.execute("ATTACH DATABASE ? AS "+name,(path.resolve().as_uri()+"?mode=ro&immutable=1",))
        counts,details=project(db)
        require(counts["distinct_releases_with_context"]<=u["discogs_counts"]["source_release_rows"] and counts["distinct_native_candidate_keys_with_context"]<=u["counts"]["discogs_conservative_native_keys"],"source accounting")
    doc=dict(scope="discogs_release_and_representative_title_context_not_recording_grants",base_sha256=u["database_sha256"],graph_sha256=g["database_sha256"],bank_sha256=b["database_sha256"],snapshot=b["snapshot"],database_sha256=digest(a.database),counts=counts,routes=details,limitations=["Native release style/genre is release context only; no track-level inherited classification","Native artist/title candidate retains prior representative release, not every occurrence; mixed non-music releases excluded","Likely MB metadata overlap is not recording identity or verified genre; unresolved keys are not distinct verified recordings","Source-context labels exact or explicitly reviewed; no source type/locale guessing"])
    a.manifest.write_text(json.dumps(doc,ensure_ascii=False,sort_keys=True)+"\n")
    print("ARIA_DISCOGS_CONTEXT_COUNTS",json.dumps(counts,sort_keys=True),flush=True)
    print("ARIA_DISCOGS_CONTEXT_CONTROLS",json.dumps([r for r in details if r["route"] in {"progressive metal","technical death metal","death metal","djent","vocal jazz","v-pop","j-pop","k-pop","banda","arabic pop","hokkien pop"}],ensure_ascii=False),flush=True)
if __name__=="__main__":main()
