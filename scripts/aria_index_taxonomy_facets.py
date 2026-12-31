#!/usr/bin/env python3
"""Cross-cutting taxonomy facets and native vocabulary inspection.
Source-native labels are not automatically new editorial genres or parents.
"""
from uuid import UUID
from aria_source_index import require

# Exact MusicBrainz native genre UUIDs reviewed in taxonomy review 51900030744.
# These selections are intentionally facets, not additional primary genre routes.
FACETS={
 "classic-rock":("93244085-20e5-4f16-9067-1d19143b3810","classic rock","historical_style"),
 "classic-country":("9cc9ea3b-e189-4def-9e47-86e9dc643eee","classic country","historical_style"),
 "instrumental":("4ae63770-68af-4fae-b0f1-5e53f372c743","instrumental","performance"),
 "ballad":("17b58d38-1110-4f5a-9412-b0314329622b","ballad","song_form"),
 "singer-songwriter":("455f264b-db00-4716-991d-fbd32dc24523","singer-songwriter","artist_and_songwriting_style"),
 "christmas":("31aee5bc-c1e8-43d7-a7bc-902df802ccbb","christmas music","seasonal_theme"),
 "romantic-classical":("bdebe8fd-c5b6-4b89-bb2a-ece612f1caa7","romantic classical","historical_style"),
 "big-band":("e7bb9a21-9556-4b85-bc78-5f69a3d0577d","big band","ensemble_and_style"),
 "concerto":("7969288f-182d-4cef-b68d-870cc4c753da","concerto","composition_form"),
 "symphony":("50294a4d-61f0-4dc8-a20f-4708d52fe78a","symphony","composition_form"),
 "edm":("3976e9ba-16d0-461d-b732-99408a0374ba","edm","umbrella_style"),
 "latin":("7369bb8b-3399-4180-8cb2-4e37e0e7b0e7","latin","regional_umbrella"),
}
NONMUSIC=("018b7630-8941-4966-90e4-3774daea4e04","c774791e-1b78-4794-a109-befb712ef44d")

def native_inventory(db):
    """Return all native labels and reviewed editorial mapping, not new grants."""
    rows=db.execute("""SELECT g.mbid,g.tag,r.id AS route,r.state AS route_state
       FROM base.full_genre g LEFT JOIN bank.route r ON r.genre_mbid=g.mbid ORDER BY g.tag,g.mbid""").fetchall()
    counts={}
    for n,m,c in db.execute("SELECT id,metric,count FROM graph.tax_coverage WHERE namespace='mb_genre'"):
        counts.setdefault(n,{})[m]=c
    facet_by_uuid={v[0]:k for k,v in FACETS.items()}
    out=[]
    for r in rows:
        x=dict(r);mid=str(UUID(bytes=x.pop("mbid")));facet=facet_by_uuid.get(mid)
        x.update(identity={"namespace":"musicbrainz_genre","id":mid},coverage=counts.get(mid,{}),
           facet=facet,role="excluded_nonmusic" if mid in NONMUSIC else "editorial_route" if x["route"] else "reviewed_facet" if facet else "native_unreviewed_source_label")
        out.append(x)
    return out

def native_parent_claims(db,genre_mbid):
    """Only exact reciprocal-unique Wikidata anchors; keep P279 and P31 separate."""
    mid=str(UUID(genre_mbid))
    q=db.execute("""SELECT src_id FROM graph.tax_edge WHERE src_ns='wikidata' AND dst_ns='mb_genre'
       AND dst_id=? AND relation='external_genre_identifier' AND state='source_claim'""",(mid,)).fetchall()
    if len(q)!=1:return []
    anchor=q[0][0]
    n=db.execute("""SELECT COUNT(*) FROM graph.tax_edge WHERE src_ns='wikidata' AND dst_ns='mb_genre'
       AND src_id=? AND relation='external_genre_identifier' AND state='source_claim'""",(anchor,)).fetchone()[0]
    if n!=1:return []
    rows=db.execute("""SELECT e.dst_id AS qid,n.label,e.relation,e.origin,e.state
       FROM graph.tax_edge e JOIN graph.tax_node n ON n.namespace=e.dst_ns AND n.id=e.dst_id
       WHERE e.src_ns='wikidata' AND e.src_id=? AND e.dst_ns='wikidata' AND e.state='source_claim'
         AND e.relation IN('source_parent','source_instance_of') ORDER BY e.relation,e.dst_id""",(anchor,)).fetchall()
    return [dict(r,evidence="source_taxonomy_claim_not_editorial_parent_grant") for r in rows]

def facet_key(db,facet):
    require(type(facet)==str and facet in FACETS,"unknown reviewed facet")
    value,label,kind=FACETS[facet]
    r=db.execute("SELECT id,tag FROM base.full_genre WHERE mbid=?",(UUID(value).bytes,)).fetchone()
    require(r is not None and r["tag"].casefold()==label,"facet source UUID/label changed")
    return r["id"],value,label,kind

def page_facet_recordings(db,m,facet,limit=50,cursor=None,route=None):
    """Direct positive nonvideo evidence only, optionally intersect reviewed route."""
    require(type(limit)==int and 1<=limit<=100,"page size")
    genre,mid,label,kind=facet_key(db,facet)
    if route is not None:
        require(type(route)==str and db.execute("SELECT 1 FROM bank.route WHERE id=?",(route,)).fetchone() is not None,"unknown editorial route")
    bound=dict(generation=m["generation"],facet=facet,route=route,section="facet_recordings")
    votes=2147483647;key=0
    if cursor is not None:
        require(isinstance(cursor,dict) and all(cursor.get(k)==v for k,v in bound.items()),"stale or foreign cursor")
        votes=cursor.get("votes");key=cursor.get("key")
        require(type(votes)==int and votes>0 and type(key)==int and key>0,"invalid key")
    params=[genre,votes,votes,key,*[UUID(x).bytes for x in NONMUSIC]]
    route_sql=""
    if route is not None:
        route_sql=" AND EXISTS(SELECT 1 FROM bank.route_recording rr WHERE rr.route=? AND rr.recording=r.id AND rr.recording_mbid=r.mbid)"
        params.append(route)
    params.append(limit+1)
    data=db.execute("""SELECT r.id AS key,r.mbid,r.title,c.name AS credit,r.duration_ms,g.votes
       FROM base.global_direct_genre g JOIN base.disc_recording r ON r.id=g.entity_id
       JOIN base.disc_credit c ON c.id=r.credit_id
       WHERE g.entity='recording' AND g.genre=? AND g.votes>0 AND r.is_video=0
         AND (g.votes<? OR (g.votes=? AND g.entity_id>?))
         AND NOT EXISTS(SELECT 1 FROM base.full_genre_quarantine q WHERE q.recording=r.id AND q.genre=g.genre)
         AND NOT EXISTS(SELECT 1 FROM base.global_direct_genre ng JOIN base.full_genre f ON f.id=ng.genre
            WHERE ng.entity='recording' AND ng.entity_id=r.id AND ng.votes>0 AND f.mbid IN (?,?))"""+route_sql+
       " ORDER BY g.votes DESC,g.entity_id LIMIT ?",params).fetchall()
    out=[]
    for row in data[:limit]:
        item=dict(row);item.pop("key");item.update(identity={"namespace":"musicbrainz_recording","id":str(UUID(bytes=item.pop("mbid")))},
           evidence="direct_positive_source_facet_not_new_genre_grant",facet_mbid=mid,facet_kind=kind);out.append(item)
    nxt=None
    if len(data)>limit:
        last=data[limit-1];nxt=dict(bound,votes=last["votes"],key=last["key"])
    return dict(bound,facet_label=label,facet_kind=kind,rows=out,next=nxt)
