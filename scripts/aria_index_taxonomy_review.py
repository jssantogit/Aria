#!/usr/bin/env python3
"""Prioritize taxonomy review using the pinned typed graph and independent artist evidence.
All proposed mappings/parents are candidates, never genre grants."""
import argparse, collections, json, sqlite3, uuid
from pathlib import Path
from aria_source_index import digest, read, require

def project(db):
    nodes={(ns,i):(label,kind) for ns,i,label,kind in db.execute("SELECT namespace,id,label,kind FROM graph.tax_node")}
    metrics=collections.defaultdict(dict)
    for ns,i,k,n in db.execute("SELECT namespace,id,metric,count FROM graph.tax_coverage"):
        metrics[ns,i][k]=n
    mapped={r:m for r,m in db.execute("SELECT src_id,dst_id FROM graph.tax_edge WHERE relation='editorial_source_mapping' AND state='existing_mapping'")}
    reverse=collections.defaultdict(list)
    for r,m in mapped.items():reverse[m].append(r)
    q_to_mb=collections.defaultdict(set)
    mb_to_q=collections.defaultdict(set)
    for q,m in db.execute("SELECT src_id,dst_id FROM graph.tax_edge WHERE relation='external_genre_identifier' AND state='source_claim'"):
        q_to_mb[q].add(m);mb_to_q[m].add(q)
    # Remove non-bijective crosswalks, even if a producer did not mark them.
    anchors={q:next(iter(ms)) for q,ms in q_to_mb.items() if len(ms)==1 and len(mb_to_q[next(iter(ms))])==1}
    mb_anchor={m:q for q,m in anchors.items()}
    parents=collections.defaultdict(list);types=collections.defaultdict(list)
    for s,d,rel in db.execute("SELECT src_id,dst_id,relation FROM graph.tax_edge WHERE src_ns='wikidata' AND dst_ns='wikidata' AND state='source_claim' AND relation IN ('source_parent','source_instance_of') ORDER BY src_id,dst_id"):
        label=nodes["wikidata",d][0]
        rec=dict(qid=d,label=label,mb_genre=anchors.get(d),existing_routes=sorted(reverse.get(anchors.get(d),[])))
        (parents if rel=="source_parent" else types)[s].append(rec)
    inf=collections.defaultdict(dict)
    for b,k,d,n in db.execute("SELECT genre_mbid,classification,disposition,COUNT(DISTINCT artist_id) FROM inf.global_artist_genre_inference GROUP BY genre_mbid,classification,disposition"):
        mid=str(uuid.UUID(bytes=b))
        require(("mb_genre",mid) in nodes,"inference genre not in graph")
        inf[mid][k+":"+d]=n
    def described(mid):
        q=mb_anchor.get(mid)
        return dict(mb_genre=mid,label=nodes["mb_genre",mid][0],coverage=metrics["mb_genre",mid],artist_inference=inf.get(mid,{}),wikidata_anchor=q,source_parent_review=parents.get(q,[]),source_type_claims=types.get(q,[]),existing_routes=sorted(reverse.get(mid,[])))
    def rank(row):
        c=row["coverage"]
        return (-c.get("direct_positive_nonvideo_recording",0),-c.get("direct_positive_artist",0),-c.get("direct_positive_release_group",0),row["label"].casefold(),row["mb_genre"])
    native=sorted([described(i) for ns,i in nodes if ns=="mb_genre" and i not in reverse],key=rank)
    noms=collections.defaultdict(list)
    for ns,i,r,state in db.execute("SELECT src_ns,src_id,dst_id,state FROM graph.tax_edge WHERE dst_ns='aria' AND relation='lexical_candidate' ORDER BY src_ns,src_id,dst_id,state"):
        row=dict(namespace=ns,id=i,label=nodes[ns,i][0],state=state)
        if ns=="wikidata":
            mid=anchors.get(i)
            row["mb_genre"]=mid
            if mid:row["native_coverage"]=metrics["mb_genre",mid]
            row["source_type_claims"]=types.get(i,[])
        elif ns.startswith("discogs_"):row["native_release_count"]=metrics[ns,i].get("native_release_count",0)
        if row not in noms[r]:noms[r].append(row)
    routes=[]
    for ns,r in sorted(nodes):
        if ns!="aria":continue
        routes.append(dict(route=r,title=nodes[ns,r][0],native=described(mapped[r]) if r in mapped else None,lexical_candidate_review=noms.get(r,[])))
    dc=[]
    for ns,i in sorted(nodes):
        if ns!="discogs_style":continue
        targets=[dict(namespace=d,id=j,label=nodes[d,j][0],state=s) for d,j,s in db.execute("SELECT dst_ns,dst_id,state FROM graph.tax_edge WHERE src_ns=? AND src_id=? AND relation='lexical_candidate' ORDER BY dst_ns,dst_id",(ns,i))]
        dc.append(dict(style=i,native_release_count=metrics[ns,i].get("native_release_count",0),review_targets=targets))
    dc.sort(key=lambda x:(-x["native_release_count"],x["style"]))
    unmapped=[r for r in routes if r["native"] is None]
    anchored_parent=[r for r in native if any(p["existing_routes"] for p in r["source_parent_review"])]
    stats=dict(editorial_routes=len(routes),unmapped_routes=len(unmapped),unmapped_native_tags=len(native),unmapped_with_recordings=sum(r["coverage"].get("direct_positive_nonvideo_recording",0)>0 for r in native),unmapped_with_artists=sum(r["coverage"].get("direct_positive_artist",0)>0 for r in native),unmapped_with_exact_wd_anchor=sum(r["wikidata_anchor"] is not None for r in native),unmapped_with_anchored_existing_parent=len(anchored_parent),discogs_styles=len(dc),discogs_styles_with_review_targets=sum(bool(r["review_targets"]) for r in dc),new_genre_grants=0)
    return stats,routes,native,dc,anchored_parent

def main():
    p=argparse.ArgumentParser()
    for k in ("graph","graph-manifest","inference","inference-manifest","output"):p.add_argument("--"+k,type=Path,required=True)
    a=p.parse_args()
    gm=read(a.graph_manifest);im=read(a.inference_manifest)
    require(gm["scope"]=="consolidated_taxonomy_graph_and_coverage_review_not_genre_grants" and digest(a.graph)==gm["database_sha256"],"graph provenance")
    require(im["scope"]=="global_artist_genre_inference_review_not_recording_genre_grants" and digest(a.inference)==im["database_sha256"],"inference provenance")
    require(not a.output.exists(),"output exists")
    with sqlite3.connect(":memory:") as db:
        for name,path in (("graph",a.graph),("inf",a.inference)):
            db.execute("ATTACH DATABASE ? AS "+name,(path.resolve().as_uri()+"?mode=ro&immutable=1",))
        stats,routes,native,dc,parents=project(db)
        require(stats["unmapped_routes"]==gm["counts"]["editorial_unmapped"] and stats["unmapped_native_tags"]==gm["counts"]["native_mb_genres_without_editorial_mapping"],"graph accounting")
    doc=dict(scope="taxonomy_review_priorities_not_genre_grants",graph_sha256=gm["database_sha256"],inference_sha256=im["database_sha256"],counts=stats,editorial_routes=routes,native_expansion_priority=native,discogs_release_style_review=dc,anchored_parent_review=parents)
    a.output.write_text(json.dumps(doc,ensure_ascii=False,sort_keys=True)+"\n")
    print("ARIA_TAXONOMY_REVIEW_COUNTS",json.dumps(stats,sort_keys=True),flush=True)
    print("ARIA_TAXONOMY_UNMAPPED_ROUTES",json.dumps([r for r in routes if r["native"] is None],ensure_ascii=False),flush=True)
    print("ARIA_TAXONOMY_TOP_NATIVE",json.dumps(native[:40],ensure_ascii=False),flush=True)
    print("ARIA_TAXONOMY_TOP_ANCHORED_PARENT",json.dumps(parents[:40],ensure_ascii=False),flush=True)
    print("ARIA_TAXONOMY_TOP_DISCOGS",json.dumps(dc[:30],ensure_ascii=False),flush=True)
    controls={"progressive metal","technical death metal","death metal","djent","vocal jazz","v-pop","j-pop","k-pop"}
    print("ARIA_TAXONOMY_INFERENCE_CONTROL",json.dumps([r for r in routes if r["route"] in controls],ensure_ascii=False),flush=True)
if __name__=="__main__":main()
