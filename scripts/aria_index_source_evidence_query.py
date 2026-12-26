#!/usr/bin/env python3
"""Expose retained specialist and Apple identity metadata without new identity grants.
Source registry coverage, evidence provenance and unresolved claims remain separate.
"""
from aria_source_index import require
from aria_index_entity_query import parse_uuid,subject_exists

KINDS={"musicbrainz_artist":"artist","musicbrainz_recording":"recording","musicbrainz_release_group":"release_group"}
ARTWORK_KIND={"artist":"artist","recording":"song","release_group":"album"}

def source_inventory(db):
    rows=db.execute("""
      WITH edge_count AS(SELECT source,COUNT(*) n FROM base.usable_edge GROUP BY source),
           claim_count AS(SELECT source,COUNT(*) n FROM base.source_claim GROUP BY source),
           native_count AS(SELECT source,COUNT(*) n FROM base.native_source_genre GROUP BY source)
      SELECT s.id,s.family,s.mode,s.scope,s.home,s.evidence_url,
       COALESCE(e.n,0) AS usable_identity_edges,COALESCE(c.n,0) AS unresolved_claims,
       COALESCE(n.n,0) AS native_genre_pairs
      FROM base.source s LEFT JOIN edge_count e ON e.source=s.id
      LEFT JOIN claim_count c ON c.source=s.id LEFT JOIN native_count n ON n.source=s.id
      ORDER BY s.family,s.id""").fetchall()
    return [dict(r) for r in rows]

QUERIES={
 "specialist_identity":((str,str,str),("""
    SELECT e.source AS _k1,hex(e.link_hash) AS _k2,e.origin AS _k3,e.source,e.external_id,e.origin,s.mode,s.evidence_url
    FROM base.usable_edge e JOIN base.source s ON s.id=e.source
    WHERE e.kind=? AND e.mbid=? AND (e.source,hex(e.link_hash),e.origin)>(?,?,?)
    ORDER BY e.source,hex(e.link_hash),e.origin LIMIT ?"""),"observed_noncolliding_source_identity_link"),
 "specialist_claims":((str,str,str,str),("""
    SELECT c.source AS _k1,c.external_id AS _k2,c.qid AS _k3,c.origin AS _k4,c.source,c.external_id,c.qid,c.origin,s.mode,s.evidence_url
    FROM base.source_claim c JOIN base.source s ON s.id=c.source
    WHERE c.kind=? AND c.mbid=? AND (c.source,c.external_id,c.qid,c.origin)>(?,?,?,?)
    ORDER BY c.source,c.external_id,c.qid,c.origin LIMIT ?"""),"unverified_external_identifier_claim"),
 "apple_historical_identity":((str,str),("""
    SELECT storefront AS _k1,apple_id AS _k2,storefront,apple_id,proof
    FROM base.verified_provider WHERE kind=? AND mbid=? AND (storefront,apple_id)>(?,?)
    ORDER BY storefront,apple_id LIMIT ?"""),"historical_provider_identity_observation_not_live_availability"),
 "apple_artwork_identity":((str,),("""
    SELECT apple_id AS _k1,apple_id
    FROM base.artwork_identity WHERE kind=? AND mbid=? AND apple_id>?
    ORDER BY apple_id LIMIT ?"""),"retained_artwork_identity_hint_not_playback_grant"),
}

def page_source_evidence(db,m,subject,section,limit=50,cursor=None):
    require(isinstance(subject,dict) and subject.get("namespace") in KINDS,"unsupported subject")
    ns=subject["namespace"];kind=KINDS[ns]
    uid,raw=parse_uuid(subject.get("id"))
    require(subject_exists(db,m,ns,raw),"unknown subject")
    require(section in QUERIES and type(limit)==int and 1<=limit<=100,"section/page limit")
    types,sql,evidence=QUERIES[section]
    bound={"generation":m["generation"],"namespace":ns,"subject":uid,"section":section}
    key=[""]*len(types)
    if cursor is not None:
        require(isinstance(cursor,dict) and all(cursor.get(k)==v for k,v in bound.items()),"stale or foreign cursor")
        key=cursor.get("key")
        require(isinstance(key,list) and len(key)==len(types) and all(type(v)==t for v,t in zip(key,types)),"invalid cursor")
    query_kind=ARTWORK_KIND[kind] if section=="apple_artwork_identity" else kind
    fetched=db.execute(sql,(query_kind,raw,*key,limit+1)).fetchall()
    rows=[]
    for r in fetched[:limit]:
        item=dict(r);parts=[item.pop("_k"+str(i)) for i in range(1,len(types)+1)]
        item.update(subject={"namespace":ns,"id":uid},identity={"namespace":section,"parts":parts},evidence=evidence)
        rows.append(item)
    nxt=None
    if len(fetched)>limit:
        last=fetched[limit-1]
        nxt=dict(bound,key=[last["_k"+str(i)] for i in range(1,len(types)+1)])
    return dict(bound,rows=rows,next=nxt)

def page_native_source_genre(db,m,source,tag,limit=50,cursor=None):
    require(type(source)==str and type(tag)==str and bool(tag) and type(limit)==int and 1<=limit<=100,"source/tag/limit")
    require(db.execute("SELECT 1 FROM base.source WHERE id=?",(source,)).fetchone() is not None,"unknown source")
    bound={"generation":m["generation"],"source":source,"tag":tag,"section":"native_genre"}
    key=["",""]
    if cursor is not None:
        require(isinstance(cursor,dict) and all(cursor.get(k)==v for k,v in bound.items()),"stale or foreign cursor")
        key=cursor.get("key")
        require(isinstance(key,list) and len(key)==2 and all(type(v)==str for v in key),"invalid cursor")
    data=db.execute("""SELECT kind,native_id,title,credit,duration_seconds,tag,tag_id,tag_count,source_url,license_url
       FROM base.native_source_genre WHERE source=? AND tag=? AND (kind,native_id)>(?,?)
       ORDER BY kind,native_id LIMIT ?""",(source,tag,*key,limit+1)).fetchall()
    rows=[dict(r,identity={"namespace":source,"kind":r["kind"],"id":r["native_id"]},
        evidence="native_source_tag_observation_not_musicbrainz_genre_grant") for r in data[:limit]]
    nxt=None
    if len(data)>limit:
        last=data[limit-1];nxt=dict(bound,key=[last["kind"],last["native_id"]])
    return dict(bound,rows=rows,next=nxt)
