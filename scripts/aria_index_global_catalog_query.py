#!/usr/bin/env python3
"""Whole catalog access independent of genre assignment, using stable typed identities.
MusicBrainz recordings, Discogs native titles and release editions remain distinct entities.
No playback, availability or equivalence claims; no total-result cap.
"""
from uuid import UUID
import json
from aria_source_index import require
from aria_index_entity_query import parse_uuid

# Each fixed statement uses the source's primary key or exact unique UUID.
SECTIONS={
 "recordings":("base","musicbrainz_recording",(int,),(0,),"""
 SELECT r.id AS _k1,r.mbid,r.title,c.name AS credit,r.duration_ms,r.is_video
 FROM base.disc_recording r JOIN base.disc_credit c ON c.id=r.credit_id
 WHERE r.id>? AND r.is_video=0 ORDER BY r.id LIMIT ?"""),
 "videos":("base","musicbrainz_recording",(int,),(0,),"""
 SELECT r.id AS _k1,r.mbid,r.title,c.name AS credit,r.duration_ms,r.is_video
 FROM base.disc_recording r JOIN base.disc_credit c ON c.id=r.credit_id
 WHERE r.id>? AND r.is_video=1 ORDER BY r.id LIMIT ?"""),
 "artists":("base","musicbrainz_artist",(int,),(0,),"""
 SELECT a.id AS _k1,a.mbid,a.name AS title FROM base.disc_artist a
 WHERE a.id>? ORDER BY a.id LIMIT ?"""),
 "release_groups":("base","musicbrainz_release_group",(int,),(0,),"""
 SELECT g.id AS _k1,g.mbid,g.title,c.name AS credit,t.name AS primary_type,
 g.first_year,g.first_month,g.first_day FROM base.disc_group g
 JOIN base.disc_credit c ON c.id=g.credit_id LEFT JOIN base.disc_group_type t ON t.id=g.primary_type
 WHERE g.id>? ORDER BY g.id LIMIT ?"""),
 "discogs_artists":("base","discogs_artist",(int,),(0,),"""
 SELECT a.id AS _k1,a.name AS title FROM base.dc_artist a WHERE a.id>? ORDER BY a.id LIMIT ?"""),
 "discogs_releases":("base","discogs_release",(int,),(0,),"""
 SELECT r.id AS _k1,r.title,r.released,r.artist_ids,r.genres,r.styles
 FROM base.dc_release r WHERE r.id>? ORDER BY r.id LIMIT ?"""),
 "discogs_titles":("base","discogs_artist_title_key",(int,str),(0,""),"""
 SELECT c.artist_id AS _k1,c.title_key AS _k2,c.display_title AS title,a.name AS credit,
 c.representative_release,c.occurrences,c.min_duration,c.max_duration
 FROM base.dc_candidate c LEFT JOIN base.dc_artist a ON a.id=c.artist_id
 WHERE (c.artist_id,c.title_key)>(?,?) ORDER BY c.artist_id,c.title_key LIMIT ?"""),
 "official_editions":("editions","musicbrainz_release",(int,),(0,),"""
 SELECT e.id AS _k1,e.mbid,e.title,c.name AS credit,e.gtin,g.mbid AS group_mbid,
 COALESCE(n.n,0) AS track_count FROM editions.edition e
 JOIN editions.edition_credit c ON c.id=e.credit_id
 JOIN editions.edition_group_identity g ON g.id=e.release_group
 LEFT JOIN editions.edition_track_count n ON n.edition=e.id
 WHERE e.id>? ORDER BY e.id LIMIT ?"""),
}
LOOKUP={
 "musicbrainz_recording":("recordings","""SELECT r.id AS _k1,r.mbid,r.title,c.name AS credit,r.duration_ms,r.is_video
 FROM base.disc_recording r JOIN base.disc_credit c ON c.id=r.credit_id WHERE r.mbid=?"""),
 "musicbrainz_artist":("artists","SELECT a.id AS _k1,a.mbid,a.name AS title FROM base.disc_artist a WHERE a.mbid=?"),
 "musicbrainz_release_group":("release_groups","""SELECT g.id AS _k1,g.mbid,g.title,c.name AS credit,t.name AS primary_type,
 g.first_year,g.first_month,g.first_day FROM base.disc_group g JOIN base.disc_credit c ON c.id=g.credit_id
 LEFT JOIN base.disc_group_type t ON t.id=g.primary_type WHERE g.mbid=?"""),
 "musicbrainz_release":("official_editions","""SELECT e.id AS _k1,e.mbid,e.title,c.name AS credit,e.gtin,g.mbid AS group_mbid,
 COALESCE(n.n,0) AS track_count FROM editions.edition e JOIN editions.edition_credit c ON c.id=e.credit_id
 JOIN editions.edition_group_identity g ON g.id=e.release_group LEFT JOIN editions.edition_track_count n ON n.edition=e.id
 WHERE e.mbid=?"""),
 "discogs_artist":("discogs_artists","SELECT a.id AS _k1,a.name AS title FROM base.dc_artist a WHERE a.id=?"),
 "discogs_release":("discogs_releases","""SELECT r.id AS _k1,r.title,r.released,r.artist_ids,r.genres,r.styles FROM base.dc_release r WHERE r.id=?"""),
 "discogs_artist_title_key":("discogs_titles","""SELECT c.artist_id AS _k1,c.title_key AS _k2,c.display_title AS title,a.name AS credit,
 c.representative_release,c.occurrences,c.min_duration,c.max_duration FROM base.dc_candidate c LEFT JOIN base.dc_artist a ON a.id=c.artist_id
 WHERE c.artist_id=? AND c.title_key=?"""),
}
def component_ok(m,section):
    component,_,_,_,_=SECTIONS[section]
    require(component in m["components"],"component not attached")
    if section.startswith("discogs_"):
        require(m["components"]["base"].get("scope")=="unified_musicbrainz_discogs_metadata_candidate_not_production","native catalog absent")

def encode(row,section):
    _,ns,_,_,_=SECTIONS[section]
    x=dict(row);k=x.pop("_k1");t=x.pop("_k2",None)
    if "mbid" in x: identity=dict(namespace=ns,id=str(UUID(bytes=x.pop("mbid"))))
    elif ns=="discogs_artist_title_key":identity=dict(namespace=ns,artist_id=str(k),title_key=t)
    else:identity=dict(namespace=ns,id=str(k))
    if "group_mbid" in x:x["group_mbid"]=str(UUID(bytes=x["group_mbid"]))
    if section=="discogs_releases":
        for f in ("artist_ids","genres","styles"):x[f]=json.loads(x[f])
    evidence=("native_title_key_not_canonical_recording" if ns=="discogs_artist_title_key" else
        "native_source_entity" if ns.startswith("discogs_") else "official_release_edition" if section=="official_editions" else "source_entity_not_genre_or_availability_grant")
    return dict(x,identity=identity,evidence=evidence)

def page_catalog(db,m,section,limit=50,cursor=None):
    require(type(section)==str and section in SECTIONS,"unknown global section")
    component_ok(m,section);_,_,types,initial,sql=SECTIONS[section]
    require(type(limit)==int and 1<=limit<=100,"page size")
    bound=dict(generation=m["generation"],catalog_section=section)
    key=initial
    if cursor is not None:
        require(isinstance(cursor,dict) and all(cursor.get(k)==v for k,v in bound.items()),"stale or foreign cursor")
        key=cursor.get("key")
        require(isinstance(key,list) and len(key)==len(types) and all(type(v)==t for v,t in zip(key,types)),"invalid cursor key")
        require(tuple(key)>initial and 0<key[0]<2**63,"invalid cursor range")
    rows=db.execute(sql,(*key,limit+1)).fetchall()
    nxt=None
    if len(rows)>limit:
        nxt=dict(bound,key=[rows[limit-1]["_k"+str(i)] for i in range(1,len(types)+1)])
    return dict(bound,rows=[encode(r,section) for r in rows[:limit]],next=nxt)

def native_id(s):
    require(type(s)==str and s.isascii() and s.isdecimal() and len(s)<=19,"invalid native ID")
    n=int(s);require(str(n)==s and 0<n<2**63,"invalid native ID")
    return n

def get_catalog_entity(db,m,identity):
    require(isinstance(identity,dict) and type(identity.get("namespace"))==str and identity["namespace"] in LOOKUP,"unknown identity namespace")
    ns=identity["namespace"];section,sql=LOOKUP[ns];component_ok(m,section)
    if ns=="discogs_artist_title_key":
        t=identity.get("title_key");require(type(t)==str and bool(t),"invalid native title key")
        params=(native_id(identity.get("artist_id")),t)
    elif ns.startswith("musicbrainz_"):params=(parse_uuid(identity.get("id"))[1],)
    else:params=(native_id(identity.get("id")),)
    row=db.execute(sql,params).fetchone()
    return encode(row,section) if row is not None else None
