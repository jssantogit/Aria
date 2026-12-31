#!/usr/bin/env python3
"""Typed taxonomy graph and coverage audit over the consolidated snapshot.
Editorial navigation, source identifiers, source graph and lexical suggestions
remain separate. No new recording genre association is granted."""
import argparse,collections,json,sqlite3,unicodedata,uuid
from pathlib import Path
from aria_source_index import digest,read,require
from catalog_musicbrainz_editorial_inventory import read_categories,read_label_crosswalk
SCHEMA="""
CREATE TABLE tax_node(namespace TEXT NOT NULL,id TEXT NOT NULL,label TEXT NOT NULL,kind TEXT NOT NULL,PRIMARY KEY(namespace,id)) WITHOUT ROWID;
CREATE TABLE tax_edge(src_ns TEXT NOT NULL,src_id TEXT NOT NULL,dst_ns TEXT NOT NULL,dst_id TEXT NOT NULL,relation TEXT NOT NULL,origin TEXT NOT NULL,state TEXT NOT NULL,PRIMARY KEY(src_ns,src_id,dst_ns,dst_id,relation,origin)) WITHOUT ROWID;
CREATE TABLE tax_label(namespace TEXT NOT NULL,id TEXT NOT NULL,kind TEXT NOT NULL,language TEXT NOT NULL,value TEXT NOT NULL,PRIMARY KEY(namespace,id,kind,language,value)) WITHOUT ROWID;
CREATE TABLE tax_external(qid TEXT NOT NULL,property TEXT NOT NULL,external_id TEXT NOT NULL,state TEXT NOT NULL,PRIMARY KEY(qid,property,external_id)) WITHOUT ROWID;
CREATE TABLE tax_coverage(namespace TEXT NOT NULL,id TEXT NOT NULL,metric TEXT NOT NULL,count INTEGER NOT NULL,PRIMARY KEY(namespace,id,metric)) WITHOUT ROWID;
"""
def norm(s):return " ".join(unicodedata.normalize("NFKC",s).casefold().split())
def node(db,ns,id,label,kind):db.execute("INSERT OR IGNORE INTO tax_node VALUES(?,?,?,?)",(ns,id,label,kind))
def edge(db,a,x,b,y,relation,origin,state):db.execute("INSERT OR IGNORE INTO tax_edge VALUES(?,?,?,?,?,?,?)",(a,x,b,y,relation,origin,state))
def cov(db,ns,id,metric,n):db.execute("INSERT INTO tax_coverage VALUES(?,?,?,?)",(ns,id,metric,n))
def project(db,routes,aliases):
    db.executescript(SCHEMA)
    mb={id:(str(uuid.UUID(bytes=blob)),tag) for id,blob,tag in db.execute("SELECT id,mbid,tag FROM base.full_genre")}
    mb_names=collections.defaultdict(list)
    for id,(mid,tag) in mb.items():node(db,"mb_genre",mid,tag,"source_genre");mb_names[norm(tag)].append(mid)
    routes_by_label=collections.defaultdict(set)
    for r in routes:
        route=r["route"];node(db,"aria",route,r["title"],"editorial_route")
        for text in (route,r["title"],aliases.get(route,route)):routes_by_label[norm(text)].add(route)
        if r["parent"]:edge(db,"aria",route,"aria",r["parent"],"editorial_parent","aria_reviewed_ui","navigation")
    mapped={};unmapped=[]
    for r in routes:
        route=r["route"];label=aliases.get(route,route)
        candidates=mb_names[norm(label)]
        if len(candidates)==1:
            mid=candidates[0];mapped[route]=mid
            edge(db,"aria",route,"mb_genre",mid,"editorial_source_mapping","existing_reviewed_label" if label!=route else "exact_official_label","existing_mapping")
        else:unmapped.append(route)
    require(len(set(mapped.values()))==len(mapped),"multiple editorial routes mapped to same MB genre; review")
    # Preserve source graph and all multilingual labels, not a single inferred parent.
    wdlabels={}
    for q,k,lang,label in db.execute("SELECT qid,kind,language,value FROM wd.wd_taxon_label ORDER BY CASE language WHEN 'en' THEN 0 WHEN 'pt-br' THEN 1 ELSE 2 END,kind,value"):
        if k=="label":wdlabels.setdefault(q,label)
        db.execute("INSERT INTO tax_label VALUES('wikidata',?,?,?,?)",(q,k,lang,label))
    qids=set(wdlabels)
    for q,p,e in db.execute("SELECT qid,property,external_id FROM wd.wd_taxon_external"):qids.add(q)
    for c,p,d in db.execute("SELECT child,property,parent FROM wd.wd_taxon_edge"):qids.update((c,d))
    for q in sorted(qids):node(db,"wikidata",q,wdlabels.get(q,q),"source_entity_untyped")
    cycles=set(db.execute("SELECT child,parent FROM wd.wd_taxon_cycle"))
    for c,p,d in db.execute("SELECT child,property,parent FROM wd.wd_taxon_edge"):
        edge(db,"wikidata",c,"wikidata",d,"source_parent" if p=="P279" else "source_instance_of","wikidata:"+p,"quarantined_cycle" if p=="P279" and (c,d) in cycles else "source_claim")
    conflicts=set(db.execute("SELECT property,external_id FROM wd.wd_taxon_conflict"))
    q_multiple={q for q, in db.execute("SELECT qid FROM wd.wd_taxon_external WHERE property='P8052' GROUP BY qid HAVING COUNT(DISTINCT external_id)>1")}
    mids={x[0] for x in mb.values()}
    for q,p,value in db.execute("SELECT qid,property,external_id FROM wd.wd_taxon_external"):
        state="conflict" if (p,value) in conflicts or (p=="P8052" and q in q_multiple) else "source_claim"
        db.execute("INSERT INTO tax_external VALUES(?,?,?,?)",(q,p,value,state))
        if p=="P8052":
            mid=str(uuid.UUID(value))
            if mid in mids:edge(db,"wikidata",q,"mb_genre",mid,"external_genre_identifier","wikidata:P8052",state)
    # Wikidata labels/aliases generate review nominations only, never identity.
    for q,k,lang,v in db.execute("SELECT qid,kind,language,value FROM wd.wd_taxon_label"):
        choices=routes_by_label.get(norm(v),set())
        for route in sorted(choices):
            edge(db,"wikidata",q,"aria",route,"lexical_candidate","wikidata:"+k+":"+lang,"unique_label_review" if len(choices)==1 else "ambiguous_label_review")
    for genre,entity,n in db.execute("SELECT genre,entity,COUNT(*) FROM base.global_direct_genre WHERE votes>0 GROUP BY genre,entity"):
        require(genre in mb,"unknown direct genre")
        cov(db,"mb_genre",mb[genre][0],"direct_positive_"+entity,n)
    for genre,entity,n in db.execute("SELECT genre,entity,COUNT(*) FROM base.global_direct_genre WHERE votes<0 GROUP BY genre,entity"):
        cov(db,"mb_genre",mb[genre][0],"direct_negative_"+entity,n)
    for genre,n in db.execute("SELECT g.genre,COUNT(*) FROM base.global_direct_genre g JOIN base.disc_recording r ON r.id=g.entity_id AND r.is_video=0 WHERE g.entity='recording' AND g.votes>0 GROUP BY g.genre"):
        cov(db,"mb_genre",mb[genre][0],"direct_positive_nonvideo_recording",n)
    for genre,n in db.execute("SELECT genre,COUNT(*) FROM base.full_recording_genre GROUP BY genre"):
        cov(db,"mb_genre",mb[genre][0],"prior_confirmed_recording_pairs",n)
    for genre,classification,n in db.execute("SELECT genre_id,classification,COUNT(*) FROM base.inferred_artist_genre GROUP BY genre_id,classification"):
        cov(db,"mb_genre",mb[genre][0],classification,n)
    db.commit()
    # Aggregate the compact release genre/style arrays first, then count each
    # native literal once per release. No genre inheritance to individual tracks.
    dc_counts=collections.Counter()
    total=0
    for genres,styles,n in db.execute("SELECT genres,styles,COUNT(*) FROM base.dc_release GROUP BY genres,styles"):
        total+=n
        for ns,raw in (("discogs_genre",genres),("discogs_style",styles)):
            labels=json.loads(raw);require(isinstance(labels,list) and all(isinstance(v,str) for v in labels),"Discogs label schema")
            for label in set(labels):
                if label:dc_counts[ns,label]+=n
    for (ns,label),count in sorted(dc_counts.items()):
        node(db,ns,label,label,"release_context_label")
        cov(db,ns,label,"native_release_count",count)
        candidates=routes_by_label.get(norm(label),set())
        for route in sorted(candidates):
            edge(db,ns,label,"aria",route,"lexical_candidate","discogs_release_metadata","unique_label_review" if len(candidates)==1 else "ambiguous_label_review")
        for mid in mb_names.get(norm(label),[]):
            edge(db,ns,label,"mb_genre",mid,"lexical_candidate","discogs_release_metadata","review_required")
    db.commit()
    counts={"editorial_routes":len(routes),"editorial_mapped":len(mapped),"editorial_unmapped":len(unmapped),"mb_native_genres":len(mb),"wd_entities":len(qids),"wd_crosswalk_matches":db.execute("SELECT COUNT(*) FROM tax_edge WHERE relation='external_genre_identifier' AND state='source_claim'").fetchone()[0],"discogs_genre_labels":sum(ns=="discogs_genre" for ns,_ in dc_counts),"discogs_style_labels":sum(ns=="discogs_style" for ns,_ in dc_counts),"discogs_release_rows_accounted":total}
    counts["dc_style_unique_route_nominations"]=db.execute("SELECT COUNT(DISTINCT src_id) FROM tax_edge WHERE src_ns='discogs_style' AND dst_ns='aria' AND state='unique_label_review'").fetchone()[0]
    counts["wd_parent_claims"]=db.execute("SELECT COUNT(*) FROM tax_edge WHERE relation='source_parent'").fetchone()[0]
    counts["wd_type_claims"]=db.execute("SELECT COUNT(*) FROM tax_edge WHERE relation='source_instance_of'").fetchone()[0]
    counts["wd_parent_cycles"]=len(cycles)
    counts["native_mb_genres_without_editorial_mapping"]=len(mb)-len(set(mapped.values()))
    counts["editorial_with_direct_nonvideo_recordings"]=db.execute("SELECT COUNT(*) FROM tax_edge e JOIN tax_coverage c ON c.namespace=e.dst_ns AND c.id=e.dst_id AND c.metric='direct_positive_nonvideo_recording' AND c.count>0 WHERE e.relation='editorial_source_mapping'").fetchone()[0]
    counts["editorial_with_direct_artists"]=db.execute("SELECT COUNT(*) FROM tax_edge e JOIN tax_coverage c ON c.namespace=e.dst_ns AND c.id=e.dst_id AND c.metric='direct_positive_artist' AND c.count>0 WHERE e.relation='editorial_source_mapping'").fetchone()[0]
    counts["new_genre_grants"]=0
    metrics=collections.defaultdict(dict)
    for ns,id,m,n in db.execute("SELECT namespace,id,metric,count FROM tax_coverage"):metrics[ns,id][m]=n
    details=[dict(r,mb_genre=mapped.get(r["route"]),coverage=metrics.get(("mb_genre",mapped.get(r["route"])),{})) for r in routes]
    require(not db.execute("SELECT 1 FROM tax_edge e LEFT JOIN tax_node a ON a.namespace=e.src_ns AND a.id=e.src_id LEFT JOIN tax_node b ON b.namespace=e.dst_ns AND b.id=e.dst_id WHERE a.id IS NULL OR b.id IS NULL LIMIT 1").fetchone(),"orphan graph edge")
    return counts,details
def main():
    p=argparse.ArgumentParser()
    for k in ("base","base-manifest","wd","wd-manifest","database","manifest"):p.add_argument("--"+k,type=Path,required=True)
    p.add_argument("--root",type=Path,default=Path("."));a=p.parse_args()
    bm=read(a.base_manifest);wm=read(a.wd_manifest)
    require(bm["scope"]=="unified_musicbrainz_discogs_metadata_candidate_not_production" and digest(a.base)==bm["database_sha256"],"consolidated provenance")
    require(wm["scope"]=="wikidata_cc0_taxonomy_crosswalk_candidate_not_genre_grants" and digest(a.wd)==wm["database_sha256"],"Wikidata provenance")
    require(not a.database.exists(),"output exists")
    with sqlite3.connect(a.database) as db:
        db.execute("PRAGMA temp_store=FILE");db.execute("PRAGMA cache_size=-262144")
        db.execute("ATTACH DATABASE ? AS base",(a.base.resolve().as_uri()+"?mode=ro&immutable=1",));db.execute("ATTACH DATABASE ? AS wd",(a.wd.resolve().as_uri()+"?mode=ro&immutable=1",))
        counts,details=project(db,read_categories(a.root),read_label_crosswalk(a.root))
        require(counts["discogs_release_rows_accounted"]==bm["discogs_counts"]["source_release_rows"],"Discogs accounting")
        require(counts["editorial_routes"]>0 and counts["wd_parent_claims"]==wm["counts"]["parent_edges"] and db.execute("PRAGMA main.quick_check").fetchone()==("ok",),"graph integrity")
    report={"scope":"consolidated_taxonomy_graph_and_coverage_review_not_genre_grants","base_sha256":bm["database_sha256"],"wd_sha256":wm["database_sha256"],"database_sha256":digest(a.database),"counts":counts,"routes":details,"limitations":["Editorial parents, Wikidata P279 and P31 and native style labels are distinct; no RYM hierarchy extracted","Discogs metrics are releases, not recording membership; lexical candidates require review","Native direct positive and negative, base confirmed and inferred artist counts measured independently; no automatic propagation"]}
    a.manifest.write_text(json.dumps(report,ensure_ascii=False,sort_keys=True)+"\n")
    print("ARIA_TAXONOMY_GRAPH_COUNTS",json.dumps(counts,sort_keys=True),flush=True)
    controls={"progressive metal","technical death metal","death metal","djent","vocal jazz","v-pop","j-pop","k-pop"}
    print("ARIA_TAXONOMY_ROUTE_CONTROLS",json.dumps([r for r in details if r["route"] in controls],ensure_ascii=False),flush=True)
if __name__=="__main__":main()
